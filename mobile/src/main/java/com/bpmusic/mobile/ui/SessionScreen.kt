package com.bpmusic.mobile.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bpmusic.core.SafetyState
import com.bpmusic.core.SessionMode
import com.bpmusic.core.streaming.PlayerStatus
import com.bpmusic.mobile.App
import com.bpmusic.mobile.hr.HeartRateSource
import com.bpmusic.mobile.hr.SourceStatus
import com.bpmusic.mobile.session.SessionEngine
import com.bpmusic.mobile.session.SessionService
import com.bpmusic.mobile.session.SessionUiState
import com.bpmusic.mobile.spotify.isSpotify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The live readout. Where Home is a menu, this is an instrument: the heart as
 * one big dial with the ceiling marked on it, the music as a card under it,
 * and the chart that shows one chasing the other. Start and Stop sit in the
 * dock, where they never scroll away.
 */
@Composable
fun SessionScreen(
    initialMode: SessionMode = SessionMode.WORKOUT,
    useSpotify: Boolean = false,
    startOnArrival: Boolean = false,
    onArrived: () -> Unit = {},
    onBack: () -> Unit,
) {
    val components = App.components
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val state by components.sessionEngine.state.collectAsStateCompat()
    val taste by components.tasteStore.data.collectAsStateCompat()
    val profile by components.profileStore.profile.collectAsStateCompat()
    val spotify by components.spotifyBackend.status.collectAsStateCompat()
    val trace = rememberSessionTrace()
    val liveHr = rememberLiveHr()

    val mode = if (state.running) state.mode else initialMode
    val spotifyChosen = useSpotify
    var startError by remember { mutableStateOf<String?>(null) }

    // Arriving from Home's Start button: begin straight away. The flag is
    // handed back at once so coming here again later does not restart.
    LaunchedEffect(Unit) {
        if (startOnArrival) {
            onArrived()
            if (!state.running && !state.starting) {
                trace.clear()
                startSession(scope, context, initialMode, components.wearSource, useSpotify) { startError = it }
            }
        }
    }

    val live = state.running || state.starting

    // This screen only watches a session; Home is where one is set up. It
    // used to repeat Home's mode chips and source picker, which made the two
    // screens near twins and gave the app two different ways to start.
    Page(
        dock = {
            when {
                state.running -> StopButton("Stop", onClick = { stopSession(context) })
                state.starting -> PlayButton("Getting ready", enabled = false, onClick = {})
                // Starting failed, for example Spotify was not found: retry
                // with the same choices rather than send the user back.
                startError != null -> PlayButton(
                    "Try again",
                    onClick = {
                        startError = null
                        trace.clear()
                        startSession(scope, context, mode, components.wearSource, spotifyChosen) { startError = it }
                    },
                )
                else -> PlayButton("Back to Home", onClick = onBack, icon = Icons.Filled.Home)
            }
        },
    ) {
        // Stopped, with a session behind it: show what it amounted to.
        val summary = state.summary
        if (!live && startError == null && summary != null) {
            SessionSummaryView(summary, trace)
            return@Page
        }

        SessionHeader(if (state.running) state.mode else mode, state.sourceStatus)
        state.sleepEndsAtMillis?.let { end -> SleepCountdown(end) }
        state.interval?.takeIf { state.running }?.let { IntervalBanner(it) }
        if (state.running && state.mode == SessionMode.RUN) {
            Gap(6)
            OneLine(
                state.cadence?.let { spm ->
                    if (spm >= com.bpmusic.core.TempoController.MIN_RUNNING_CADENCE) {
                        "Stride ${spm.toInt()} steps/min, the music matches it"
                    } else {
                        "Walking (${spm.toInt()} steps/min), following your heart until you run"
                    }
                } ?: "No stride from the watch yet, following your heart",
                MaterialTheme.typography.labelMedium,
                Modifier.fillMaxWidth(),
                color = modeColour(SessionMode.RUN),
            )
        }

        Gap(6)
        HeartGauge(
            // Before a session the dial still shows the watch, so it is clear
            // the pulse is arriving before Start is pressed.
            hr = if (live) state.filteredHr else liveHr,
            effort = if (live) state.intensity else 0.0,
            ceiling = ceilingFraction(profile),
            safety = state.safety,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )

        SessionNotices(state, spotify, startError)

        Gap(10)
        MusicCard(
            musicBpm = state.musicBpm.takeIf { state.running },
            choice = state.nowPlaying,
            waiting = if (state.running) "Choosing a track" else "Nothing playing yet",
            starting = state.nowPlaying?.track?.isSpotify == true && !spotify.confirmed,
            liked = state.nowPlaying?.track?.id?.let { it in taste.liked } == true,
            onLike = { components.sessionEngine.toggleLike(); Unit }.takeIf { state.running },
            onSkip = { components.sessionEngine.skip() }.takeIf { state.running },
            onBan = { components.sessionEngine.ban() }.takeIf { state.running },
        )

        Gap(10)
        Panel { TraceChart(trace, ceiling = ceilingHr(profile)) }
        Gap(8)
    }
}

/**
 * WORK 0:42 or REST 0:18, big enough to read mid-sprint, with the round.
 * Work in the mode's colour, rest in a calm grey, so the phase reads from
 * across a room before the words do.
 */
