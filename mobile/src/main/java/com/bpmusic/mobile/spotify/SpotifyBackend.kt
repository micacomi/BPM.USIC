package com.bpmusic.mobile.spotify

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import com.bpmusic.core.Track
import com.bpmusic.core.TrackChoice
import com.bpmusic.core.streaming.CommandResult
import com.bpmusic.core.streaming.ConnectApi
import com.bpmusic.core.streaming.ConnectDevice
import com.bpmusic.core.streaming.ConnectPlayer
import com.bpmusic.core.streaming.DeviceMatcher
import com.bpmusic.core.streaming.PlayerSnapshot
import com.bpmusic.core.streaming.PlayerStatus
import com.bpmusic.core.streaming.StreamTrack
import com.bpmusic.core.streaming.Waker
import com.bpmusic.mobile.audio.MusicBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Playback through Spotify Connect, over the Web API.
 *
 * This class is the Android half only: HTTP, intents, and keeping the Spotify
 * app awake. Deciding what to send, and checking that it worked, is
 * [ConnectPlayer] in the core module, where it is tested against a fake
 * Spotify that fails in every way the real one has.
 *
 * Why the Web API and not the App Remote SDK: its last release is from 2023
 * and current Spotify builds reject the handshake with
 * UserNotAuthorizedException. The Web API's player endpoints do the same job
 * with the token this app already holds.
 *
 * Still no speed control, because Spotify has none in any API. So
 * [stretches] is false, and the session changes tempo by changing track.
 */
