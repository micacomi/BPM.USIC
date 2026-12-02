package com.bpmusic.mobile.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bpmusic.mobile.App
import com.bpmusic.mobile.spotify.SpotifyLog
import com.bpmusic.mobile.spotify.SpotifyPlaylist
import com.bpmusic.mobile.spotify.TempoLookup
import kotlinx.coroutines.launch

/**
 * Choose which Spotify playlists feed the app.
 *
 * Importing is slow and multi-step (tracks, then each artist's genres, then
 * each track's tempo from a separate database), so most of this screen is
 * about showing what is selected, what is happening and what came of it.
 * Tempo lookup now starts on its own after an import, since an imported
 * track without a tempo is of no use to anything.
 */
@Composable
fun SpotifyScreen(onBack: () -> Unit) {
    val components = App.components
    val scope = rememberCoroutineScope()
    val connected by components.spotifyAuth.connected.collectAsStateCompat()
    val lookup by components.tempoLookup.progress.collectAsStateCompat()
    val tracks by components.library.tracks.collectAsStateCompat()

    var playlists by remember { mutableStateOf<List<SpotifyPlaylist>>(emptyList()) }
    val selected = remember { mutableStateListOf<String>() }
    var loading by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    val session by components.sessionEngine.state.collectAsStateCompat()

    LaunchedEffect(connected) {
        if (!connected) {
            playlists = emptyList()
            return@LaunchedEffect
        }
        loading = true
        val result = runCatching { components.spotifyApi.playlists() }
        playlists = result.getOrDefault(emptyList())
        loadFailed = result.isFailure
        loading = false
    }

    val ready = remember(tracks) { tracks.count { it.uri.startsWith("spotify:") && it.bpm != null } }
    val pending = remember(tracks) { tracks.count { it.uri.startsWith("spotify:") && it.bpm == null } }

    if (confirmDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            containerColor = Bpm.PanelRaised,
            title = { Text("Disconnect Spotify?", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    "You will need to sign in again to import or play anything. " +
                        "Tracks already imported stay in your library.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Bpm.Muted,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDisconnect = false
                    components.spotifyAuth.logout()
                    selected.clear()
                }) { Text("Disconnect", color = Bpm.Stop) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisconnect = false }) { Text("Cancel", color = Bpm.Text) }
            },
        )
    }

    Page {
        if (!connected) {
            Lead(
                "Spotify does not let any app change playback speed, so with Spotify " +
                    "the app picks tracks whose own tempo already fits, instead of " +
                    "stretching them. You need Premium, and the Spotify app on this phone."
            )
            Gap(20)
            PrimaryAction("Connect Spotify", onClick = { components.spotifyAuth.beginLogin() })
            return@Page
        }

        FactStrip(listOf("$ready" to "Ready to play", "$pending" to "Waiting for tempo"))

        Gap(16)

        when {
            importing != null -> JobProgress("Importing $importing", null)
            lookup.running -> {
                JobProgress(
                    "Finding tempos, ${lookup.done} of ${lookup.total}, ${lookup.found} found",
                    if (lookup.total == 0) null else lookup.done.toFloat() / lookup.total,
                )
                Gap(10)
                SecondaryAction("Pause lookup", onClick = { components.tempoLookup.cancel() })
            }
            else -> {
                PrimaryAction(
                    when (selected.size) {
                        0 -> "Pick playlists below"
                        1 -> "Import 1 playlist"
                        else -> "Import ${selected.size} playlists"
                    },
                    enabled = selected.isNotEmpty(),
                    colour = Bpm.Tempo,
                    onColour = Bpm.OnTempo,
                    onClick = {
                        scope.launch {
                            var total = 0
                            for (id in selected.toList()) {
                                val playlist = playlists.firstOrNull { it.id == id }
                                importing = playlist?.name ?: "Liked Songs"
                                val found = runCatching {
                                    if (id == LIKED_ID) components.spotifyApi.savedTracks()
                                    else components.spotifyApi.playlistTracks(id)
                                }.getOrDefault(emptyList())
                                components.library.mergeDiscovered(found)
                                total += found.size
                            }
                            importing = null
                            selected.clear()
                            message = if (total == 0) {
                                "Nothing came back. Spotify only shares the tracks of playlists you " +
                                    "made yourself. The log at the bottom of this screen says what it answered."
                            } else {
                                "Imported $total tracks. Looking up their tempos now."
                            }
                            if (total > 0) components.tempoLookup.start()
                        }
                    },
                )
                if (pending > 0) {
                    Gap(8)
                    SecondaryAction(
                        "Find $pending tempos",
                        onClick = { components.tempoLookup.start() },
                    )
                }
            }
        }

        message?.let {
            Gap(12)
            Notice(it)
        }
        if (TempoLookup.API_KEY.isBlank()) {
            Gap(12)
            Notice(
                "No tempo database key is set, so imported tracks cannot get a tempo. " +
                    "Add GETSONGBPM_API_KEY to local.properties and rebuild.",
                Tone.STOP,
            )
        }

        Gap(22)
        SectionLabel("Your playlists")

        when {
            loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = Bpm.Tempo, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text("Loading playlists", style = MaterialTheme.typography.bodySmall, color = Bpm.Muted)
            }
            loadFailed -> Notice("Could not load playlists. Check the connection and open this screen again.", Tone.CAUTION)
            else -> {
                PlaylistRow(
                    name = "Liked Songs",
                    detail = "Everything you have saved",
                    checked = LIKED_ID in selected,
                    available = true,
                    onToggle = { toggle(selected, LIKED_ID) },
                )
                val (mine, spotifyMade) = playlists.partition { !it.ownedBySpotify }
                mine.forEach { playlist ->
                    Gap(6)
                    PlaylistRow(
                        name = playlist.name,
                        detail = if (playlist.mine) {
                            "${playlist.trackCount} tracks"
                        } else {
                            "${playlist.trackCount} tracks, not yours, may not import"
                        },
                        checked = playlist.id in selected,
                        available = true,
                        onToggle = { toggle(selected, playlist.id) },
                    )
                }
                if (spotifyMade.isNotEmpty()) {
                    Gap(18)
                    SectionLabel("Made by Spotify")
                    Text(
                        "Mixes and editorial playlists are closed to apps since late 2024, so they " +
                            "cannot be imported. Save tracks from them to Liked Songs instead.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Bpm.Muted,
                    )
                    spotifyMade.forEach { playlist ->
                        Gap(6)
                        PlaylistRow(
                            name = playlist.name,
                            detail = "Not available to apps",
                            checked = false,
                            available = false,
                            onToggle = {},
                        )
                    }
                }
            }
        }

        Gap(26)
        SpotifyDiagnostics(sessionRunning = session.running || session.starting)

        Gap(24)
        // Required by the tempo database's terms of use.
        Text(
            "Tempo data by GetSongBPM, getsongbpm.com",
            style = MaterialTheme.typography.labelSmall,
            color = Bpm.Muted,
        )
        Gap(10)
        SecondaryAction("Disconnect Spotify", onClick = { confirmDisconnect = true })
        Gap(16)
    }
}

