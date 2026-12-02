package com.bpmusic.mobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.LaunchedEffect
import com.bpmusic.mobile.hr.WearHeartRateSource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bpmusic.core.SessionMode
import com.bpmusic.mobile.App
import com.bpmusic.mobile.spotify.isSpotify

/**
 * What a demo slider stands for, and a tag when it is the one setting the
 * music right now. In Run mode both sliders are live and one takes over from
 * the other at a running stride; the tag makes that hand-over visible.
 */
@Composable
private fun SliderCaption(text: String, steering: Boolean, colour: androidx.compose.ui.graphics.Color) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium,
            color = Bpm.Muted,
        )
        if (steering) {
            androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(colour.copy(alpha = 0.18f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                OneLine("Steering the music", MaterialTheme.typography.labelSmall, color = colour)
            }
        }
    }
}

/**
 * A simulated stride for Run mode: a slider and four presets, from standing
 * still to a running pace. While a session runs it is sent once a second into
 * the same bus the watch's real step count arrives on, so everything after it,
 * the walking fallback and the beat matching, is the real app.
 */
@Composable
private fun StridePanel(running: Boolean, stride: Float, onStride: (Float) -> Unit) {
    LaunchedEffect(running) {
        while (running) {
            WearHeartRateSource.Cadence.latest.value = stride.toDouble() to System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }
    val colour = modeColour(SessionMode.RUN)
    Panel(accent = colour.copy(alpha = 0.6f)) {
        Reading(stride.toDouble().takeIf { it > 0 }, "Simulated stride, steps/min", colour, big = false)
        SliderCaption(
            "Your steps. Sets the beat while running, 120 a minute and up.",
            steering = stride >= com.bpmusic.core.TempoController.MIN_RUNNING_CADENCE,
            colour = colour,
        )
        Slider(
            value = stride,
            onValueChange = onStride,
            valueRange = 0f..195f,
            colors = SliderDefaults.colors(
                thumbColor = colour,
                activeTrackColor = colour,
                inactiveTrackColor = Bpm.Line,
            ),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Stand" to 0f, "Walk" to 105f, "Jog" to 160f, "Run" to 178f).forEach { (label, value) ->
                Pill(
                    label,
                    active = kotlin.math.abs(stride - value) < 0.5f,
                    onClick = { onStride(value) },
                    modifier = Modifier.weight(1f),
                    colour = colour,
                )
            }
        }
    }
}

/**
 * Demo mode, for showing the app to a room without doing cardio in front of it.
 *
 * The heart rate comes from a slider or an automatic sweep instead of the
 * watch. Everything downstream is untouched: the same filter, controller,
 * selector and backend. That matters for a defence, because the thing being
 * demonstrated is the control loop, and a demo that bypassed it would show
 * nothing.
 */
@Composable
fun DemoScreen(onBack: () -> Unit) {
    val components = App.components
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val demo = components.demoSource

    val state by components.sessionEngine.state.collectAsStateCompat()
    val taste by components.tasteStore.data.collectAsStateCompat()
    val profile by components.profileStore.profile.collectAsStateCompat()
    val bpm by demo.bpm.collectAsStateCompat()
    val sweeping by demo.sweeping.collectAsStateCompat()
    val spotify by components.spotifyBackend.status.collectAsStateCompat()
    val spotifyConnected by components.spotifyAuth.connected.collectAsStateCompat()
    val trace = rememberSessionTrace()

    var mode by remember { mutableStateOf(SessionMode.WORKOUT) }
    var stride by remember { mutableStateOf(0f) }
    var useSpotify by remember { mutableStateOf(spotifyConnected) }
    var error by remember { mutableStateOf<String?>(null) }

    val live = state.running || state.starting

    // After Stop, the demo shows what it amounted to, the same summary as a
    // real session: the moment in a presentation where the whole loop is
    // laid out at once. "New demo" puts the controls back.
    var dismissedSummary by remember { mutableStateOf<Long?>(null) }
    val summary = state.summary?.takeIf { !live && it.startedAtMillis != dismissedSummary }

    Page(
        dock = {
            if (state.running) {
                StopButton("Stop demo", onClick = { stopSession(context) })
            } else if (summary != null) {
                PlayButton("New demo", onClick = { dismissedSummary = summary.startedAtMillis })
            } else {
                StartRow(
                    useSpotify = useSpotify,
                    onSource = { useSpotify = it },
                    phoneCaption = null,
                    spotifyCaption = null,
                    enabled = !state.starting,
                ) {
                    PlayButton(
                        if (state.starting) "Getting ready" else "Start demo",
                        enabled = !state.starting,
                        onClick = {
                            error = null
                            trace.clear()
                            startSession(scope, context, mode, demo, useSpotify) { error = it }
                        },
                    )
                }
            }
        },
    ) {
        if (summary != null) {
            SessionSummaryView(summary, trace)
            return@Page
        }
        if (!live) {
            ModeChips(mode, onPick = { mode = it })
            Gap(10)
        }
        // Intervals: the WORK / REST countdown, as on the live session screen.
        state.interval?.takeIf { state.running }?.let {
            IntervalBanner(it)
            Gap(10)
        }

        // The pulse is set by hand here. Everything after it is the real app.
        Panel(accent = Bpm.Pulse.copy(alpha = 0.6f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Reading(bpm, "Simulated heart", Bpm.Pulse, Modifier.weight(1f), big = false,
                    trailing = { BeatDot(bpm, size = 8) })
                Pill(
                    if (sweeping) "Stop sweep" else "Auto sweep",
                    active = sweeping,
                    onClick = { if (sweeping) demo.stopSweep() else demo.startSweep() },
                    // A floor, not a fixed width: "Stop sweep" needs more
                    // room than 112dp once the system text is enlarged.
                    modifier = Modifier.widthIn(min = 104.dp),
                )
            }
            if ((if (live) state.mode else mode) == SessionMode.RUN) {
                SliderCaption(
                    "Your pulse. Sets the beat while walking, and holds it back when too high.",
                    steering = stride < com.bpmusic.core.TempoController.MIN_RUNNING_CADENCE,
                    colour = Bpm.Pulse,
                )
            }
            HeartbeatLine(bpm)
            Slider(
                value = bpm.toFloat(),
                onValueChange = { demo.set(it.toDouble()) },
                valueRange = 50f..190f,
                colors = SliderDefaults.colors(
                    thumbColor = Bpm.Pulse,
                    activeTrackColor = Bpm.Pulse,
                    inactiveTrackColor = Bpm.Line,
                ),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    "Rest" to 62.0,
                    "Warm" to 95.0,
                    "Work" to 140.0,
                    "Hard" to 172.0,
                ).forEach { (label, value) ->
                    Pill(
                        label,
                        active = !sweeping && kotlin.math.abs(bpm - value) < 0.5,
                        onClick = { demo.set(value) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Run mode steers by stride, which a demo in a lecture hall cannot
        // produce honestly either, so it is simulated the same way as the
        // pulse and fed into the same place the watch's step count arrives.
        val runMode = (if (live) state.mode else mode) == SessionMode.RUN
        if (runMode) {
            Gap(10)
            StridePanel(running = state.running, stride = stride, onStride = { stride = it })
        }

        Gap(14)
        EffortBar(state.intensity, ceilingFraction(profile), state.safety)

        SessionNotices(state, spotify, error)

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