class SpotifyBackend(
    private val context: Context,
    private val scope: CoroutineScope,
    private val http: SpotifyHttp,
) : MusicBackend {

    private val keepAlive = KeepAlive()

    private val player = ConnectPlayer(
        api = WebApi(),
        matcher = DeviceMatcher(deviceNames()),
        wakers = listOf(
            // Quiet first: binding to Spotify's media service starts its
            // process without putting anything on screen.
            Waker("Waking Spotify", patienceSec = 6, quiet = true) { keepAlive.bind() },
            // Then loud: open the app. It is brought up through a tiny
            // activity of our own, which is what lets us come back.
            Waker("Opening Spotify for a moment", patienceSec = 12, quiet = false) { openSpotifyBriefly() },
        ),
        log = SpotifyLog::add,
    )

    private var loop: Job? = null

    /** The tempo decisions that go with each track the player knows about. */
    private val choices = ConcurrentHashMap<String, TrackChoice>()

    private val _nowPlaying = MutableStateFlow<TrackChoice?>(null)
    override val nowPlaying: StateFlow<TrackChoice?> = _nowPlaying

    /** What connecting is doing right now, for the UI. Null when idle. */
    private val _connecting = MutableStateFlow<String?>(null)
    val connecting: StateFlow<String?> = _connecting

    val status: StateFlow<PlayerStatus> get() = player.status

    override val positionSec: Double get() = player.positionMs() / 1000.0

    /**
     * The Web API has no per-application volume, so this turns the phone's
     * media volume down instead, relative to where the user had it, and puts
     * it back at 1. Used by the sleep timer's fade-out and by the safety layer
     * when the heart rate is too high, neither of which worked with Spotify
     * before. Left alone while a track change is fading, which owns the
     * volume for those few seconds.
     */
    override var masterVolume: Float = 1f
        set(value) {
            val level = value.coerceIn(0f, 1f)
            field = level
            if (fader.busy) return
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (level >= 1f) {
                if (volumeBase >= 0) runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, volumeBase, 0) }
                volumeBase = -1
                return
            }
            if (volumeBase < 0) volumeBase = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val target = (volumeBase * level).toInt()
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != target) {
                runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
            }
        }

    /** The user's media volume before [masterVolume] turned it down, or -1. */
    @Volatile private var volumeBase = -1

    override val stretches: Boolean get() = false

    override val rejected: Set<String> get() = player.rejected

    override val held: String? get() = player.status.value.held

    override val problem: String? get() = player.status.value.problem

    init {
        // The player owns the truth about what is playing. This mirrors it
        // into the shape the session understands.
        scope.launch {
            player.status.collect { status ->
                _connecting.value = status.activity
                _nowPlaying.value = status.track?.let { choices[it.id] }
            }
        }
    }

    override suspend fun prepare(): String? {
        // A previous session may still be sending its final pause. Let it
        // finish, so two loops never talk to Spotify at once.
        loop?.let { old ->
            if (old.isActive) withTimeoutOrNull(4000) { old.join() }
            old.cancel()
        }
        // Puts the volume back if the app died in the middle of a fade.
        fader.abandon()
        choices.clear()

        // Held for the whole session. A bound app is not put to sleep by
        // battery optimisation, which is what makes Spotify vanish from its
        // own device list a few minutes after it stops playing.
        keepAlive.bind()

        val error = withContext(Dispatchers.IO) { player.connect() }
        if (error != null) {
            keepAlive.unbind()
            return error
        }
        loop = scope.launch(Dispatchers.IO) { player.run() }
        return null
    }

    override fun play(choice: TrackChoice, crossfadeMs: Long) {
        // The track plays at its own tempo, so that is what is recorded,
        // at whichever octave the selector matched it. Recording the target
        // instead is what once made a half time match look 70 BPM wrong.
        val honest = choice.copy(speed = 1.0, effectiveBpm = choice.effectiveBpm / choice.speed)
        choices[choice.track.id] = honest
        _nowPlaying.value = honest
        val stream = choice.track.toStream()

        // Something audible is being replaced mid-song: fade it out first.
        // Starting from silence, or after a track that failed, there is
        // nothing to fade, and waiting would only delay the music.
        val now = player.status.value
        val audible = now.track != null && now.confirmed && now.held == null
        if (audible || fader.busy) fader.cutTo(stream) else player.play(stream)
    }

    override fun queueNext(choice: TrackChoice): Boolean {
        val honest = choice.copy(speed = 1.0, effectiveBpm = choice.effectiveBpm / choice.speed)
        choices[choice.track.id] = honest
        return player.queueNext(choice.track.toStream())
    }

    /** Nothing can be stretched. The session decides when to swap instead. */
    override fun applyTempo(targetBpm: Double): Boolean = true

    override fun nearingEnd(): Boolean = player.nearingEnd()

    override fun pause() = player.pause("Paused")

    /** A pause with a reason the session screen shows, like "Watch is off your wrist". */
    override fun pauseBecause(reason: String) = player.pause(reason)

    override fun resume() = player.resume()

    override fun stop() {
        fader.abandon()
        // A session that ends mid fade-out leaves the volume where the user had it.
        masterVolume = 1f
        player.stop()
        keepAlive.unbind()
        _nowPlaying.value = null
    }

    override fun release() {
        fader.abandon()
        loop?.cancel()
        loop = null
        keepAlive.unbind()
    }

    // ---- fading across a cut -----------------------------------------------

    private val fader = Fader()

    /**
     * Turns a mid-song cut into a dip: fade out, change track, fade back in.
     *
     * Spotify's own Crossfade and Automix only act when a track ends by
     * itself, and no API can switch them on or trigger them. A play command
     * is always a hard cut. Nor can Spotify's volume be set per app: the Web
     * API's volume call is refused for phones. But this app runs on the same
     * phone, so it can ramp the phone's media volume around the cut, which is
     * the same thing heard from the speaker.
     *
     * The volume is the user's, so three rules. It always goes back to where
     * it was. If the user moves it during a fade, the fade stops and their
     * level stands. And the level to go back to is written down before the
     * first step, so if the app dies halfway the next session restores it
     * instead of leaving the phone silent.
     */
    private inner class Fader {
        private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        private val prefs = context.getSharedPreferences("bpmusic_fade", Context.MODE_PRIVATE)

        private var job: Job? = null
        @Volatile private var pending: StreamTrack? = null
        /** What this fader last set, to tell its own changes from the user's. */
        @Volatile private var expected = -1

        val busy: Boolean get() = job?.isActive == true

        /** Fade out, play [track], fade back in. Repeat calls mid-fade just change the track. */
        @Synchronized
        fun cutTo(track: StreamTrack) {
            pending = track
            if (busy) return
            job = scope.launch { run() }
        }

        private suspend fun run() {
            val original = audio.getStreamVolume(STREAM)
            if (original <= 0) {
                // Muted already. Nothing to fade, just change track.
                pending?.let { pending = null; player.play(it) }
                return
            }
            prefs.edit().putInt(KEY_RESTORE, original).apply()
            expected = original
            try {
                for (step in 1..STEPS) {
                    if (!setIfStillOurs(original * (STEPS - step) / STEPS)) break
                    delay(FADE_OUT_MS / STEPS)
                }
                // Send the newest track asked for, and keep doing so if
                // another arrives while waiting: the volume stays down until
                // the last one has started.
                while (true) {
                    val track = pending ?: break
                    pending = null
                    player.play(track)
                    withTimeoutOrNull(START_WAIT_MS) {
                        player.status.first {
                            (it.confirmed && it.track?.id == track.id) || it.track == null || it.held != null
                        }
                    }
                }
                // Spotify reports a track as playing a moment before sound
                // reaches the speaker. Fading up into that gap is heard as a
                // click of silence at full volume.
                delay(SETTLE_MS)
                for (step in 1..STEPS) {
                    if (!setIfStillOurs(original * step / STEPS)) break
                    delay(FADE_IN_MS / STEPS)
                }
            } finally {
                // However it ended, cancelled included, put the level back
                // unless the user has taken it over.
                setIfStillOurs(original)
                expected = -1
                prefs.edit().remove(KEY_RESTORE).apply()
            }
        }

        /** Stops any fade and puts the volume back. For stop and release. */
        fun abandon() {
            job?.cancel()
            job = null
            pending = null
            // A fade cut short by the app dying left its level written down.
            val saved = prefs.getInt(KEY_RESTORE, -1)
            if (saved >= 0 && expected < 0) {
                runCatching { audio.setStreamVolume(STREAM, saved, 0) }
                prefs.edit().remove(KEY_RESTORE).apply()
            }
        }

        /**
         * Set the volume, unless it is no longer what this fader left it at.
         * A different level means the user pressed a volume key, and from
         * then on the volume is theirs.
         */
        private fun setIfStillOurs(level: Int): Boolean {
            val now = runCatching { audio.getStreamVolume(STREAM) }.getOrDefault(-1)
            if (now != expected) {
                if (expected >= 0) SpotifyLog.add("volume changed by hand during a fade, leaving it there")
                expected = -1
                return false
            }
            runCatching { audio.setStreamVolume(STREAM, level, 0) }
            expected = level
            return true
        }
    }

    /**
     * Plays one track for a few seconds and says in plain words what
     * happened. For the diagnostics button, so "it does not work" can be
     * answered from the phone, without a cable.
     */
    suspend fun selfTest(sample: Track?): String {
        SpotifyLog.add("---- playback test ----")
        val me = http.get("/me").json()
        val who = me?.optString("display_name").orEmpty().ifEmpty { "unknown" }
        val product = me?.optString("product").orEmpty()
        SpotifyLog.add("account: $who${if (product.isNotEmpty()) ", $product" else ""}")
        if (me == null) return "Could not read the Spotify account. Check the connection, or disconnect and connect Spotify again."
        if (product.isNotEmpty() && product != "premium") {
            return "This Spotify account is $product. Spotify only lets Premium accounts be controlled by other apps."
        }

        prepare()?.let { return it }
        if (sample == null) {
            stop()
            return "Spotify is reachable on ${player.deviceName}. Import a playlist to test playing a track."
        }

        play(TrackChoice(sample, 1.0, sample.bpm ?: 0.0))
        var verdict = "Spotify did not start \"${sample.title}\" within 45 seconds. The log has the details."
        val finished = withTimeoutOrNull(45_000) {
            while (true) {
                val status = player.status.value
                if (status.confirmed) {
                    verdict = "Working. \"${sample.title}\" is playing on ${player.deviceName}."
                    break
                }
                if (status.track == null) {
                    verdict = status.problem
                        ?: "Spotify accepted \"${sample.title}\" but never started it. Try playing that track in Spotify itself."
                    break
                }
                delay(500)
            }
            true
        }
        if (finished == true && player.status.value.confirmed) delay(5000)
        stop()
        SpotifyLog.add("test result: $verdict")
        return verdict
    }

    // ---- waking Spotify -----------------------------------------------------

    /**
     * A bare binding to Spotify's media browser service, the one Android Auto
     * and car stereos connect to. Nothing is asked of it. Being bound is the
     * whole point: Android starts the process if it is not running and keeps
     * it at our priority for as long as the binding is held.
     */
    private inner class KeepAlive {
        private var connection: ServiceConnection? = null

        @Synchronized
        fun bind(): Boolean {
            if (connection != null) return true
            val probe = Intent(MEDIA_BROWSER_ACTION).setPackage(SPOTIFY_PACKAGE)
            val service = runCatching {
                context.packageManager.queryIntentServices(probe, 0).firstOrNull()?.serviceInfo
            }.getOrNull()
            if (service == null) {
                SpotifyLog.add("Spotify's media service was not found. Is Spotify installed?")
                return false
            }
            val candidate = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    SpotifyLog.add("bound to Spotify, it will be kept awake")
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    SpotifyLog.add("Spotify's process went away")
                }
            }
            val intent = Intent(MEDIA_BROWSER_ACTION)
                .setComponent(ComponentName(service.packageName, service.name))
            val bound = runCatching {
                context.bindService(intent, candidate, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
            }.getOrElse {
                SpotifyLog.add("binding to Spotify failed: ${it.javaClass.simpleName}")
                false
            }
            if (bound) {
                connection = candidate
            } else {
                runCatching { context.unbindService(candidate) }
            }
            return bound
        }

        @Synchronized
        fun unbind() {
            connection?.let { runCatching { context.unbindService(it) } }
            connection = null
        }
    }

    /**
     * Opens Spotify so it registers as a device, then comes straight back.
     *
     * Android forbids apps in the background from putting themselves on
     * screen, and once Spotify is in front that is what this app is. The one
     * allowance is a grace period of a few seconds after an app has started
     * or finished an activity of its own. So Spotify is opened from a
     * throwaway activity that finishes at once, and the return happens inside
     * the window that leaves open.
     */
    private suspend fun openSpotifyBriefly(): Boolean {
        if (context.packageManager.getLaunchIntentForPackage(SPOTIFY_PACKAGE) == null) {
            SpotifyLog.add("Spotify cannot be opened. Is it installed?")
            return false
        }
        val started = runCatching {
            context.startActivity(
                Intent(context, WakeSpotifyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        started.exceptionOrNull()?.let { SpotifyLog.add("could not open Spotify: ${it.javaClass.simpleName}") }
        if (started.isFailure) return false

        scope.launch {
            delay(RETURN_AFTER_MS)
            runCatching {
                context.startActivity(
                    Intent(context, com.bpmusic.mobile.MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                )
            }
        }
        return true
    }

    /**
     * Every name this phone might be listed under. Spotify uses the name set
     * in Android settings, Samsung keeps a second one for Bluetooth, and some
     * builds fall back to the model code.
     */
    private fun deviceNames(): List<String> = listOfNotNull(
        runCatching {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull(),
        runCatching {
            Settings.Secure.getString(context.contentResolver, "bluetooth_name")
        }.getOrNull(),
        Build.MODEL,
        "${Build.MANUFACTURER} ${Build.MODEL}",
    )

    // ---- the Web API, as the player sees it --------------------------------

    private inner class WebApi : ConnectApi {

        override suspend fun devices(): List<ConnectDevice>? {
            val json = http.get("/me/player/devices").json() ?: return null
            val array = json.optJSONArray("devices") ?: return emptyList()
            val result = mutableListOf<ConnectDevice>()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id")
                if (id.isEmpty() || id == "null") continue
                result += ConnectDevice(
                    id = id,
                    name = item.optString("name"),
                    type = item.optString("type"),
                    active = item.optBoolean("is_active"),
                    restricted = item.optBoolean("is_restricted"),
                )
            }
            return result
        }

        override suspend fun snapshot(): PlayerSnapshot? {
            val answer = http.get("/me/player")
            // 204 is Spotify's way of saying no player is active.
            if (answer.code == 204 || (answer.ok && answer.body.isBlank())) return PlayerSnapshot.NOTHING
            val state = answer.json() ?: return null
            val device = state.optJSONObject("device")
            val item = state.optJSONObject("item")
            return PlayerSnapshot(
                deviceId = device?.optString("id")?.takeIf { it.isNotEmpty() && it != "null" },
                deviceName = device?.optString("name"),
                isPlaying = state.optBoolean("is_playing"),
                uri = item?.optString("uri")?.takeIf { it.isNotEmpty() },
                title = item?.optString("name")?.takeIf { it.isNotEmpty() },
                progressMs = state.optLong("progress_ms", 0L),
                durationMs = item?.optLong("duration_ms", 0L) ?: 0L,
            )
        }

        override suspend fun play(deviceId: String, uri: String): CommandResult {
            val body = JSONObject().put("uris", JSONArray().put(uri)).toString()
            return command("PUT", "/me/player/play?device_id=${encode(deviceId)}", body)
        }

        override suspend fun resume(deviceId: String): CommandResult =
            command("PUT", "/me/player/play?device_id=${encode(deviceId)}", null)

        override suspend fun queue(deviceId: String, uri: String): CommandResult =
            command("POST", "/me/player/queue?uri=${encode(uri)}&device_id=${encode(deviceId)}", null)

        override suspend fun transfer(deviceId: String, play: Boolean): CommandResult {
            val body = JSONObject()
                .put("device_ids", JSONArray().put(deviceId))
                .put("play", play)
                .toString()
            return command("PUT", "/me/player", body)
        }

        override suspend fun pause(deviceId: String): CommandResult =
            command("PUT", "/me/player/pause?device_id=${encode(deviceId)}", null)

        override suspend fun repeatOff(deviceId: String): CommandResult =
            command("PUT", "/me/player/repeat?state=off&device_id=${encode(deviceId)}", null)

        private suspend fun command(method: String, path: String, body: String?): CommandResult {
            val answer = http.send(method, path, body)
            return CommandResult(answer.code, answer.message())
        }

        private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    }

    private fun Track.toStream() = StreamTrack(id = id, uri = uri, title = title, durationMs = durationMs)

    private companion object {
        const val SPOTIFY_PACKAGE = "com.spotify.music"
        const val MEDIA_BROWSER_ACTION = "android.media.browse.MediaBrowserService"

        /** Inside Android's grace period for coming back to the foreground. */
        const val RETURN_AFTER_MS = 4500L

        const val STREAM = AudioManager.STREAM_MUSIC
        const val KEY_RESTORE = "restore_volume"

        /** Volume steps per fade. Phones have about fifteen levels, so more buys nothing. */
        const val STEPS = 12
        const val FADE_OUT_MS = 1400L
        const val FADE_IN_MS = 1600L
        const val SETTLE_MS = 300L

        /** Longest the music stays faded out waiting for Spotify to start the next track. */
        const val START_WAIT_MS = 6000L
    }
}
