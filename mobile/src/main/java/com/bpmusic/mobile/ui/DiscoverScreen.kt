package com.bpmusic.mobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bpmusic.core.SessionMode
import com.bpmusic.mobile.App
import kotlinx.coroutines.launch

/**
 * Pick what each mode should sound like, then let the app go and find it.
 *
 * The alternative, which this replaces, was asking the user to assemble a
 * tempo-spread library by hand before the app did anything. Nobody does that.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiscoverScreen(onDone: () -> Unit) {
    val components = App.components
    val scope = rememberCoroutineScope()
    val profile by components.profileStore.profile.collectAsStateCompat()
    val progress by components.poolBuilder.progress.collectAsStateCompat()
    val connected by components.spotifyAuth.connected.collectAsStateCompat()

    // Immutable sets on purpose. A SnapshotStateMap compares old and new value
    // on put, so storing a copy of a set mutated in place looks like no change
    // and nothing recomposes. That is exactly why the chips once looked stuck.
    val picked = remember {
        mutableStateMapOf<SessionMode, Set<String>>().apply {
            SessionMode.entries.forEach { mode -> put(mode, profile.genresFor(mode).toSet()) }
        }
    }

    // One mode or all four. Either way the genre picks are saved first, and
    // each mode's finds go into that mode's own Spotify playlist.
    fun startBuild(modes: List<SessionMode>) {
        scope.launch {
            components.profileStore.update { current ->
                current.copy(
                    genrePreferences = picked.mapKeys { it.key.name }
                        .mapValues { it.value.toList() },
                )
            }
            components.poolBuilder.build(modes) { mode ->
                picked[mode].orEmpty().toList().ifEmpty { mode.defaultGenres }
            }
        }
    }

    Page(
        dock = {
            if (progress.running) {
                JobProgress(
                    "Building ${progress.mode?.label?.lowercase() ?: "playlists"}, " +
                        "${progress.checked} checked, ${progress.kept} kept",
                    null,
                )
                Gap(10)
                SecondaryAction("Stop building", onClick = { components.poolBuilder.cancel() })
            } else {
                PrimaryAction(
                    "Build all four",
                    enabled = connected,
                    icon = Icons.Filled.QueueMusic,
                    onClick = { startBuild(SessionMode.entries.toList()) },
                )
            }
        },
    ) {
        Lead(
            "Pick a sound for each mode. The app searches Spotify for tracks whose tempo fits and saves them " +
                "to a private playlist per mode in your Spotify, like \"BPMusic · Workout\". " +
                "It takes a few minutes and carries on if you leave."
        )
        Gap(14)

        progress.message?.takeIf { !progress.running }?.let {
            Notice(it)
            Gap(14)
        }

        if (!connected) {
            Notice("Connect Spotify from the menu first. Building uses your Spotify account.", Tone.CAUTION)
            Gap(16)
        }

        SessionMode.entries.forEach { mode ->
            val colour = modeColour(mode)
            val chosen = picked[mode].orEmpty()
            Panel {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Text(mode.label, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, color = Bpm.Text)
                    Text(
                        "${mode.minMusicBpm.toInt()} to ${mode.maxMusicBpm.toInt()} bpm",
                        style = MaterialTheme.typography.labelLarge,
                        color = colour,
                    )
                }
                Gap(8)
                TempoBand(mode.minMusicBpm, mode.maxMusicBpm, colour)
                Gap(12)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    (GenreOptions + chosen.filter { it !in GenreOptions }).forEach { genre ->
                        val on = genre in chosen
                        FilterChip(
                            selected = on,
                            onClick = {
                                val current = picked[mode].orEmpty()
                                picked[mode] = if (genre in current) current - genre else current + genre
                            },
                            label = { OneLine(genre, MaterialTheme.typography.labelMedium) },
                            shape = MaterialTheme.shapes.small,
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = Bpm.PanelRaised,
                                labelColor = Bpm.Muted,
                                selectedContainerColor = colour.copy(alpha = 0.18f),
                                selectedLabelColor = colour,
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = on,
                                borderColor = Bpm.Line,
                                selectedBorderColor = colour,
                            ),
                        )
                    }
                }
                if (chosen.isEmpty()) {
                    Text(
                        "Nothing picked, so the defaults for this mode are used.",
                        style = MaterialTheme.typography.labelMedium,
                        color = Bpm.Muted,
                    )
                }
                Gap(12)
                // Building a mode again adds new songs to the same playlist:
                // it searches further each time and skips what is already in.
                SecondaryAction(
                    "Build ${mode.label.lowercase()}",
                    enabled = connected && !progress.running,
                    icon = Icons.Filled.QueueMusic,
                    onClick = { startBuild(listOf(mode)) },
                )
                OneLine(
                    "Saves to \"${components.modePlaylists.nameFor(mode)}\" in Spotify",
                    MaterialTheme.typography.labelSmall,
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    color = Bpm.Faint,
                    align = TextAlign.Center,
                )
            }
            Gap(12)
        }

        Gap(8)
    }
}

/**
 * Deliberately short. These go to Spotify's genre search, which matches its
 * own vocabulary, so obscure terms return nothing and a long list mostly
 * produces decision paralysis.
 */
private val GenreOptions = listOf(
    "techno", "house", "drum and bass", "hardstyle", "metal", "rock",
    "hip hop", "pop", "indie", "lo-fi", "ambient", "soul", "jazz", "classical",
)
