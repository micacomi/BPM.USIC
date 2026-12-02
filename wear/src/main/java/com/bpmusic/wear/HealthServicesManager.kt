package com.bpmusic.wear

import android.content.Context
import androidx.health.services.client.ExerciseUpdateCallback
import androidx.health.services.client.HealthServices
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DataTypeAvailability
import androidx.health.services.client.data.HeartRateAccuracy
import androidx.health.services.client.data.ExerciseConfig
import androidx.health.services.client.data.ExerciseLapSummary
import androidx.health.services.client.data.ExerciseType
import androidx.health.services.client.data.ExerciseUpdate
import androidx.health.services.client.endExercise
import androidx.health.services.client.flush
import androidx.health.services.client.getCapabilities
import androidx.health.services.client.startExercise
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

sealed interface HeartRateMessage {
    data class Data(val bpm: Double, val accuracy: Int) : HeartRateMessage
    data class Availability(val available: Boolean, val label: String) : HeartRateMessage
    /** Steps per minute, for Run mode. 0 when standing still. */
    data class Cadence(val stepsPerMinute: Double) : HeartRateMessage
}

/**
 * Wear OS heart rate via Health Services ExerciseClient.
 *
 * ExerciseClient, not MeasureClient. MeasureClient is simpler but the system
 * throttles it the moment the screen turns off, which kills the whole point:
 * nobody runs with their wrist raised. An active exercise is what the platform
 * guarantees to keep sampling in the background, so that is what fitness apps
 * use. The cost is that only one app can own an exercise at a time, so if
 * Samsung Health is mid-workout, startExercise fails and we say so.
 *
 * ExerciseType.WALKING is a deliberately low-key choice. We do not care about
 * the activity classification, only that heart rate stays live, and WALKING is
 * supported on every Wear OS watch.
 */
class HealthServicesManager(context: Context) {

    private val exerciseClient = HealthServices.getClient(context).exerciseClient

    suspend fun supportsHeartRate(): Boolean = runCatching {
        val capabilities = exerciseClient.getCapabilities()
            .getExerciseTypeCapabilities(EXERCISE_TYPE)
        DataType.HEART_RATE_BPM in capabilities.supportedDataTypes
    }.getOrDefault(false)

    private suspend fun supportsCadence(): Boolean = runCatching {
        DataType.STEPS_PER_MINUTE in exerciseClient.getCapabilities()
            .getExerciseTypeCapabilities(EXERCISE_TYPE).supportedDataTypes
    }.getOrDefault(false)

    fun heartRateFlow(): Flow<HeartRateMessage> = callbackFlow {
        val callback = object : ExerciseUpdateCallback {

            override fun onRegistered() {
                trySend(HeartRateMessage.Availability(false, "Finding your pulse"))
            }

            override fun onRegistrationFailed(throwable: Throwable) {
                trySend(HeartRateMessage.Availability(false, "Sensor busy, close other fitness apps"))
            }

            override fun onAvailabilityChanged(
                dataType: DataType<*, *>,
                availability: Availability,
            ) {
                if (availability is DataTypeAvailability) {
                    trySend(
                        HeartRateMessage.Availability(
                            available = availability == DataTypeAvailability.AVAILABLE,
                            label = friendlyLabel(availability),
                        )
                    )
                }
            }

            override fun onExerciseUpdateReceived(update: ExerciseUpdate) {
                update.latestMetrics.getData(DataType.STEPS_PER_MINUTE).lastOrNull()?.let { point ->
                    trySend(HeartRateMessage.Cadence(point.value.toDouble()))
                }
                update.latestMetrics.getData(DataType.HEART_RATE_BPM).forEach { point ->
                    // The sensor says when it is not touching skin. Those
                    // readings are invented: a watch lying on a table reported
                    // a pulse climbing one beat a second, 79 to 86, as it came
                    // off the wrist. Not a reading, a loss of contact.
                    val status = (point.accuracy as? HeartRateAccuracy)?.sensorStatus
                    if (status == HeartRateAccuracy.SensorStatus.NO_CONTACT ||
                        status == HeartRateAccuracy.SensorStatus.UNRELIABLE
                    ) {
                        trySend(HeartRateMessage.Availability(false, "Watch is not strapped on"))
                        return@forEach
                    }
                    // The sensor emits 0 while it is still locking on. Passing
                    // that downstream would drag the filtered average down and
                    // the tempo with it.
                    if (point.value > 0.0) {
                        trySend(
                            HeartRateMessage.Data(
                                bpm = point.value,
                                accuracy = point.accuracy?.let { 3 } ?: 0,
                            )
                        )
                    }
                }
            }

            override fun onLapSummaryReceived(lapSummary: ExerciseLapSummary) {
                // Not used. We never call markLap().
            }
        }

        exerciseClient.setUpdateCallback(callback)

        // An exercise we started earlier can survive a crash or a force stop,
        // and Health Services will then refuse to start a second one. Ending
        // first is harmless when there is nothing to end, and is the
        // difference between Start working and Start silently doing nothing
        // after the app has been killed once.
        runCatching { exerciseClient.endExercise() }

        val cadence = supportsCadence()
        android.util.Log.d("BPMusic", "steps per minute supported: $cadence")
        val started = runCatching {
            exerciseClient.startExercise(
                ExerciseConfig(
                    exerciseType = EXERCISE_TYPE,
                    // Steps per minute too, where the watch can count them,
                    // for Run mode. Same exercise, no extra permission.
                    dataTypes = if (cadence) {
                        setOf(DataType.HEART_RATE_BPM, DataType.STEPS_PER_MINUTE)
                    } else {
                        setOf(DataType.HEART_RATE_BPM)
                    },
                    isAutoPauseAndResumeEnabled = false,
                    isGpsEnabled = false,
                )
            )
        }.isSuccess

        if (!started) {
            trySend(HeartRateMessage.Availability(false, "Another app is using the sensor"))
        }

        /**
         * Health Services batches exercise updates while the watch is in
         * ambient, and only hands them over when the screen wakes. For a
         * fitness tracker that is sensible. For us it is fatal: the phone sees
         * the stream stop the moment the wrist drops, then receives twenty
         * seconds of history at once.
         *
         * Asking for a flush every second overrides that and keeps delivery
         * roughly real time. Nothing is lost either way, this only changes
         * when it arrives.
         */
        val flusher = launch {
            while (isActive) {
                delay(FLUSH_INTERVAL_MS)
                runCatching { exerciseClient.flush() }
            }
        }

        awaitClose {
            flusher.cancel()
            CoroutineScope(Dispatchers.Default).launch {
                runCatching { exerciseClient.endExercise() }
            }
        }
    }

    private fun friendlyLabel(availability: DataTypeAvailability): String = when (availability) {
        DataTypeAvailability.AVAILABLE -> "Streaming"
        DataTypeAvailability.ACQUIRING -> "Finding your pulse"
        DataTypeAvailability.UNAVAILABLE_DEVICE_OFF_BODY -> "Watch is not strapped on"
        DataTypeAvailability.UNAVAILABLE -> "Sensor unavailable"
        else -> "Waiting for sensor"
    }

    private companion object {
        val EXERCISE_TYPE = ExerciseType.WALKING
        const val FLUSH_INTERVAL_MS = 1000L
    }
}
