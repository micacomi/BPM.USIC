package com.bpmusic.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.bpmusic.core.SessionMode
import com.bpmusic.core.Track
import com.bpmusic.mobile.App

/**
 * The launcher. Answers "what am I about to do" and nothing else: four modes
 * as tiles, where the music comes from, and one Start button that never
 * scrolls away.
 *
 * Each tile carries its tempo band on a shared 40 to 190 BPM axis, so Sleep
 * sits at the left and Workout at the right and the difference between modes
 * is something you see rather than read. The session screen, by contrast, is
 * one big dial, so the two can never be mistaken for each other.
 */
@Composable
fun HomeScreen(
    onStart: (SessionMode, Boolean) -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenSpotify: () -> Unit,
    onOpenDiscover: () -> Unit,
    onCalibrate: () -> Unit,
    onRedoSetup: () -> Unit,
) {
    val components = App.components
    val profile by components.profileStore.profile.collectAsStateCompat()
    val tracks by components.library.tracks.collectAsStateCompat()
    val spotifyConnected by components.spotifyAuth.connected.collectAsStateCompat()
    val session by components.sessionEngine.state.collectAsStateCompat()
    val liveHr = rememberLiveHr()

    var modeName by rememberSaveable { mutableStateOf(SessionMode.WORKOUT.name) }
    var useSpotify by rememberSaveable { mutableStateOf(spotifyConnected) }
    val mode = SessionMode.valueOf(modeName)

    // Counted once per library change, not per recomposition: the library can
    // run to thousands of tracks and these feed four tiles.
    val counts = remember(tracks, useSpotify) {
        val pool = tracks.filter { it.uri.startsWith("spotify:") == useSpotify && it.bpm != null }
        SessionMode.entries.associateWith { m -> pool.count { it.fits(m) } }
    }
    val localReady = remember(tracks) { tracks.count { !it.uri.startsWith("spotify:") && it.bpm != null } }
    val spotifyReady = remember(tracks) { tracks.count { it.uri.startsWith("spotify:") && it.bpm != null } }
    val ready = counts[mode] ?: 0

    Page(
        dock = {
            if (session.running || session.starting) {
                PlayButton("Back to session", onClick = { onStart(session.mode, useSpotify) })
                return@Page
            }
            // Start never leaves its place. When the chosen source has
            // nothing to play, it greys out and the way to fix that appears as
            // a link above it. Swapping Start itself for "Scan music" read as
            // the Start button having vanished.
            val fix: Pair<String, () -> Unit>? = when {
                ready > 0 -> null
                useSpotify && !spotifyConnected -> "Spotify isn't connected. Connect it" to onOpenSpotify
                useSpotify -> "No Spotify songs in this range yet. Build playlists" to onOpenDiscover
                else -> "No local songs in this range yet. Scan your music" to onOpenLibrary
            }
            if (fix != null) {
                Text(
                    fix.first,
                    Modifier
                        .fillMaxWidth()
                        .clickable(onClick = fix.second)
                        .padding(bottom = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = Bpm.Caution,
                    textAlign = TextAlign.Center,
                    textDecoration = TextDecoration.Underline,
                )
            }
            StartRow(
                useSpotify = useSpotify,
                onSource = { useSpotify = it },
                phoneCaption = "$localReady tracks",
                spotifyCaption = if (spotifyConnected) "$spotifyReady tracks" else "Not connected",
            ) {
                PlayButton(
                    "Start ${mode.label.lowercase()}",
                    enabled = ready > 0,
                    onClick = { onStart(mode, useSpotify) },
                )
            }
        },
    ) {
        // The hero: the heart as it is right now, from the watch. Before
        // anything is chosen, the app shows it is already listening.
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Gap(6)
            OneLine(
                if (liveHr != null) "YOUR HEART NOW" else "NO PULSE YET",
                MaterialTheme.typography.labelMedium.copy(letterSpacing = 2.sp),
                color = Bpm.Pulse,
            )
            OneLine(
                liveHr?.toInt()?.toString() ?: "--",
                MaterialTheme.typography.displayLarge.copy(fontSize = 92.sp, lineHeight = 92.sp),
                color = Bpm.Text,
            )
            if (liveHr == null) {
                OneLine(
                    "Press Start on the watch to send it",
                    MaterialTheme.typography.bodySmall,
                    color = Bpm.Muted,
                )
            }
        }
        HeartbeatLine(liveHr)

        Gap(16)
        ModeChips(mode, onPick = { modeName = it.name })
        Gap(10)
        Text(
            describe(mode),
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodySmall,
            color = Bpm.Muted,
            textAlign = TextAlign.Center,
        )
        if (mode == SessionMode.SLEEP) {
            Gap(12)
            SleepTimerPicker()
        }

        Gap(16)
        // What will play: where the music comes from and the tempo it will
        // open at, which is the bottom of the mode's range.
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(42.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(Bpm.Tempo.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.MusicNote, contentDescription = null, tint = Bpm.Tempo)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    OneLine(
                        "Music starts at ${mode.minMusicBpm.toInt()} bpm",
                        MaterialTheme.typography.titleSmall,
                        color = Bpm.Text,
                    )
                    OneLine(
                        "${if (useSpotify) "Spotify" else "Local music"} · ${counts[mode] ?: 0} tracks fit",
                        MaterialTheme.typography.labelMedium,
                        color = if ((counts[mode] ?: 0) > 0) Bpm.Muted else Bpm.Caution,
                    )
                }
            }
        }

        Gap(12)
        FactStrip(
            listOf(
                "${profile.restingHrBpm.toInt()}" to "Resting",
                "${ceilingHr(profile).toInt()}" to "Ceiling",
                "${profile.estimatedMaxHrBpm.toInt()}" to "Max",
            )
        )
        Gap(12)
    }
}

