package com.bpmusic.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bpmusic.mobile.App
import kotlinx.coroutines.launch

/**
 * Scan, then analyse. The tempo index built here is what makes the adaptive
 * trick possible: no track is ever stretched across the full range, the
 * selector picks one that is already close.
 *
 * Shows the local files only. Spotify tracks have their own screen, and a
 * mixed list of two thousand rows answered no question anyone had.
 */
@Composable
fun LibraryScreen(onContinue: () -> Unit) {
    val components = App.components
    val scope = rememberCoroutineScope()
    val tracks by components.library.tracks.collectAsStateCompat()
    val progress by components.analysisQueue.progress.collectAsStateCompat()
    var scanning by remember { mutableStateOf(false) }

    val local = remember(tracks) {
        tracks.filter { !it.uri.startsWith("spotify:") }.sortedBy { it.bpm ?: Double.MAX_VALUE }
    }
    val analysed = local.count { it.bpm != null }

    Page(
        dock = {
            if (progress.running) {
                JobProgress("Measuring tempo, ${progress.done} of ${progress.total}", progress.fraction)
                Gap(10)
            } else {
                PrimaryAction(
                    if (scanning) "Scanning" else if (local.isEmpty()) "Scan my music" else "Scan again",
                    enabled = !scanning,
                    icon = Icons.Filled.Refresh,
                    colour = Bpm.Tempo,
                    onColour = Bpm.OnTempo,
                    onClick = {
                        scanning = true
                        scope.launch {
                            val found = runCatching { components.scanner.scan() }.getOrDefault(emptyList())
                            components.library.mergeDiscovered(found)
                            components.analysisQueue.start()
                            scanning = false
                        }
                    },
                )
                Gap(8)
            }
            SecondaryAction("Done", onClick = onContinue)
        },
    ) {
        Lead("Files on this phone can be stretched to any tempo nearby, so they follow your heart most closely.")
        Gap(16)

        FactStrip(listOf("${local.size}" to "Files found", "$analysed" to "Tempo measured"))
        if (progress.running) {
            Gap(10)
            Text(
                "Each file is decoded and analysed on the phone, which is heavy. A big library is best left on a charger.",
                style = MaterialTheme.typography.bodySmall,
                color = Bpm.Muted,
            )
        }

        Gap(18)
        if (local.isNotEmpty()) SectionLabel("Slowest to fastest")
        local.take(MAX_ROWS).forEach { track ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(Bpm.Panel)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(track.title, style = MaterialTheme.typography.titleSmall, color = Bpm.Text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, style = MaterialTheme.typography.labelMedium, color = Bpm.Muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    track.bpm?.toInt()?.toString() ?: "--",
                    style = MaterialTheme.typography.headlineSmall,
                    color = if (track.bpm != null) Bpm.Tempo else Bpm.Muted,
                )
            }
        }
        if (local.size > MAX_ROWS) {
            Gap(8)
            Text("And ${local.size - MAX_ROWS} more.", style = MaterialTheme.typography.bodySmall, color = Bpm.Muted)
        }
        Gap(24)
    }
}

/** Plain rows inside a scrolling page, so the list is capped to keep it quick. */
private const val MAX_ROWS = 300
