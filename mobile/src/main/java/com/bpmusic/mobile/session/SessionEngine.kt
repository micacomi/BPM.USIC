package com.bpmusic.mobile.session

import com.bpmusic.core.HeartRateFilter
import com.bpmusic.core.IntervalPhase
import com.bpmusic.core.Protocol
import com.bpmusic.core.SafetyState
import com.bpmusic.core.SessionMode
import com.bpmusic.core.SessionRecorder
import com.bpmusic.core.SessionSummary
import com.bpmusic.core.TasteEvent
import com.bpmusic.core.Track
import com.bpmusic.core.TempoController
import com.bpmusic.core.TrackChoice
import com.bpmusic.core.TrackSelector
import com.bpmusic.core.UserProfile
import com.bpmusic.core.streaming.SwapPolicy
import com.bpmusic.mobile.audio.MusicBackend
import com.bpmusic.mobile.audio.PlaybackEngine
import com.bpmusic.mobile.data.ProfileStore
import com.bpmusic.mobile.data.TasteStore
import com.bpmusic.mobile.data.TrackLibrary
import com.bpmusic.mobile.hr.HeartRateSource
import com.bpmusic.mobile.hr.WearHeartRateSource
import com.bpmusic.mobile.hr.SourceStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SessionUiState(
    val running: Boolean = false,
    val mode: SessionMode = SessionMode.WORKOUT,
    val rawHr: Double? = null,
    val filteredHr: Double? = null,
    val musicBpm: Double = 0.0,
    val targetBpm: Double = 0.0,
    val intensity: Double = 0.0,
    val safety: SafetyState = SafetyState.OK,
    val sourceStatus: SourceStatus = SourceStatus.DISCONNECTED,
    val nowPlaying: TrackChoice? = null,
    val message: String? = null,
    /** Getting ready: connecting to Spotify, waking it, finding this phone. */
    val starting: Boolean = false,
    /**
     * Set while the music is deliberately being left alone, for example
     * "Paused in Spotify". The session keeps tracking the heart but makes no
     * playback decisions until it clears.
     */
    val hold: String? = null,
    /** Sleep mode: when the music will have faded out and the session stops. */
    val sleepEndsAtMillis: Long? = null,
    /** The session just finished, for the screen after Stop. Cleared by the next start. */
    val summary: SessionSummary? = null,
    /** Interval mode: working or resting, and for how long still. */
    val interval: IntervalPhase? = null,
    /** Run mode: the runner's steps per minute, when the watch is sending it. */
    val cadence: Double? = null,
)

/**
 * The orchestrator. Everything else in the app is a component this thing wires
 * together:
 *
 *   HR source -> filter -> TempoController -> TrackSelector -> PlaybackEngine
 *
 * Two loops on purpose. Heart rate arrives at about 1 Hz and that is the rate
 * the controller thinks at. Playback decisions (bar boundaries, track ends) need
 * to be checked far more often, so they get their own faster loop.
 */
