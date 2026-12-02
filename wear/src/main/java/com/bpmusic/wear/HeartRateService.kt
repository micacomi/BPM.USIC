package com.bpmusic.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.bpmusic.core.Protocol
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import android.util.Log

/**
 * Foreground service that reads the PPG sensor and pushes each sample to the
 * phone. Foreground because the wrist is not where the decision happens and the
 * user's screen will be off almost the entire session.
 */
class HeartRateService : LifecycleService() {

    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastSentBpm = -1
    private var lastSentAt = 0L
    @Volatile private var lastDataAt = 0L
    private var lastTileUpdate = 0L

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, notification("Reading heart rate"))
        acquireWakeLock()
    }

    /**
     * Wear OS dozes hard the moment the screen goes dark, and on Samsung
     * watches that freezes this process outright: the sensor keeps measuring
     * but nothing is left running to forward the samples, so the phone sees
     * the stream stop. A foreground service alone is not enough.
     *
     * This is the one place in the app where battery is deliberately traded
     * for correctness. A session is minutes to an hour, and a heart rate
     * stream that dies when you lower your wrist is useless.
     */
    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            // Bounded, so a crashed or forgotten session cannot drain the watch
            // overnight. Renewed on every sample while the stream is alive.
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun renewWakeLock() {
        wakeLock?.let { if (!it.isHeld) it.acquire(WAKE_LOCK_TIMEOUT_MS) }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive == true) return START_STICKY

        val manager = HealthServicesManager(this)
        job = lifecycleScope.launch {
            if (!manager.supportsHeartRate()) {
                State.status.value = "No heart rate sensor"
                stopSelf()
                return@launch
            }
            State.running.value = true
            State.status.value = "Starting"
            // The backstop: if readings simply stop, without the sensor saying
            // why, the pulse is gone all the same.
            launch {
                while (true) {
                    delay(2000)
                    if (State.lastBpm.value != null &&
                        System.currentTimeMillis() - lastDataAt > PULSE_TIMEOUT_MS
                    ) {
                        losePulse("No reading")
                    }
                }
            }
            manager.heartRateFlow().collect { message ->
                when (message) {
                    is HeartRateMessage.Data -> {
                        lastDataAt = System.currentTimeMillis()
                        State.lastBpm.value = message.bpm
                        renewWakeLock()
                        sendToPhone(message.bpm, message.accuracy)
                        refreshTile()
                    }
                    is HeartRateMessage.Availability -> {
                        State.status.value = message.label
                        if (!message.available) losePulse(message.label)
                    }
                    is HeartRateMessage.Cadence -> sendCadence(message.stepsPerMinute)
                }
            }
        }
        return START_STICKY
    }

    /**
     * The pulse is gone: the watch came off, slipped, or the sensor gave up.
     * Clear the number rather than leave the last one standing, and tell the
     * phone, which otherwise kept showing it and driving the music from it.
     * A watch on the table once read 86 bpm for as long as anyone looked.
     */
    private suspend fun losePulse(reason: String) {
        if (State.lastBpm.value == null && lastSentBpm == 0) return
        Log.d("BPMusic", "pulse lost: $reason")
        State.lastBpm.value = null
        BpmTileService.requestUpdate(this)
        lastSentBpm = 0
        lastSentAt = System.currentTimeMillis()
        val payload = Protocol.encodeHeartRate(Protocol.NO_PULSE, System.currentTimeMillis(), 0)
        runCatching {
            Wearable.getNodeClient(this).connectedNodes.await().forEach { node ->
                Wearable.getMessageClient(this).sendMessage(node.id, Protocol.PATH_HEART_RATE, payload).await()
            }
        }.onFailure { Log.e("BPMusic", "send failed", it) }
    }

    /**
     * The sensor reports several times a second and most of those readings are
     * the same integer as the last. Sending each one is pure Bluetooth cost for
     * no information, so a sample only goes out when the rounded value changes,
     * or every few seconds as a keepalive so the phone can tell the difference
     * between a steady pulse and a dead link.
     */
    /**
     * A tile is a cached snapshot, not a live view, so it only changes when
     * something asks it to. Throttled to the same rhythm as the phone push,
     * since redrawing it once a second would cost more than it is worth.
     */
    private fun refreshTile() {
        val now = System.currentTimeMillis()
        if (now - lastTileUpdate < TILE_UPDATE_MS) return
        lastTileUpdate = now
        BpmTileService.requestUpdate(this)
    }

    /**
     * Steps per minute for Run mode. Sent when it moves by a couple of steps
     * or every few seconds, the same economy as the heart rate: a runner's
     * cadence is steady, and every message is a Bluetooth round trip.
     */
    private suspend fun sendCadence(spm: Double) {
        val now = System.currentTimeMillis()
        if (kotlin.math.abs(spm - lastSentCadence) < 2 && now - lastCadenceAt < KEEPALIVE_MS) return
        lastSentCadence = spm
        lastCadenceAt = now
        val payload = "$spm;$now".toByteArray()
        runCatching {
            Wearable.getNodeClient(this).connectedNodes.await().forEach { node ->
                Wearable.getMessageClient(this).sendMessage(node.id, Protocol.PATH_CADENCE, payload).await()
            }
        }
    }

    private var lastSentCadence = -100.0
    private var lastCadenceAt = 0L

    private suspend fun sendToPhone(bpm: Double, accuracy: Int) {
        val rounded = bpm.toInt()
        val now = System.currentTimeMillis()
        if (rounded == lastSentBpm && now - lastSentAt < KEEPALIVE_MS) return
        lastSentBpm = rounded
        lastSentAt = now

        val payload = Protocol.encodeHeartRate(bpm, System.currentTimeMillis(), accuracy)
        runCatching {
            val nodes = Wearable.getNodeClient(this).connectedNodes.await()
            Log.d("BPMusic", "nodes=${nodes.size} bpm=$bpm")
            nodes.forEach { node ->
                Wearable.getMessageClient(this)
                    .sendMessage(node.id, Protocol.PATH_HEART_RATE, payload)
                    .await()
                Log.d("BPMusic", "sent to ${node.displayName}")
            }
        }.onFailure { Log.e("BPMusic", "send failed", it) }
    }

    override fun onDestroy() {
        job?.cancel()
        releaseWakeLock()
        State.running.value = false
        State.lastBpm.value = null
        lastSentBpm = -1
        BpmTileService.requestUpdate(this)
        State.status.value = "Stopped"
        super.onDestroy()
    }

    private fun manager() =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager().createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Heart rate", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle("BPMusic")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    /** Shared with the UI. Trivially small, so a couple of StateFlows will do. */
    object State {
        val lastBpm = MutableStateFlow<Double?>(null)
        /**
         * Whether the service is alive. Separate from [status], which is display
         * copy and changes whenever the sensor drops off the wrist. The Start /
         * Stop button has to key off this, or the first "Watch is not strapped
         * on" turns the Stop button back into Start while we are still running.
         */
        val running = MutableStateFlow(false)
        val status = MutableStateFlow("Idle")
        val musicBpm = MutableStateFlow<Double?>(null)
        val safety = MutableStateFlow("OK")
        val mode = MutableStateFlow("")
        val intensity = MutableStateFlow(0.0)
        val trackTitle = MutableStateFlow("")
    }

    companion object {
        private const val CHANNEL_ID = "bpmusic_hr"
        private const val WAKE_LOCK_TAG = "bpmusic:heart-rate"
        private const val KEEPALIVE_MS = 4000L

        /** No reading for this long counts as no pulse, even if the sensor never said so. */
        private const val PULSE_TIMEOUT_MS = 8000L
        private const val TILE_UPDATE_MS = 5000L
        private const val WAKE_LOCK_TIMEOUT_MS = 3 * 60 * 60 * 1000L
        private const val NOTIFICATION_ID = 7
        const val ACTION_STOP = "com.bpmusic.wear.STOP"

        fun start(context: Context) {
            val intent = Intent(context, HeartRateService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, HeartRateService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}
