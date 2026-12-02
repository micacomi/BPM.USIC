package com.bpmusic.wear

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material.Colors
import androidx.wear.compose.material.MaterialTheme

/**
 * The phone's palette, Wada's combination 340: Black, Peach Red, Sea Green
 * and Neutral Gray. Wear Compose uses the older Material colour model, so the
 * same colours are restated here in that vocabulary rather than shared.
 *
 * One difference from the phone: the background is true black, not Wada's
 * near-black. On an OLED watch a black pixel is a pixel switched off, which is
 * both the deepest black there is and free battery.
 */
object WatchPalette {
    val Ink = Color(0xFF000000)
    val Panel = Color(0xFF1C1F21)
    val Line = Color(0xFF2B3033)
    val Text = Color(0xFFF3F1EA)
    val Muted = Color(0xFFB6BFC1)
    val Faint = Color(0xFF79817F)
    val Pulse = Color(0xFFF15A30)
    val Tempo = Color(0xFF00B49B)
    val OnTempo = Color(0xFF00140F)
    val Caution = Color(0xFFFFDD00)
    val Stop = Color(0xFFE31F26)
}

private val WatchColors = Colors(
    primary = WatchPalette.Tempo,
    primaryVariant = Color(0xFF0B3A33),
    onPrimary = WatchPalette.OnTempo,

    secondary = WatchPalette.Tempo,
    secondaryVariant = Color(0xFF0B3A33),
    onSecondary = WatchPalette.OnTempo,

    background = Color.Black,
    onBackground = WatchPalette.Text,

    surface = WatchPalette.Panel,
    onSurface = WatchPalette.Text,
    onSurfaceVariant = WatchPalette.Muted,

    error = WatchPalette.Caution,
    onError = Color(0xFF2A1A00),
)

@Composable
fun BpmusicWatchTheme(content: @Composable () -> Unit) {
    MaterialTheme(colors = WatchColors, content = content)
}
