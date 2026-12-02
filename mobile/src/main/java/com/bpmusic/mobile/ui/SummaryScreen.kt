package com.bpmusic.mobile.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bpmusic.core.SessionSummary

/**
 * The screen after Stop: what the session amounted to. Time and heart up
 * top, where the zones went in the middle, and the soundtrack at the end,
 * which is the part no ordinary fitness app can show.
 */
@Composable
fun ColumnScope.SessionSummaryView(summary: SessionSummary, trace: List<TracePoint>) {
    val colour = modeColour(summary.mode)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Gap(4)
        OneLine(
            "${summary.mode.label.uppercase()} DONE",
            MaterialTheme.typography.labelMedium.copy(letterSpacing = 2.sp),
            color = colour,
        )
        OneLine(
            duration(summary.durationSec),
            MaterialTheme.typography.displayLarge.copy(fontSize = 84.sp, lineHeight = 84.sp),
            color = Bpm.Text,
        )
        OneLine("time", MaterialTheme.typography.labelMedium, color = Bpm.Muted)
    }

    Gap(16)
    FactStrip(
        listOf(
            (summary.avgHr?.toString() ?: "--") to "Avg heart",
            (summary.maxHr?.toString() ?: "--") to "Max heart",
            (summary.calories?.toString() ?: "--") to "Calories",
        )
    )
    if (summary.calories == null) {
        Text(
            "Add your weight in Health check to see calories.",
            Modifier.fillMaxWidth().then(Modifier),
            style = MaterialTheme.typography.labelSmall,
            color = Bpm.Faint,
            textAlign = TextAlign.Center,
        )
    }

    Gap(12)
    Panel {
        SectionLabel("Heart rate zones")
        ZoneBars(summary)
    }

    if (trace.size >= 2) {
        Gap(12)
        Panel { TraceChart(trace, ceiling = null) }
    }

    Gap(12)
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Soundtrack", Modifier.weight(1f))
            OneLine(
                "${songsLabel(summary.tracks.size)} · ${summary.likes} liked · ${summary.skips} skipped",
                MaterialTheme.typography.labelMedium,
                color = Bpm.Muted,
            )
        }
        if (summary.tracks.isEmpty()) {
            Text("No songs played.", style = MaterialTheme.typography.bodySmall, color = Bpm.Muted)
        }
        summary.tracks.forEach { track ->
            Row(Modifier.fillMaxWidth().then(Modifier), verticalAlignment = Alignment.CenterVertically) {
                OneLine(
                    duration(track.atSec),
                    MaterialTheme.typography.labelMedium,
                    Modifier.width(44.dp),
                    color = Bpm.Faint,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        track.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = Bpm.Text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        track.artist,
                        style = MaterialTheme.typography.labelMedium,
                        color = Bpm.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                track.bpm?.let {
                    OneLine("${it.toInt()}", MaterialTheme.typography.titleSmall, color = Bpm.Tempo)
                }
            }
            Gap(8)
        }
    }
    Gap(8)
}

/**
 * Minutes in each zone as horizontal bars, warmer as they go up, each with
 * its share of the session. The longest bar spans the width, so the shape of
 * the workout reads at a glance even when the total was short.
 */
@Composable
private fun ZoneBars(summary: SessionSummary) {
    val names = listOf("Easy", "Fat burn", "Cardio", "Hard", "Peak")
    val ranges = listOf("50-60%", "60-70%", "70-80%", "80-90%", "90%+")
    val colours = listOf(
        Color(0xFF97ACC8), Color(0xFFAFD472), Color(0xFFF99D1B), Bpm.Pulse, Bpm.Stop,
    )
    // Rest, under half of maximum, gets a row too. Without it the zones of a
    // session with a warm-up or pauses added up to well under 100 percent,
    // and the missing time looked like a bug.
    val allNames = listOf("Rest") + names
    val allRanges = listOf("under 50%") + ranges
    val allColours = listOf(Bpm.Faint) + colours
    val allSeconds = listOf(summary.restSeconds) + summary.zoneSeconds
    val total = allSeconds.sum().coerceAtLeast(1)
    val longest = allSeconds.maxOrNull()?.coerceAtLeast(1) ?: 1
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in 5 downTo 0) {
            val seconds = allSeconds.getOrElse(i) { 0 }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(76.dp)) {
                    OneLine(allNames[i], MaterialTheme.typography.labelLarge, color = Bpm.Text)
                    OneLine(allRanges[i], MaterialTheme.typography.labelSmall, color = Bpm.Faint)
                }
                Canvas(Modifier.weight(1f).height(12.dp)) {
                    drawRoundRect(Bpm.PanelRaised, cornerRadius = CornerRadius(size.height / 2))
                    val w = size.width * seconds / longest
                    if (w > 0) {
                        drawRoundRect(
                            allColours[i],
                            topLeft = Offset.Zero,
                            size = Size(w.coerceAtLeast(size.height), size.height),
                            cornerRadius = CornerRadius(size.height / 2),
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                OneLine(
                    "${duration(seconds)}  ${seconds * 100 / total}%",
                    MaterialTheme.typography.labelMedium,
                    Modifier.width(78.dp),
                    color = Bpm.Muted,
                    align = TextAlign.End,
                )
            }
        }
    }
}

/** 0:42, 12:05, 1:03:20. */
private fun duration(totalSec: Int): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