@Composable
private fun IntervalBanner(phase: com.bpmusic.core.IntervalPhase) {
    val colour = if (phase.working) modeColour(SessionMode.INTERVAL) else Bpm.Muted
    val left = phase.secondsLeft.toInt()
    Gap(8)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OneLine(
            if (phase.working) "WORK" else "REST",
            MaterialTheme.typography.headlineMedium,
            color = colour,
        )
        Spacer(Modifier.width(12.dp))
        OneLine(
            "%d:%02d".format(left / 60, left % 60),
            MaterialTheme.typography.headlineMedium,
            Modifier.weight(1f),
            color = Bpm.Text,
        )
        OneLine("round ${phase.round}", MaterialTheme.typography.labelLarge, color = Bpm.Muted)
    }
}

/** "Fades out in 23 min", updating once a minute, and "Fading out" at the end. */
@Composable
private fun SleepCountdown(endsAt: Long) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(endsAt) {
        while (true) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(15_000)
        }
    }
    val minutesLeft = ((endsAt - now) / 60_000L).coerceAtLeast(0)
    val fading = endsAt - now <= SessionEngine.MAX_SLEEP_FADE_MS
    Gap(6)
    OneLine(
        if (fading) "Fading out, stops in $minutesLeft min" else "Music stops in $minutesLeft min",
        MaterialTheme.typography.labelMedium,
        Modifier.fillMaxWidth(),
        color = modeColour(SessionMode.SLEEP),
    )
}

/** Which mode is running and whether the watch is still talking, on one line. */
@Composable
private fun SessionHeader(mode: SessionMode, status: SourceStatus) {
    val colour = modeColour(mode)
    val ok = status == SourceStatus.STREAMING
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .clip(CircleShape)
                .background(colour.copy(alpha = 0.14f))
                .border(1.dp, colour.copy(alpha = 0.6f), CircleShape)
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            OneLine(mode.label, MaterialTheme.typography.labelLarge, color = colour)
        }
        Spacer(Modifier.width(10.dp))
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) Color(0xFF4FC9C0) else Bpm.Caution))
        Spacer(Modifier.width(6.dp))
        OneLine(
            sourceLine(status),
            MaterialTheme.typography.labelMedium,
            Modifier.weight(1f),
            color = if (ok) Bpm.Muted else Bpm.Caution,
        )
    }
}

/**
 * Everything the session has to say, in one place and in order of urgency:
 * a failed start, then what Spotify is being asked to do, then a deliberate
 * hold, then safety and music messages. Shared by the live and demo screens.
 */
@Composable
fun SessionNotices(state: SessionUiState, spotify: PlayerStatus, startError: String?) {
    val context = LocalContext.current
    val engine = App.components.sessionEngine

    when {
        startError != null -> {
            Gap(10)
            Notice(startError, Tone.STOP)
            if (startError.contains("Spotify")) {
                Gap(8)
                SecondaryAction("Open Spotify", onClick = { openSpotify(context) })
            }
        }
        state.starting -> {
            Gap(10)
            Notice("${spotify.activity ?: "Getting ready"}...")
        }
        state.hold != null -> {
            Gap(10)
            Notice("${state.hold}. The session carries on when the music does.", Tone.CAUTION)
            Gap(8)
            SecondaryAction("Resume", onClick = { engine.resume() })
        }
        state.message != null -> {
            Gap(10)
            Notice(
                state.message,
                when {
                    state.safety == SafetyState.HARD_STOP -> Tone.STOP
                    state.safety != SafetyState.OK -> Tone.CAUTION
                    spotify.problem != null -> Tone.CAUTION
                    else -> Tone.INFO
                },
            )
            if (state.safety == SafetyState.OK && spotify.problem != null) {
                Gap(8)
                SecondaryAction("Open Spotify", onClick = { openSpotify(context) })
            }
        }
    }
}

fun openSpotify(context: Context) {
    runCatching {
        context.packageManager.getLaunchIntentForPackage("com.spotify.music")
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?.let(context::startActivity)
    }
}

private fun sourceLine(status: SourceStatus): String = when (status) {
    SourceStatus.STREAMING -> "Watch connected"
    SourceStatus.CONNECTING -> "Connecting to the watch"
    SourceStatus.UNAVAILABLE -> "No watch found, open the watch app"
    SourceStatus.DISCONNECTED -> "Watch stopped, press Start on it"
}

/**
 * Starting is the same from the session and demo screens apart from where the
 * heart rate comes from, so it lives in one place. It can fail in ways worth
 * showing, which is why this reports an error instead of starting anyway.
 */
fun startSession(
    scope: CoroutineScope,
    context: Context,
    mode: SessionMode,
    source: HeartRateSource,
    useSpotify: Boolean,
    onError: (String) -> Unit,
) {
    val components = App.components
    // On the app's scope, not the screen's. Waking Spotify can take a quarter
    // of a minute, and leaving the screen meanwhile must not cancel it half
    // way through.
    if (useSpotify && !components.spotifyAuth.connected.value) {
        onError("Spotify is not connected. Connect it from the menu first.")
        return
    }
    // Now, while the app is certainly on screen. Android will not let a
    // foreground service be started later, when Spotify may be in front.
    SessionService.start(context, mode)
    components.appScope.launch {
        if (source === components.wearSource) components.wearSource.start()
        // The engine stops whatever ran before and then prepares the backend,
        // which for Spotify means finding this phone and waking the app.
        val failure = components.sessionEngine.start(
            mode,
            source,
            if (useSpotify) components.spotifyBackend else components.playback,
        )
        if (failure != null) {
            onError(failure)
            SessionService.stop(context)
        }
    }
}

fun stopSession(context: Context) {
    App.components.sessionEngine.stop()
    App.components.demoSource.stopSweep()
    SessionService.stop(context)
}
