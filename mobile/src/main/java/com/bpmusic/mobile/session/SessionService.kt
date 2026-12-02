package com.bpmusic.mobile.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.bpmusic.core.SessionMode
import com.bpmusic.mobile.App
import com.bpmusic.mobile.MainActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps the session alive with the screen off. A workout app that dies when the
 * user pockets their phone is not a workout app.
 */
class SessionService : LifecycleService() {

    /**
     * Keeps the CPU running for as long as the session does.
     *
     * Being a foreground service stops Android killing the app, not the CPU
     * sleeping. With the screen off the phone dozes between wake-ups, and the
     * control loop, the heart rate handling and every command to Spotify
     * freeze with it. In Spotify mode this was mostly hidden, because Spotify
     * holds its own lock while it plays, but it lets go between tracks, which
     * is exactly when this app has to send the next one.
     *
     * Partial: the CPU only, never the screen. The timeout is a backstop so a
     * session that somehow never ends cannot drain the battery overnight.
     */
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Getting ready"))
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            .apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }

        // The service is started the moment the user presses Start, before
        // Spotify has been found, because only then is the app certain to be
        // in the foreground and allowed to start one. So it may see a session
        // that is not running yet, and must not take that as its cue to quit.
        var sawSession = false
        lifecycleScope.launch {
            App.components.sessionEngine.state.collectLatest { state ->
                val active = state.running || state.starting
                if (active) sawSession = true
                if (!active) {
                    if (sawSession) stopSelf()
                    return@collectLatest
                }
                val text = if (state.starting) {
                    "Getting ready"
                } else {
                    buildString {
                        append(state.mode.label)
                        state.filteredHr?.let { append(" | ${it.toInt()} bpm") }
                        append(" | music ${state.musicBpm.toInt()}")
                    }
                }
                notificationManager().notify(NOTIFICATION_ID, buildNotification(text))
            }
        }
        // A start that never became a session, for any reason.
        lifecycleScope.launch {
            delay(STARTUP_GRACE_MS)
            if (!sawSession) stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                App.components.sessionEngine.stop()
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun notificationManager() =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager().createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Active session",
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle("BPMusic")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(null, "Stop", stop).build()
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "bpmusic_session"
        private const val NOTIFICATION_ID = 42
        const val ACTION_STOP = "com.bpmusic.STOP"
        private const val STARTUP_GRACE_MS = 60_000L
        private const val WAKE_LOCK_TAG = "bpmusic:session"
        private const val WAKE_LOCK_TIMEOUT_MS = 4 * 60 * 60 * 1000L

        /**
         * Never throws. Android refuses to start a foreground service from
         * the background, and a session that is otherwise fine should not
         * crash over its notification.
         */
        fun start(context: Context, mode: SessionMode) {
            val intent = Intent(context, SessionService::class.java)
                .putExtra("mode", mode.name)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        /**
         * Plain stopService, not a start with a stop action. The old way
         * could recreate a service that had already shut itself down, only
         * to tell it to stop the session a second time.
         */
        fun stop(context: Context) {
            context.stopService(Intent(context, SessionService::class.java))
        }
    }
}