/**
 * How long a Sleep session runs before the music has faded out and it stops
 * by itself. The fade takes the last third, at most ten minutes, so it is
 * heard as drifting off rather than as the music being switched off.
 */
@Composable
private fun SleepTimerPicker() {
    val engine = App.components.sessionEngine
    var minutes by remember { mutableStateOf(engine.sleepTimerMinutes) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        OneLine("Fade out and stop after", MaterialTheme.typography.labelLarge, color = Bpm.Muted)
        Gap(8)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0, 15, 30, 45, 60).forEach { option ->
                Pill(
                    if (option == 0) "Off" else "$option",
                    active = minutes == option,
                    onClick = {
                        minutes = option
                        engine.sleepTimerMinutes = option
                    },
                    modifier = Modifier.weight(1f),
                    colour = modeColour(SessionMode.SLEEP),
                )
            }
        }
        if (minutes > 0) {
            Gap(4)
            OneLine("minutes", MaterialTheme.typography.labelSmall, color = Bpm.Faint)
        }
    }
}

/** Counting half and double time, the same way the selector does. */
private fun Track.fits(mode: SessionMode): Boolean {
    val b = bpm ?: return false
    return listOf(b, b / 2, b * 2).any { it >= mode.minMusicBpm - 6 && it <= mode.maxMusicBpm + 6 }
}

/**
 * Modes are told apart by temperature along the tempo axis: cool and slow to
 * warm and fast. All four are Wada colours that sit on his Black, and none of
 * them borrows the heart's Peach Red or the music's Sea Green, which stay
 * reserved for live readings.
 */
fun modeColour(mode: SessionMode): Color = when (mode) {
    SessionMode.SLEEP -> Color(0xFFA36AA5)    // Aconite Violet
    SessionMode.RECOVERY -> Color(0xFF97ACC8) // Salvia Blue
    SessionMode.FOCUS -> Color(0xFFAFD472)    // Yellow Green
    SessionMode.WORKOUT -> Color(0xFFF99D1B)  // Yellow Orange
    SessionMode.INTERVAL -> Color(0xFFF37F94) // Eosine Pink
    SessionMode.RUN -> Color(0xFFF8ED43)      // Lemon Yellow
}

private fun describe(mode: SessionMode): String = when (mode) {
    SessionMode.WORKOUT -> "Workout follows you up as you push, and eases off at your ceiling."
    SessionMode.FOCUS -> "Focus stays steady and never distracts."
    SessionMode.RECOVERY -> "Recovery brings you back down."
    SessionMode.SLEEP -> "Sleep leads your pulse towards rest."
    SessionMode.INTERVAL -> "Intervals set the pace: a minute fast, a minute slow, on repeat."
    SessionMode.RUN -> "Run matches the beat to your stride, counted by the watch."
}