class SessionEngine(
    private val scope: CoroutineScope,
    private val library: TrackLibrary,
    private val profileStore: ProfileStore,
    private val localPlayback: PlaybackEngine,
    /** What the listener likes. Null leaves the selector on tempo alone. */
    private val taste: TasteStore? = null,
) {
    /**
     * Whichever backend this session is using. Swapped at start(), because the
     * choice is per session: local files can be stretched, Spotify cannot.
     */
    private var playback: MusicBackend = localPlayback

    /** Spotify sessions must only ever select Spotify tracks, and vice versa. */
    private var spotifyMode = false
    private val filter = HeartRateFilter()

    /**
     * Rebuilt per session. The local engine can stretch a track into place, so
     * it accepts candidates up to 20 percent away from the target. A stream
     * cannot be stretched at all, so its window is a few percent.
     */
    private var selector = TrackSelector()

    /** The last track started, so the next pick is never the same one again. */
    private var lastPlayedId: String? = null

    /** Streams only: when a track that cannot be stretched is worth replacing. */
    private var swapPolicy = SwapPolicy()
    private var policyTrackId: String? = null

    /** Longer lived than the safety message, which is recomputed every tick. */
    private var notice: String? = null

    /** Looking for a track is not free, so a miss is not retried every tick. */
    private var nextPickAtNanos = 0L

    private var controller: TempoController? = null
    private var source: HeartRateSource? = null
    private var hrJob: Job? = null
    private var controlJob: Job? = null
    private var statusJob: Job? = null

    private var lastTickNanos = 0L
    private var lastCommitBpm = 0.0
    private var lastPushMillis = 0L
    @Volatile private var lastSampleMillis = 0L

    /** Collects the session for its summary. Null between sessions. */
    private var recorder: SessionRecorder? = null

    /** When the pulse was last lost, and whether the music was paused because of it. */
    @Volatile private var pulseLostAtMillis = 0L
    private var autoPaused = false

    // For learning taste: the track being heard, since when, and whether the
    // app (not the song ending) is what replaced it.
    private var heardTrack: Track? = null
    private var heardSinceNanos = 0L
    private var cutByApp = false

    /**
     * Called when the selector has nothing near the target tempo. Set by the
     * app to go and find more music. Left null in tests, where going to the
     * network would be wrong.
     */
    var onNeedMoreMusic: ((targetBpm: Double, genres: List<String>) -> Unit)? = null

    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = _state

    /**
     * Starts a session. Returns null on success, or the reason it could not
     * start, which is also left in the state for the screen to show.
     *
     * The order is the lesson of a long bug: stop the old session first, then
     * prepare the backend. Connecting to Spotify before stopping let the stop
     * tear down the connection that had just been made, so every session
     * after the first one ran blind.
     */
    suspend fun start(
        mode: SessionMode,
        hrSource: HeartRateSource,
        backend: MusicBackend = localPlayback,
    ): String? {
        if (_state.value.starting) return null
        stop()

        val profile = profileStore.profile.value
        if (!profile.onboardingComplete) {
            return refuse(mode, "Finish setup first.")
        }
        val controllerInstance = TempoController(profile, mode)
        if (!controllerInstance.safetyPolicy.adaptiveModeAllowed) {
            return refuse(
                mode,
                "Adaptive tempo is disabled because you told us you have a " +
                    "pacemaker or ICD. Optical heart rate is unreliable with paced rhythms.",
            )
        }

        _state.value = SessionUiState(mode = mode, starting = true)
        val failure = try {
            backend.prepare()
        } catch (e: kotlinx.coroutines.CancellationException) {
            _state.value = SessionUiState(mode = mode)
            throw e
        }
        if (failure != null) return refuse(mode, failure)

        playback = backend
        // A sleep fade may have left the last session at zero.
        playback.masterVolume = 1f
        spotifyMode = backend !== localPlayback
        // A stream plays at its own tempo anyway, so every track inside its
        // window is as right as any other: the whole window is the shortlist.
        val likes: (Track) -> Double = { taste?.taste?.cost(it) ?: 0.0 }
        selector = if (backend.stretches) {
            TrackSelector(tasteCost = likes)
        } else {
            TrackSelector(minSpeed = 0.95, maxSpeed = 1.05, varietySlack = 0.05, tasteCost = likes)
        }
        swapPolicy = SwapPolicy()
        policyTrackId = null

        controller = controllerInstance
        recorder = SessionRecorder(profile, mode, System.currentTimeMillis())
        source = hrSource
        filter.reset()
        selector.reset()
        lastPlayedId = null
        heardTrack = null
        pendingAction = null
        pulseLostAtMillis = 0L
        autoPaused = false
        cutByApp = false
        notice = null
        nextPickAtNanos = 0L
        lastCommitBpm = 0.0
        lastTickNanos = System.nanoTime()
        _state.value = SessionUiState(
            running = true,
            mode = mode,
            sleepEndsAtMillis = if (mode == SessionMode.SLEEP && sleepTimerMinutes > 0) {
                System.currentTimeMillis() + sleepTimerMinutes * 60_000L
            } else {
                null
            },
        )

        statusJob = scope.launch {
            hrSource.status().collect { status ->
                _state.value = _state.value.copy(sourceStatus = status)
            }
        }

        hrJob = scope.launch {
            hrSource.samples().collect { sample ->
                // The watch source hands over its last reading straight away,
                // so the music can start without waiting for the next one.
                // An old reading is worse than none.
                if (System.currentTimeMillis() - sample.epochMillis > STALE_SAMPLE_MS) return@collect
                // The watch has lost the pulse. Forget it, including the
                // filter's memory, so the return does not average a fresh
                // reading with one from before the watch came off.
                if (Protocol.isNoPulse(sample.bpm)) {
                    losePulse()
                    return@collect
                }
                lastSampleMillis = System.currentTimeMillis()
                val filtered = filter.push(sample.bpm)
                _state.value = _state.value.copy(
                    rawHr = sample.bpm,
                    filteredHr = filtered,
                )
            }
        }

        controlJob = scope.launch {
            while (isActive) {
                tick(profile)
                delay(TICK_MS)
            }
        }
        return null
    }

    private fun refuse(mode: SessionMode, reason: String): String {
        _state.value = SessionUiState(mode = mode, message = reason)
        return reason
    }

    /** No heart rate: show none, and stop steering the music from a stale one. */
    private fun losePulse() {
        filter.reset()
        if (_state.value.filteredHr != null) pulseLostAtMillis = System.currentTimeMillis()
        _state.value = _state.value.copy(rawHr = null, filteredHr = null)
    }

    /**
     * Minutes until a Sleep session fades out and stops, 0 for no timer. Set
     * from Home before starting; only Sleep mode uses it.
     */
    @Volatile var sleepTimerMinutes: Int = 30

    /**
     * How loud a Sleep session may be right now, from 1 down to 0. The fade
     * is the last third of the timer, at most ten minutes, because a fade is
     * only heard as falling asleep, not as the music stopping, when it is
     * slow. Outside a timed Sleep session, always 1.
     */
    private fun sleepVolume(): Float {
        val end = _state.value.sleepEndsAtMillis ?: return 1f
        val remaining = end - System.currentTimeMillis()
        val total = sleepTimerMinutes * 60_000L
        val fade = (total / 3).coerceAtMost(MAX_SLEEP_FADE_MS).coerceAtLeast(1L)
        return (remaining.toFloat() / fade).coerceIn(0f, 1f)
    }

    private suspend fun tick(profile: UserProfile) {
        val controller = controller ?: return
        // The sleep timer runs on the clock, pulse or no pulse: someone
        // asleep may well have rolled off the watch's sensor.
        _state.value.sleepEndsAtMillis?.let { end ->
            if (System.currentTimeMillis() >= end) {
                stop()
                return
            }
            if (_state.value.filteredHr == null) playback.masterVolume = minOf(playback.masterVolume, sleepVolume())
        }
        // Readings that simply stop are a lost pulse too, even if nothing
        // said so: a dropped Bluetooth link, a watch that died. Without this
        // the last value stayed on screen, and in charge, indefinitely.
        if (_state.value.filteredHr != null &&
            System.currentTimeMillis() - lastSampleMillis > PULSE_TIMEOUT_MS
        ) {
            losePulse()
        }
        val hr = _state.value.filteredHr
        if (hr == null) {
            autoPauseIfWatchOff()
            return
        }
        // The pulse is back after an automatic pause: carry on.
        if (autoPaused) {
            autoPaused = false
            playback.resume()
            _state.value = _state.value.copy(message = null)
        }

        val now = System.nanoTime()
        val dt = ((now - lastTickNanos) / 1_000_000_000.0).coerceIn(0.01, 5.0)
        lastTickNanos = now

        recorder?.heartSample(hr, dt)
        // Run mode steers by stride. Only a fresh count: a stale one would
        // hold the music at a pace the runner has already left.
        val cadence = if (_state.value.mode == SessionMode.RUN) WearHeartRateSource.Cadence.fresh() else null
        val tempo = controller.update(hr, dt, cadence)
        val hold = playback.held
        // A stream plays at its own tempo, so that is the music tempo to show
        // and chart. Showing the controller's figure instead put "154" on the
        // screen over a track that was 145.
        val heard = if (playback.stretches) null else playback.nowPlaying.value?.effectiveBpm
        _state.value = _state.value.copy(
            musicBpm = heard ?: tempo.musicBpm,
            targetBpm = tempo.targetBpm,
            intensity = tempo.intensity,
            interval = tempo.interval,
            cadence = cadence,
            safety = tempo.safety,
            hold = hold,
            message = messageFor(tempo.safety) ?: playback.problem ?: notice,
        )

        // The sleep fade sets a ceiling on the volume; the safety duck works
        // underneath it and recovers only as far as the fade allows.
        val ceiling = sleepVolume()
        if (tempo.safety == SafetyState.HARD_STOP) {
            playback.masterVolume = (playback.masterVolume - 0.05f).coerceAtLeast(0.15f).coerceAtMost(ceiling)
        } else if (playback.masterVolume > ceiling) {
            playback.masterVolume = ceiling
        } else if (playback.masterVolume < ceiling) {
            playback.masterVolume = (playback.masterVolume + 0.02f).coerceAtMost(ceiling)
        }

        mirrorToWatch()

        val genres = profile.genresFor(_state.value.mode)
        val current = playback.nowPlaying.value
        // The backend owns the truth about what is playing: a queued track
        // starts on its schedule, and a track that would not start vanishes.
        if (_state.value.nowPlaying != current) {
            _state.value = _state.value.copy(nowPlaying = current)
        }
        noticeTrackChange(current, now)

        // The user paused from the Spotify app, or sent the music to a
        // speaker. Their call. Keep following the heart, touch nothing.
        if (hold != null) return

        // What to choose tracks for. A local file is stretched bar by bar, so
        // it follows the tempo as it ramps. A stream can only be replaced, and
        // replacing it for a point halfway up the ramp means replacing it
        // again a few seconds later: on a phone, heart 70 to 140 gave two cuts
        // ten seconds apart. So streams aim at where the ramp is going.
        val aim = if (playback.stretches) tempo.musicBpm else tempo.targetBpm

        // 0. The listener pressed Skip or Never again, on the phone or watch.
        val action = pendingAction
        if (action != null) {
            pendingAction = null
            if (current != null) {
                val heardFor = (now - heardSinceNanos) / 1_000_000_000.0
                val liked = taste?.taste?.isLiked(current.track.id) == true
                val event = when {
                    action == UserAction.BAN -> TasteEvent.BAN
                    // Skipping a song you have liked means "not now", not
                    // "not this". In testing, like then skip quietly took a
                    // liked artist from +1.0 down to +0.6.
                    liked -> null
                    heardFor < EARLY_SKIP_SEC -> TasteEvent.EARLY_SKIP
                    else -> TasteEvent.LATE_SKIP
                }
                event?.let { taste?.record(it, current.track) }
                recorder?.skipped()
                nextPickAtNanos = 0L
                pickAndPlay(aim, genres, excludeId = current.track.id, allowNearest = true)
                return
            }
        }

        // 1. Nothing playing.
        if (current == null) {
            if (now >= nextPickAtNanos) {
                pickAndPlay(aim, genres, crossfadeMs = 0, allowNearest = true)
            }
            return
        }

        // 2. Track is running out: hand the next one over.
        if (playback.nearingEnd()) {
            if (now >= nextPickAtNanos) {
                pickAndPlay(
                    aim, genres,
                    excludeId = current.track.id, queue = true, allowNearest = true,
                )
            }
            return
        }

        // 3. The tempo has moved.
        if (playback.stretches) {
            followByStretching(controller, aim, genres, current)
        } else {
            followBySwapping(now, aim, tempo.safety, genres, current)
        }
    }

    /**
     * The watch came off, or lost the pulse, and music is still playing with
     * nothing steering it. Give it half a minute, since a watch slipping on
     * the wrist loses the pulse for a few seconds all the time, then pause.
     * The pulse coming back resumes it, see [tick].
     */
    private fun autoPauseIfWatchOff() {
        if (autoPaused || pulseLostAtMillis == 0L) return
        if (playback.nowPlaying.value == null || playback.held != null) return
        if (System.currentTimeMillis() - pulseLostAtMillis < AUTO_PAUSE_AFTER_MS) return
        autoPaused = true
        playback.pauseBecause(WATCH_OFF)
        _state.value = _state.value.copy(message = "$WATCH_OFF. The music is paused and carries on when it is back.")
    }

    /**
     * When the playing track changes, decide whether the old one was heard
     * to its end, which counts as mild approval. Not if the app cut it for
     * tempo, the listener skipped it, or it never started at all: none of
     * those say anything about whether they liked it.
     */
    private fun noticeTrackChange(current: TrackChoice?, now: Long) {
        val id = current?.track?.id
        if (id == heardTrack?.id) return
        val previous = heardTrack
        if (previous != null && !cutByApp && previous.id !in playback.rejected) {
            taste?.record(TasteEvent.FINISHED, previous)
        }
        heardTrack = current?.track
        heardSinceNanos = now
        cutByApp = false
        current?.let { recorder?.trackStarted(it.track, it.effectiveBpm, System.currentTimeMillis()) }
    }

    /** What the listener asked for, done on the next tick by the control loop. */
    private enum class UserAction { SKIP, BAN }

    @Volatile private var pendingAction: UserAction? = null

    /** Next track now. A skip in the first half minute counts against the song's artist. */
    fun skip() {
        if (_state.value.running) pendingAction = UserAction.SKIP
    }

    /** Skip, and never play this track again in any mode. */
    fun ban() {
        if (_state.value.running) pendingAction = UserAction.BAN
    }

    /**
     * Likes the playing track, or takes the like back if it was already
     * liked. Returns whether it is liked now, or null if nothing is playing.
     */
    fun toggleLike(): Boolean? {
        val track = playback.nowPlaying.value?.track ?: return null
        val store = taste ?: return null
        return if (store.taste.isLiked(track.id)) {
            store.unlike(track)
            false
        } else {
            store.record(TasteEvent.LIKE, track)
            recorder?.liked()
            onLiked?.invoke(track)
            true
        }
    }

    /** Set by the app to also save a liked Spotify track in Spotify itself. */
    var onLiked: ((Track) -> Unit)? = null

    /** Drops the summary held for the screen after Stop. For erasure. */
    fun forgetSummary() {
        _state.value = _state.value.copy(summary = null)
    }

    /** Set by the app to keep each finished session in the history. */
    var onSessionFinished: ((SessionSummary) -> Unit)? = null

    /** Local files: nudge the playback rate, on a bar boundary so it is not heard. */
    private fun followByStretching(
        controller: TempoController,
        targetBpm: Double,
        genres: List<String>,
        current: TrackChoice,
    ) {
        val changed = kotlin.math.abs(targetBpm - lastCommitBpm) > MIN_AUDIBLE_BPM_DELTA
        if (!changed || !controller.shouldCommit(playback.positionSec, current.effectiveBpm)) return

        if (playback.applyTempo(targetBpm)) {
            lastCommitBpm = targetBpm
            _state.value = _state.value.copy(nowPlaying = playback.nowPlaying.value)
        } else if (System.nanoTime() >= nextPickAtNanos) {
            // This track cannot reach the target without sounding stretched.
            // Swap to one that can.
            pickAndPlay(targetBpm, genres, excludeId = current.track.id)
        }
    }

    /**
     * Streams: the track plays at its own tempo, so following the heart means
     * deciding when it is wrong enough to replace. [SwapPolicy] makes that
     * call, and is deliberately slow to say yes.
     */
    private fun followBySwapping(
        nowNanos: Long,
        targetBpm: Double,
        safety: SafetyState,
        genres: List<String>,
        current: TrackChoice,
    ) {
        val trackBpm = current.track.bpm ?: return
        val nowSec = nowNanos / 1_000_000_000.0
        if (current.track.id != policyTrackId) {
            policyTrackId = current.track.id
            swapPolicy.onTrackStarted(nowSec)
        }
        val swap = swapPolicy.shouldSwap(nowSec, targetBpm, trackBpm, safety)
        if (!swap) {
            // Back in step with the heart, so any "looking for something
            // closer" message has served its purpose.
            if (swapPolicy.fits(targetBpm, trackBpm)) notice = null
            return
        }
        if (nowNanos < nextPickAtNanos) return
        // No fallback to the nearest track here. If nothing fits better, this
        // one keeps playing: a wrong track beats a different wrong track
        // every few seconds.
        pickAndPlay(targetBpm, genres, excludeId = current.track.id)
    }

    /**
     * Send the session back to the wrist, so the watch can show tempo, effort
     * and what is playing instead of just a pulse.
     *
     * Throttled hard. The control loop runs five times a second and this is a
     * Bluetooth round trip; at that rate it would cost more battery than the
     * heart rate stream it accompanies.
     */
    private suspend fun mirrorToWatch() {
        val wear = source as? WearHeartRateSource ?: return
        val now = System.currentTimeMillis()
        if (now - lastPushMillis < WATCH_PUSH_MS) return
        lastPushMillis = now

        val snapshot = _state.value
        runCatching {
            wear.pushState(
                musicBpm = snapshot.musicBpm,
                safety = snapshot.safety.name,
                mode = snapshot.mode.label,
                intensity = snapshot.intensity,
                title = snapshot.nowPlaying?.track?.title.orEmpty(),
            )
        }
    }

    private fun pickAndPlay(
        targetBpm: Double,
        genres: List<String>,
        excludeId: String? = null,
        crossfadeMs: Long = PlaybackEngine.DEFAULT_CROSSFADE_MS,
        queue: Boolean = false,
        allowNearest: Boolean = false,
    ) {
        // A Spotify session cannot play a local file and the local engine
        // cannot play a Spotify uri, so the pool is split by source. Tracks
        // the backend already tried and could not start are left out.
        val rejected = playback.rejected
        // Banned tracks are gone for good, in every mode.
        val pool = library.tracks.value.filter {
            it.uri.startsWith("spotify:") == spotifyMode && it.id !in rejected &&
                taste?.taste?.isBanned(it.id) != true
        }
        val avoid = excludeId ?: lastPlayedId
        var close = true
        val choice: TrackChoice?
        if (playback.stretches) {
            choice = selector.select(pool, targetBpm, genres, avoid)
        } else {
            // A stream cannot be stretched into place, so the search widens
            // in steps, and at every step a track not heard recently beats a
            // repeat. Without that order, a library with one perfect match
            // plays that one song for the whole session. Each step is only
            // tried when the one before found nothing, because asking the
            // selector is not free of side effects: it remembers its answer.
            var found = selector.select(pool, targetBpm, genres, avoid, allowRepeats = false)
            if (found == null && !allowNearest) {
                // Replacing a playing track: only a proper match is worth it.
                found = selector.select(pool, targetBpm, genres, avoid)
            }
            if (found == null && allowNearest) {
                close = false
                found = selector.select(pool, targetBpm, genres, avoid, allowRepeats = false, speedRange = NEAR_RANGE)
            }
            if (found == null && allowNearest) {
                found = selector.select(pool, targetBpm, genres, avoid)
                if (found != null) close = true
            }
            if (found == null && allowNearest) {
                found = selector.select(pool, targetBpm, genres, avoid, allowRepeats = false, speedRange = ANY_RANGE)
                    ?: selector.select(pool, targetBpm, genres, avoid, speedRange = ANY_RANGE)
                    // One track in the whole library: better it again than silence.
                    ?: selector.select(pool, targetBpm, genres, null, speedRange = ANY_RANGE)
            }
            choice = found
        }

        if (choice == null || !close) {
            // Nothing fits well. Ask for more rather than just complaining:
            // the gap usually closes within a minute.
            if (spotifyMode) onNeedMoreMusic?.invoke(targetBpm, genres)
            notice = when {
                choice != null -> "Playing the closest match while finding more music near ${targetBpm.toInt()} BPM."
                spotifyMode && pool.none { it.bpm != null } ->
                    "No Spotify music with a known tempo yet. Build your playlists from the menu."
                spotifyMode -> "Finding Spotify tracks near ${targetBpm.toInt()} BPM."
                else -> "No analysed track near ${targetBpm.toInt()} BPM. Add more music or let the analyser finish."
            }
            _state.value = _state.value.copy(
                message = messageFor(_state.value.safety) ?: playback.problem ?: notice,
            )
            if (choice == null) {
                nextPickAtNanos = System.nanoTime() + RETRY_PICK_NANOS
                return
            }
        } else {
            notice = null
        }

        // Queueing lets the backend transition on its own terms. If it cannot,
        // fall back to cutting, and do not touch nowPlaying yet: the queued
        // track is not playing until the backend says so.
        if (queue) {
            if (playback.queueNext(choice)) {
                lastPlayedId = choice.track.id
                lastCommitBpm = targetBpm
                return
            }
            // A stream that cannot be queued is left to finish. The next
            // track is started the moment this one is reported as over,
            // rather than cutting its last twelve seconds off.
            if (!playback.stretches) {
                nextPickAtNanos = System.nanoTime() + RETRY_PICK_NANOS
                return
            }
        }

        // Replacing a track that was still playing: whatever comes next, the
        // old one did not end on its own, so it was not heard to the end.
        if (excludeId != null && !queue) cutByApp = true
        playback.play(choice, crossfadeMs)
        lastPlayedId = choice.track.id
        lastCommitBpm = targetBpm
        // The backend knows what is really playing. For Spotify that is the
        // track at its own tempo, not stretched to the target.
        _state.value = _state.value.copy(nowPlaying = playback.nowPlaying.value ?: choice)
    }

    private fun messageFor(safety: SafetyState): String? = when (safety) {
        SafetyState.OK -> null
        SafetyState.ABOVE_CEILING -> "Heart rate above your target ceiling."
        SafetyState.COOLING_DOWN -> "Easing the tempo down. Back off for a bit."
        SafetyState.HARD_STOP -> "Stop and recover. Your heart rate is very high."
    }

    /** The user asked to carry on after pausing from the Spotify app. */
    fun resume() = playback.resume()

    fun stop() {
        // Anything shorter than half a minute was a false start, not a session.
        val summary = recorder?.finish(System.currentTimeMillis())?.takeIf { it.durationSec >= 30 }
        recorder = null
        summary?.let { onSessionFinished?.invoke(it) }
        hrJob?.cancel(); controlJob?.cancel(); statusJob?.cancel()
        hrJob = null; controlJob = null; statusJob = null
        controller = null
        source = null
        playback.stop()
        _state.value = _state.value.copy(running = false, starting = false, nowPlaying = null, hold = null, sleepEndsAtMillis = null, summary = summary ?: _state.value.summary)
    }

    companion object {
        const val TICK_MS = 200L
        const val WATCH_PUSH_MS = 3000L
        const val MIN_AUDIBLE_BPM_DELTA = 0.5

        /** A heart rate reading older than this is not used to start on. */
        const val STALE_SAMPLE_MS = 20_000L

        /** No reading for this long and the pulse counts as lost. The watch sends at least every 4 s. */
        const val PULSE_TIMEOUT_MS = 12_000L

        /** A skip sooner than this is about the song. Later, more likely the moment. */
        const val EARLY_SKIP_SEC = 30.0

        /** No pulse for this long while music plays, and it pauses until the watch is back. */
        const val AUTO_PAUSE_AFTER_MS = 30_000L

        /** The longest a sleep fade-out lasts, however long the timer. */
        const val MAX_SLEEP_FADE_MS = 10 * 60_000L
        const val WATCH_OFF = "Watch is off your wrist"

        /** Close enough to be worth playing when nothing fits properly. */
        val NEAR_RANGE = 0.85..1.18

        /** Anything with a known tempo at all. */
        val ANY_RANGE = 0.5..2.0

        /** How long to wait before looking for a track again after a miss. */
        const val RETRY_PICK_NANOS = 3_000_000_000L
    }
}
