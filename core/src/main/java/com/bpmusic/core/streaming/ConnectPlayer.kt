package com.bpmusic.core.streaming

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.min

/** One way of getting the streaming app to show up as a device. */
class Waker(
    val label: String,
    /** Seconds to keep looking for the device after this was tried. */
    val patienceSec: Int,
    /** Safe to repeat mid-session, because it shows nothing on screen. */
    val quiet: Boolean,
    val wake: suspend () -> Boolean,
)

data class PlayerTiming(
    /** Never send two commands closer together than this. */
    val minGapMs: Long = 700,
    val pollPlayingMs: Long = 2000,
    val pollVerifyingMs: Long = 1000,
    /** How long a track gets to start before something else is tried. */
    val verifyTimeoutMs: Long = 8000,
    val nudgeWaitMs: Long = 2500,
    /** Breathing space after three tracks in a row failed to start. */
    val cooldownMs: Long = 20_000,
    /** Queue the next track when this much of the current one is left. */
    val endThresholdMs: Long = 12_000,
    val idleStepMs: Long = 500,
)

data class PlayerStatus(
    /** What should be playing. Set the moment it is asked for. */
    val track: StreamTrack? = null,
    /** True once the service has been seen actually playing [track]. */
    val confirmed: Boolean = false,
    val queued: StreamTrack? = null,
    /** Why playback is being left alone, for example "Paused in Spotify". */
    val held: String? = null,
    val problem: String? = null,
    /** What connecting is doing right now. Null when idle. */
    val activity: String? = null,
)

/**
 * Drives a remote player and, unlike the version it replaces, checks that
 * what it asked for actually happened.
 *
 * A streaming service's remote control is a set of commands that are accepted
 * immediately and carried out later, or not at all. A play command returns
 * success when the server has taken the request, not when sound has started.
 * The device may be asleep, the track may be unavailable, or the command may
 * simply be overtaken by another one sent a moment later. An earlier version
 * of this app fired commands and assumed the best, and each of those cases
 * looked the same from inside: everything reported success and nothing played.
 *
 * So this is a small state machine with three rules.
 *
 *  1. One thing at a time. Every command goes out from a single loop, in
 *     order, never closer together than [PlayerTiming.minGapMs]. Callers do
 *     not send commands; they say what they want and the loop works towards
 *     it. If three different tracks are asked for in a second, only the last
 *     is ever sent.
 *  2. Trust the player, not the response. After a play command the loop
 *     watches the reported state until the right track is really playing on
 *     the right device. Reported state lags by seconds, so it waits before
 *     doubting, and it never resends just because the answer is late.
 *  3. Escalate, then give up on the track, not on the session. If the track
 *     does not start, the device is nudged, then woken, then the track is
 *     marked as rejected so the caller picks another. Three tracks failing in
 *     a row is not about the tracks, and is reported as a problem instead.
 *
 * It also leaves the user alone. If playback is paused from Spotify or moved
 * to another device, the loop notices, says so, and stops sending commands
 * until they come back.
 *
 * No Android and no HTTP in here, on purpose: see the tests.
 */