private const val LIKED_ID = "__liked__"

private fun toggle(selected: MutableList<String>, id: String) {
    if (id in selected) selected.remove(id) else selected.add(id)
}

@Composable
private fun PlaylistRow(
    name: String,
    detail: String,
    checked: Boolean,
    available: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(if (checked) Bpm.PanelRaised else Bpm.Panel)
            .clickable(enabled = available, onClick = onToggle)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(22.dp)
                .clip(MaterialTheme.shapes.extraSmall)
                .background(if (checked) Bpm.Tempo else Bpm.Line),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = Bpm.OnTempo, modifier = Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name,
                style = MaterialTheme.typography.titleSmall,
                color = if (available) Bpm.Text else Bpm.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            OneLine(detail, MaterialTheme.typography.labelMedium, color = Bpm.Muted)
        }
    }
}

/**
 * A playback test and the conversation with Spotify, on the phone.
 *
 * When Spotify takes a command and nothing plays, the reason is in what it
 * answered. Getting at that used to need a cable and adb. Here it is one
 * button, and the log can be shared as text.
 */
@Composable
private fun SpotifyDiagnostics(sessionRunning: Boolean) {
    val components = App.components
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lines by SpotifyLog.lines.collectAsStateCompat()
    val tracks by components.library.tracks.collectAsStateCompat()
    var testing by remember { mutableStateOf(false) }
    var verdict by remember { mutableStateOf<String?>(null) }

    SectionLabel("If the music does not start")
    Text(
        if (sessionRunning) {
            "Stop the session first, then the test can run."
        } else {
            "Plays one of your tracks on this phone for a few seconds and says what happened. Takes about half a minute."
        },
        style = MaterialTheme.typography.bodySmall,
        color = Bpm.Muted,
    )
    Gap(10)
    SecondaryAction(
        if (testing) "Testing" else "Test playback",
        enabled = !testing && !sessionRunning,
        onClick = {
            testing = true
            verdict = null
            scope.launch {
                val sample = tracks.firstOrNull { it.uri.startsWith("spotify:") && it.bpm != null }
                    ?: tracks.firstOrNull { it.uri.startsWith("spotify:") }
                verdict = runCatching { components.spotifyBackend.selfTest(sample) }
                    .getOrElse { "The test itself failed: ${it.message}" }
                testing = false
            }
        },
    )
    verdict?.let {
        Gap(10)
        Notice(it, if (it.startsWith("Working")) Tone.INFO else Tone.CAUTION)
    }

    if (lines.isNotEmpty()) {
        Gap(14)
        Panel {
            Text("What Spotify said", style = MaterialTheme.typography.labelLarge, color = Bpm.Muted)
            Gap(8)
            lines.takeLast(LOG_LINES_SHOWN).forEach { line ->
                Text(line, style = MaterialTheme.typography.labelSmall, color = Bpm.Text)
            }
        }
        Gap(8)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryAction(
                "Share log",
                modifier = Modifier.weight(1f),
                onClick = {
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "BPM:USIC Spotify log")
                        .putExtra(Intent.EXTRA_TEXT, SpotifyLog.text())
                    runCatching { context.startActivity(Intent.createChooser(send, "Share the log")) }
                },
            )
            SecondaryAction("Clear", modifier = Modifier.weight(1f), onClick = { SpotifyLog.clear() })
        }
    }
}

private const val LOG_LINES_SHOWN = 40
