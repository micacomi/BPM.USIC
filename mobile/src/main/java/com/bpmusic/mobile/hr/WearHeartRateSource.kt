package com.bpmusic.mobile.hr

import android.content.Context
import com.bpmusic.core.Protocol
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.tasks.await

/**
 * Wear OS. The watch app streams samples via MessageClient and
 * [WearMessageService] drops them onto a bus that this source exposes.
 *
 * MessageClient, not DataClient: DataClient is a syncing data store that
 * coalesces and reorders. MessageClient is fire-and-forget, which is right here,
 * because a heart rate sample that arrives late is worthless anyway.
 */
class WearHeartRateSource(private val context: Context) : HeartRateSource {

    override val id = "wear"
    override val displayName = "Wear OS watch"

    private val statusFlow = MutableStateFlow(SourceStatus.DISCONNECTED)
    override fun status(): Flow<SourceStatus> = statusFlow

    override suspend fun isAvailable(): Boolean = connectedNodes().isNotEmpty()

    override fun samples(): Flow<HeartRateSample> = Bus.samples

    suspend fun start() {
        statusFlow.value = SourceStatus.CONNECTING
        val nodes = connectedNodes()
        if (nodes.isEmpty()) {
            statusFlow.value = SourceStatus.UNAVAILABLE
            return
        }
        nodes.forEach { node ->
            runCatching {
                Wearable.getMessageClient(context)
                    .sendMessage(node.id, Protocol.PATH_CONTROL, "start".toByteArray())
                    .await()
            }
        }
        statusFlow.value = SourceStatus.STREAMING
    }

    suspend fun stop() {
        connectedNodes().forEach { node ->
            runCatching {
                Wearable.getMessageClient(context)
                    .sendMessage(node.id, Protocol.PATH_CONTROL, "stop".toByteArray())
                    .await()
            }
        }
        statusFlow.value = SourceStatus.DISCONNECTED
    }

    /** Mirror session state back to the wrist so the watch can display it. */
    suspend fun pushState(
        musicBpm: Double,
        safety: String,
        mode: String,
        intensity: Double = 0.0,
        title: String = "",
    ) {
        connectedNodes().forEach { node ->
            runCatching {
                Wearable.getMessageClient(context).sendMessage(
                    node.id,
                    Protocol.PATH_SESSION_STATE,
                    Protocol.encodeSessionState(musicBpm, safety, mode, intensity, title),
                ).await()
            }
        }
    }

    private suspend fun connectedNodes(): List<Node> = runCatching {
        Wearable.getNodeClient(context).connectedNodes.await()
    }.getOrDefault(emptyList())

    /**
     * The latest steps per minute from the watch, with when it arrived, for
     * Run mode. Null until the watch has sent one.
     */
    object Cadence {
        val latest = kotlinx.coroutines.flow.MutableStateFlow<Pair<Double, Long>?>(null)

        /** The cadence if it is recent enough to steer the music by, else null. */
        fun fresh(maxAgeMs: Long = 10_000): Double? =
            latest.value?.takeIf { System.currentTimeMillis() - it.second <= maxAgeMs }?.first
    }

    /** Static bus, because WearableListenerService is constructed by the system. */
    object Bus {
        // The last reading is replayed to whoever starts listening, so a
        // session has a heart rate the instant it begins instead of waiting
        // up to four seconds for the watch's next message. Readings carry the
        // time the phone received them, and stale ones are ignored.
        private val _samples = MutableSharedFlow<HeartRateSample>(
            replay = 1,
            extraBufferCapacity = 32,
        )
        val samples = _samples.asSharedFlow()
        fun emit(sample: HeartRateSample) {
            _samples.tryEmit(sample)
        }
    }
}