class ConnectPlayer(
    private val api: ConnectApi,
    private val matcher: DeviceMatcher,
    private val wakers: List<Waker> = emptyList(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val log: (String) -> Unit = {},
    private val timing: PlayerTiming = PlayerTiming(),
    /** Replaces real waiting in tests. Null means wait for real. */
    private val sleeper: (suspend (Long) -> Unit)? = null,
) {
    private enum class Phase { IDLE, VERIFYING, PLAYING, HELD }

    private class Request(val track: StreamTrack, val generation: Long)

    private val kick = Channel<Unit>(Channel.CONFLATED)
    private val generations = AtomicLong()

    private val _status = MutableStateFlow(PlayerStatus())
    val status: StateFlow<PlayerStatus> = _status

    @Volatile private var deviceId: String? = null

    @Volatile var deviceName: String? = null
        private set

    // What callers want. Written from any thread, read by the loop.
    @Volatile private var wantPlay: Request? = null
    @Volatile private var wantQueue: Request? = null
    @Volatile private var wantResume = false
    @Volatile private var wantPause: String? = null
    @Volatile private var wantStop = false
    @Volatile private var finished = true

    // Owned by the loop.
    private var phase = Phase.IDLE
    private var sentGeneration = 0L
    private var queuedGeneration = 0L
    private var rung = 0
    private var phaseSince = 0L
    private var replayAt = 0L
    private var lastCommandAt = Long.MIN_VALUE / 2
    private var lastPollAt = Long.MIN_VALUE / 2
    private var cooldownUntil = 0L
    private var consecutiveFailures = 0
    private var transientRetries = 0
    private var oddPolls = 0
    private var repeatCleared = false
    private var lastProgressMs = 0L
    @Volatile private var queueFailedFor: String? = null

    // Position, extrapolated between polls so callers get a moving clock.
    @Volatile private var posMs = 0L
    @Volatile private var posAt = 0L
    @Volatile private var posRunning = false
    @Volatile private var durMs = 0L

    private val rejectedIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Tracks that were asked for and never started. Do not pick these again. */
    val rejected: Set<String> get() = rejectedIds

    val isRunning: Boolean get() = !finished

    // ---- what callers may ask for ------------------------------------------

    fun play(track: StreamTrack) {
        wantQueue = null
        wantPlay = Request(track, generations.incrementAndGet())
        posMs = 0
        posAt = clock()
        posRunning = false
        durMs = track.durationMs
        mutate { it.copy(track = track, confirmed = false, queued = null) }
        kick.trySend(Unit)
    }

    /**
     * Line a track up to follow the current one. False when that is not
     * possible right now, which is the caller's cue to cut to it later.
     */
    fun queueNext(track: StreamTrack): Boolean {
        val now = _status.value
        val current = now.track
        if (current == null || !now.confirmed || now.held != null) return false
        if (queueFailedFor == current.id) return false
        wantQueue = Request(track, generations.incrementAndGet())
        mutate { it.copy(queued = track) }
        kick.trySend(Unit)
        return true
    }

    fun nearingEnd(): Boolean {
        val now = _status.value
        val current = now.track
        if (current == null || !now.confirmed || now.queued != null || now.held != null) return false
        if (queueFailedFor == current.id) return false
        val duration = durMs
        if (duration <= 0) return false
        return duration - positionMs() <= timing.endThresholdMs
    }

    fun positionMs(): Long {
        val base = if (posRunning) posMs + (clock() - posAt) else posMs
        val duration = durMs
        return if (duration > 0) base.coerceIn(0, duration) else base.coerceAtLeast(0)
    }

    /** The user asked to carry on after a hold. */
    fun resume() {
        wantResume = true
        kick.trySend(Unit)
    }

    /**
     * Pause on the app's own initiative, for example because the watch came
     * off the wrist. Lands in the same hold as a pause made in Spotify, with
     * [reason] as the explanation, and [resume] carries on from it.
     */
    fun pause(reason: String) {
        wantPause = reason
        kick.trySend(Unit)
    }

    fun stop() {
        wantStop = true
        kick.trySend(Unit)
    }

    // ---- connecting ---------------------------------------------------------

    /**
     * Find this phone among the account's devices, waking the streaming app
     * if it is not listed. Returns null on success, or a message for the user.
     */
    suspend fun connect(): String? {
        wantStop = false
        wantPlay = null
        wantQueue = null
        wantResume = false
        phase = Phase.IDLE
        sentGeneration = generations.get()
        queuedGeneration = generations.get()
        rung = 0
        replayAt = 0
        cooldownUntil = 0
        consecutiveFailures = 0
        transientRetries = 0
        oddPolls = 0
        repeatCleared = false
        lastProgressMs = 0
        queueFailedFor = null
        rejectedIds.clear()
        posRunning = false
        _status.value = PlayerStatus(activity = "Checking Spotify")

        try {
            var devices = api.devices()
            if (devices == null) {
                nap(1000)
                devices = api.devices()
            }
            if (devices == null) {
                log("could not list devices")
                return "Could not reach Spotify. Check the connection and try again. " +
                    "If it keeps happening, disconnect Spotify in the menu and connect it again."
            }
            log("devices: ${describe(devices)}")
            var mine = matcher.pick(devices)

            for (waker in wakers) {
                if (mine != null) break
                mutate { it.copy(activity = waker.label) }
                log("this phone is not listed, trying: ${waker.label}")
                val woke = try {
                    waker.wake()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("${waker.label} failed: $e")
                    false
                }
                if (!woke) continue
                for (second in 0 until waker.patienceSec) {
                    nap(1000)
                    val seen = api.devices() ?: continue
                    devices = seen
                    mine = matcher.pick(seen)
                    if (mine != null) break
                }
            }

            val found = mine
            if (found == null) {
                log("gave up, devices seen: ${describe(devices.orEmpty())}")
                val others = devices.orEmpty().joinToString { it.name }
                return "Spotify did not show up on this phone. Open the Spotify app, " +
                    "check it is signed in to the same account, then press Start again." +
                    if (others.isNotEmpty()) " Devices Spotify does list: $others." else ""
            }

            deviceId = found.id
            deviceName = found.name
            log("using ${found.name}")
            if (!found.active) {
                mutate { it.copy(activity = "Moving playback to this phone") }
                val result = api.transfer(found.id, play = false)
                lastCommandAt = clock()
                log("transfer -> ${result.code} ${result.detail}".trim())
            }
            finished = false
            return null
        } finally {
            mutate { it.copy(activity = null) }
        }
    }

    // ---- the loop -----------------------------------------------------------

    /** Runs until [stop]. Call after a successful [connect]. */
    suspend fun run() {
        while (true) {
            val wait = try {
                step()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("player loop error: $e")
                1000L
            }
            if (finished) return
            idle(wait)
        }
    }

    /**
     * One decision. Returns how long to rest before the next. Public so the
     * tests can drive it with a fake clock instead of waiting for real.
     */
    suspend fun step(): Long {
        val now = clock()
        if (wantStop) {
            finishUp()
            return 0
        }
        val device = deviceId ?: return timing.idleStepMs
        val gap = now - lastCommandAt

        val pauseFor = wantPause
        if (pauseFor != null) {
            wantPause = null
            if (phase == Phase.PLAYING || phase == Phase.VERIFYING) {
                val result = api.pause(device)
                lastCommandAt = clock()
                log("pause ($pauseFor) -> ${result.code} ${result.detail}".trim())
                hold(pauseFor)
                return timing.pollPlayingMs
            }
        }

        if (wantResume) {
            wantResume = false
            if (phase == Phase.HELD && _status.value.track != null) {
                val result = api.resume(device)
                lastCommandAt = clock()
                log("resume -> ${result.code} ${result.detail}".trim())
                mutate { it.copy(held = null, confirmed = false) }
                beginVerifying(firstRung = 0)
                return timing.pollVerifyingMs
            }
        }

        // A new track was asked for. Only the newest request is ever sent.
        val request = wantPlay
        if (request != null && request.generation != sentGeneration && phase != Phase.HELD) {
            if (now < cooldownUntil) return min(cooldownUntil - now, 1000L)
            if (gap < timing.minGapMs) return timing.minGapMs - gap
            sendPlay(device, request)
            return timing.pollVerifyingMs
        }

        val queue = wantQueue
        if (queue != null && queue.generation != queuedGeneration && phase == Phase.PLAYING) {
            if (gap < timing.minGapMs) return timing.minGapMs - gap
            sendQueue(device, queue)
            return 1000L
        }

        if (phase == Phase.IDLE) return timing.idleStepMs

        // The device was nudged a moment ago. If that alone did not start the
        // track, send it again now.
        if (phase == Phase.VERIFYING && replayAt != 0L) {
            if (now < replayAt) return min(replayAt - now, timing.pollVerifyingMs)
            replayAt = 0
            val track = _status.value.track
            if (track != null) {
                val snapshot = api.snapshot()
                lastPollAt = clock()
                if (snapshot != null && isPlayingHere(snapshot, track)) {
                    confirm(snapshot, clock())
                    return timing.pollPlayingMs
                }
                val result = api.play(deviceId ?: device, track.uri)
                lastCommandAt = clock()
                phaseSince = clock()
                log("play again: ${track.title} -> ${result.code} ${result.detail}".trim())
            }
            return timing.pollVerifyingMs
        }

        val interval = if (phase == Phase.VERIFYING) timing.pollVerifyingMs else timing.pollPlayingMs
        val sincePoll = now - lastPollAt
        if (sincePoll < interval) return interval - sincePoll

        lastPollAt = now
        val snapshot = api.snapshot()
        if (snapshot == null) {
            if (phase == Phase.VERIFYING) checkTimeout(clock(), null)
        } else {
            observe(snapshot, clock())
        }
        return if (phase == Phase.VERIFYING) timing.pollVerifyingMs else timing.pollPlayingMs
    }

    private suspend fun sendPlay(device: String, request: Request) {
        sentGeneration = request.generation
        queueFailedFor = null
        val track = request.track
        val result = api.play(device, track.uri)
        lastCommandAt = clock()
        log("play: ${track.title} -> ${result.code} ${result.detail}".trim())

        when {
            result.ok -> {
                transientRetries = 0
                // After one failure, later tracks get a short leash so a real
                // problem is found in seconds rather than half a minute each.
                beginVerifying(firstRung = if (consecutiveFailures in 1..2) LAST_RUNG else 0)
            }
            result.deviceGone -> {
                // The device id went stale, usually after a long pause.
                val again = api.devices()?.let { matcher.pick(it) }
                if (again != null && transientRetries < MAX_TRANSIENT) {
                    transientRetries++
                    deviceId = again.id
                    deviceName = again.name
                    sentGeneration = -1
                    log("device id changed, using ${again.name}")
                } else {
                    transientRetries = 0
                    giveUpOn(track, "this phone is no longer listed by Spotify", blameTrack = false)
                }
            }
            result.transient && transientRetries < MAX_TRANSIENT -> {
                transientRetries++
                sentGeneration = -1
                cooldownUntil = clock() + 2000
            }
            else -> {
                transientRetries = 0
                giveUpOn(track, "Spotify refused it (${result.code} ${result.detail})".trim(), blameTrack = result.code == 403)
                mutate { it.copy(problem = explain(result)) }
            }
        }
    }

    private suspend fun sendQueue(device: String, request: Request) {
        queuedGeneration = request.generation
        val result = api.queue(device, request.track.uri)
        lastCommandAt = clock()
        log("queue: ${request.track.title} -> ${result.code} ${result.detail}".trim())
        if (!result.ok) {
            // Remember, so the caller is not told to queue again every tick.
            // The track will simply be cut to when this one ends.
            queueFailedFor = _status.value.track?.id
            wantQueue = null
            mutate { it.copy(queued = null) }
        }
    }

    private fun beginVerifying(firstRung: Int) {
        phase = Phase.VERIFYING
        rung = firstRung
        phaseSince = clock()
        replayAt = 0
        oddPolls = 0
    }

    private suspend fun observe(snapshot: PlayerSnapshot, now: Long) {
        val status = _status.value
        val track = status.track
        if (track == null) {
            phase = Phase.IDLE
            return
        }
        val here = snapshot.deviceId != null && snapshot.deviceId == deviceId

        when (phase) {
            Phase.VERIFYING -> {
                if (isPlayingHere(snapshot, track)) confirm(snapshot, now) else checkTimeout(now, snapshot)
            }

            Phase.PLAYING -> {
                val queued = status.queued
                when {
                    here && queued != null && matches(snapshot, queued) -> {
                        log("now playing the queued track: ${queued.title}")
                        wantQueue = null
                        queueFailedFor = null
                        oddPolls = 0
                        lastProgressMs = 0
                        mutate { it.copy(track = queued, queued = null, confirmed = true) }
                        sync(snapshot, now)
                    }
                    here && snapshot.isPlaying && matches(snapshot, track) -> {
                        oddPolls = 0
                        // The same track, but its position jumped back: it
                        // started over instead of moving on. Repeat is on, or
                        // the queue was ignored. Either way the session would
                        // sit on this song forever, so cut to the next one.
                        val restarted = snapshot.progressMs + RESTART_SLACK_MS < lastProgressMs &&
                            lastProgressMs > snapshot.durationMs - 2 * timing.endThresholdMs
                        sync(snapshot, now)
                        if (restarted) {
                            log("the track started over instead of ending")
                            api.repeatOff(deviceId ?: return)
                            lastCommandAt = clock()
                            if (queued != null) {
                                play(queued)
                            } else {
                                lose(track)
                            }
                        }
                    }
                    here && snapshot.isPlaying -> {
                        // Something else is playing: autoplay took over at the
                        // end of the track, or the user picked a song. Twice
                        // in a row, because one odd reading is just lag.
                        if (++oddPolls >= 2) {
                            log("Spotify moved on to ${snapshot.title}, taking over again")
                            lose(track)
                        }
                    }
                    !snapshot.isPlaying && (here || snapshot.deviceId == null) -> {
                        posMs = positionMs()
                        posRunning = false
                        val ended = !matches(snapshot, track) ||
                            snapshot.progressMs < 1500 ||
                            (snapshot.durationMs > 0 && snapshot.progressMs >= snapshot.durationMs - 3000)
                        if (++oddPolls >= 2) {
                            if (ended) {
                                log("track ended")
                                lose(track)
                            } else {
                                hold("Paused in Spotify")
                            }
                        }
                    }
                    else -> {
                        if (++oddPolls >= 2) hold("Playing on ${snapshot.deviceName ?: "another device"}")
                    }
                }
            }

            Phase.HELD -> {
                if (here && snapshot.isPlaying) {
                    if (matches(snapshot, track)) {
                        log("playback resumed")
                        phase = Phase.PLAYING
                        oddPolls = 0
                        mutate { it.copy(held = null) }
                        sync(snapshot, now)
                    } else {
                        log("playback resumed with ${snapshot.title}, taking over again")
                        mutate { it.copy(held = null) }
                        lose(track)
                    }
                }
            }

            Phase.IDLE -> Unit
        }
    }

    private suspend fun confirm(snapshot: PlayerSnapshot, now: Long) {
        // Once per session, as soon as there is a player to talk to. Repeat
        // is a setting of the user's own listening that would quietly break
        // ours: with "repeat one" on, no track ever ends.
        if (!repeatCleared) {
            repeatCleared = true
            val device = deviceId
            if (device != null) {
                val result = api.repeatOff(device)
                lastCommandAt = clock()
                log("repeat off -> ${result.code} ${result.detail}".trim())
            }
        }

        phase = Phase.PLAYING
        replayAt = 0
        oddPolls = 0
        consecutiveFailures = 0
        cooldownUntil = 0
        mutate { it.copy(confirmed = true, problem = null, held = null) }
        lastProgressMs = 0
        sync(snapshot, now)
        log("playing: ${snapshot.title}")
    }

    private suspend fun checkTimeout(now: Long, snapshot: PlayerSnapshot?) {
        if (replayAt != 0L) return
        val waited = now - phaseSince
        if (waited < timing.verifyTimeoutMs) return

        val track = _status.value.track ?: return
        val device = deviceId ?: return
        log("not playing after ${waited / 1000}s, Spotify says: ${describe(snapshot)}")

        when (rung) {
            0 -> {
                // Make this device the active one and tell it to play. If the
                // track is loaded but stuck, this alone starts it.
                rung = 1
                val result = api.transfer(device, play = true)
                lastCommandAt = clock()
                phaseSince = clock()
                replayAt = clock() + timing.nudgeWaitMs
                log("nudge: transfer with play -> ${result.code} ${result.detail}".trim())
            }
            1 -> {
                // Wake the app without showing it, find the device again in
                // case its id changed, and send the track once more.
                rung = LAST_RUNG
                for (waker in wakers) {
                    if (!waker.quiet) continue
                    try {
                        waker.wake()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log("${waker.label} failed: $e")
                    }
                }
                val again = api.devices()?.let { matcher.pick(it) }
                if (again != null) {
                    deviceId = again.id
                    deviceName = again.name
                }
                val result = api.play(deviceId ?: device, track.uri)
                lastCommandAt = clock()
                phaseSince = clock()
                log("after waking, play: ${track.title} -> ${result.code} ${result.detail}".trim())
            }
            else -> giveUpOn(track, "Spotify accepted it but never started it", blameTrack = true)
        }
    }

    private fun giveUpOn(track: StreamTrack, reason: String, blameTrack: Boolean) {
        log("giving up on ${track.title}: $reason")
        if (blameTrack) rejectedIds += track.id
        consecutiveFailures++
        phase = Phase.IDLE
        replayAt = 0
        posRunning = false
        clear(track)

        if (consecutiveFailures >= 3) {
            // Three in a row is not three bad tracks. Stop blaming them, say
            // what is going on, and slow down instead of hammering.
            rejectedIds.clear()
            cooldownUntil = clock() + timing.cooldownMs
            mutate {
                it.copy(
                    problem = "Spotify takes the command but does not start playing. " +
                        "Open Spotify, press play on any song, then come back here.",
                )
            }
        }
    }

    /** Whatever was playing is gone. Clear it so the caller picks again. */
    private fun lose(track: StreamTrack) {
        phase = Phase.IDLE
        oddPolls = 0
        posRunning = false
        wantQueue = null
        clear(track)
    }

    /**
     * Report that nothing is playing, unless the caller has already asked for
     * a different track in the meantime. Without the check, the failure of an
     * old request would erase the new one before it was ever sent.
     */
    private fun clear(track: StreamTrack) {
        mutate {
            if (it.track?.id == track.id) it.copy(track = null, confirmed = false, queued = null) else it
        }
    }

    private fun hold(reason: String) {
        log("leaving playback alone: $reason")
        phase = Phase.HELD
        oddPolls = 0
        posMs = positionMs()
        posRunning = false
        mutate { it.copy(held = reason) }
    }

    private suspend fun finishUp() {
        val device = deviceId
        // Only pause what this app started. A hold means the user already
        // paused, or took the music elsewhere, and neither is ours to touch.
        if (device != null && (phase == Phase.VERIFYING || phase == Phase.PLAYING)) {
            val result = api.pause(device)
            log("pause -> ${result.code} ${result.detail}".trim())
        }
        phase = Phase.IDLE
        posRunning = false
        wantPlay = null
        wantQueue = null
        _status.value = PlayerStatus()
        finished = true
    }

    // ---- small things -------------------------------------------------------

    private fun isPlayingHere(snapshot: PlayerSnapshot, track: StreamTrack): Boolean =
        snapshot.deviceId != null && snapshot.deviceId == deviceId &&
            snapshot.isPlaying && matches(snapshot, track)

    /**
     * By uri, or failing that by title and length. Spotify may substitute an
     * equivalent recording that is licensed in the user's country, which has
     * a different uri and is still the track that was asked for.
     */
    private fun matches(snapshot: PlayerSnapshot, track: StreamTrack): Boolean {
        if (snapshot.uri != null && snapshot.uri == track.uri) return true
        val title = snapshot.title ?: return false
        if (!title.trim().equals(track.title.trim(), ignoreCase = true)) return false
        if (snapshot.durationMs <= 0 || track.durationMs <= 0) return true
        return abs(snapshot.durationMs - track.durationMs) < 4000
    }

    private fun sync(snapshot: PlayerSnapshot, now: Long) {
        lastProgressMs = snapshot.progressMs
        posMs = snapshot.progressMs
        posAt = now
        posRunning = snapshot.isPlaying
        if (snapshot.durationMs > 0) durMs = snapshot.durationMs
    }

    private fun explain(result: CommandResult): String = when {
        result.code == 401 -> "Spotify sign-in expired. Disconnect and connect Spotify again from the menu."
        result.code == 403 && result.detail.contains("premium", ignoreCase = true) ->
            "Spotify only lets Premium accounts be controlled by other apps."
        result.code == 403 -> "Spotify refused the command: ${result.detail.ifEmpty { "no reason given" }}"
        else -> "Spotify answered with an error (${result.code}). ${result.detail}".trim()
    }

    private fun describe(devices: List<ConnectDevice>): String =
        if (devices.isEmpty()) "none"
        else devices.joinToString { "${it.name} (${it.type}${if (it.active) ", active" else ""}${if (it.restricted) ", restricted" else ""})" }

    private fun describe(snapshot: PlayerSnapshot?): String = when {
        snapshot == null -> "no answer"
        snapshot.deviceId == null -> "no active player"
        else -> "${if (snapshot.isPlaying) "playing" else "paused"} \"${snapshot.title}\" at " +
            "${snapshot.progressMs / 1000}s on ${snapshot.deviceName}" +
            if (snapshot.deviceId != deviceId) " (a different device)" else ""
    }

    private fun mutate(change: (PlayerStatus) -> PlayerStatus) {
        while (true) {
            val old = _status.value
            if (_status.compareAndSet(old, change(old))) return
        }
    }

    private suspend fun nap(ms: Long) {
        val custom = sleeper
        if (custom != null) custom(ms) else delay(ms)
    }

    private suspend fun idle(ms: Long) {
        val custom = sleeper
        when {
            custom != null -> custom(ms)
            ms <= 0 -> yield()
            else -> withTimeoutOrNull(ms) { kick.receive() }
        }
    }

    private companion object {
        const val LAST_RUNG = 2
        const val MAX_TRANSIENT = 3

        /** A position this much earlier than the last one is a restart, not jitter. */
        const val RESTART_SLACK_MS = 5000L
    }
}
