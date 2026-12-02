package com.bpmusic.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.bpmusic.core.SessionSummary
import com.bpmusic.mobile.App
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Every finished session, newest first. Tap one for its full summary.
 *
 * The totals strip up top is what a thesis demo wants: how often, how long,
 * how hard, across everything recorded so far.
 */
@Composable
fun HistoryScreen() {
    val history = App.components.sessionHistory
    val sessions by history.sessions.collectAsStateCompat()
    var open by remember { mutableStateOf<SessionSummary?>(null) }

    val selected = open
    if (selected != null) {
        BackHandler { open = null }
        Page(
            dock = {
                SecondaryAction(
                    "Delete this session",
                    icon = Icons.Filled.Delete,
                    onClick = {
                        history.remove(selected)
                        open = null
                    },
                )
            },
        ) {
            OneLine(
                dateOf(selected.startedAtMillis),
                MaterialTheme.typography.labelLarge,
                Modifier.fillMaxWidth(),
                color = Bpm.Muted,
            )
            Gap(4)
            // The minute-by-minute chart is not kept, only the summary.
            SessionSummaryView(selected, emptyList())
        }
        return
    }

    Page {
        if (sessions.isEmpty()) {
            Gap(40)
            Text(
                "No sessions yet. Finish one of at least half a minute and it appears here.",
                style = MaterialTheme.typography.bodyMedium,
                color = Bpm.Muted,
            )
            return@Page
        }

        val totalSec = sessions.sumOf { it.durationSec }
        val heart = sessions.mapNotNull { it.avgHr }
        FactStrip(
            listOf(
                "${sessions.size}" to "Sessions",
                "${totalSec / 3600}h ${(totalSec % 3600) / 60}m" to "Total time",
                (if (heart.isEmpty()) "--" else "${heart.average().toInt()}") to "Avg heart",
            )
        )
        Gap(16)

        sessions.forEach { s ->
            Panel(onClick = { open = s }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The mode's colour as a bar down the side: the list reads
                    // as a pattern of workouts and sleeps before any word.
                    Box(
                        Modifier
                            .width(4.dp)
                            .height(40.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(modeColour(s.mode))
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        OneLine(s.mode.label, MaterialTheme.typography.titleSmall, color = Bpm.Text)
                        OneLine(dateOf(s.startedAtMillis), MaterialTheme.typography.labelMedium, color = Bpm.Muted)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        OneLine(duration(s.durationSec), MaterialTheme.typography.titleSmall, color = Bpm.Text)
                        OneLine(
                            listOfNotNull(
                                s.avgHr?.let { "$it bpm" },
                                songsLabel(s.tracks.size),
                            ).joinToString(" · "),
                            MaterialTheme.typography.labelMedium,
                            color = Bpm.Muted,
                        )
                    }
                }
            }
            Gap(10)
        }
    }
}

/** 1 song, 2 songs. */
fun songsLabel(n: Int) = if (n == 1) "1 song" else "$n songs"

private fun dateOf(millis: Long): String =
    SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(millis))

private fun duration(totalSec: Int): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
