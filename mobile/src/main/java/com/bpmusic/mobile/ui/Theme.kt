package com.bpmusic.mobile.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bpmusic.mobile.R

/**
 * The design system, in one file.
 *
 * The palette is combination 340 from Sanzo Wada's Dictionary of Color
 * Combinations (Seigensha): Black, Peach Red, Sea Green and Neutral Gray.
 * Black with two accents, the way a music app is expected to look, and the
 * two accents fall exactly onto the two things this app is about.
 *
 * Those two colours carry meaning everywhere and are never used for anything
 * else: [Bpm.Pulse] is the heart, [Bpm.Tempo] is the music. Every screen, the
 * watch and the tile follow that rule, so a red number is always a pulse and
 * a green one is always a tempo without anyone having to read a label. Start
 * is green too, because starting a session is pressing play.
 *
 * Surfaces are steps up from the Black rather than new colours, so the page
 * stays one dark field with lighter cards floating on it.
 *
 * Type is two families. Big Shoulders is a condensed display face drawn after
 * stadium and scoreboard lettering, which is where big numbers read at arm's
 * length mid-workout belong. Manrope does everything else quietly.
 */
object Bpm {
    /** A shade under Wada's Black, so the cards on it read as lifted. */
    val Ink = Color(0xFF0A0B0C)
    val Panel = Color(0xFF16191B)
    val PanelRaised = Color(0xFF24292B)
    val Line = Color(0xFF26292B)
    val Text = Color(0xFFF3F1EA)
    /** Wada's Neutral Gray, the fourth colour of the combination. */
    val Muted = Color(0xFFB6BFC1)
    /** Quieter than Muted, for captions and units. */
    val Faint = Color(0xFF79817F)
    /** Wada's Peach Red. The heart. */
    val Pulse = Color(0xFFF15A30)
    val OnPulse = Color(0xFF1C0A04)
    /** Wada's Sea Green. The music, and play. */
    val Tempo = Color(0xFF00B49B)
    val OnTempo = Color(0xFF00140F)
    /** Wada's Apricot Yellow. */
    val Caution = Color(0xFFFFDD00)
    /** Wada's Spectrum Red. */
    val Stop = Color(0xFFE31F26)
}

val DisplayFamily = FontFamily(
    Font(R.font.display_bold, FontWeight.Bold),
    Font(R.font.display_extrabold, FontWeight.ExtraBold),
)

val BodyFamily = FontFamily(
    Font(R.font.body_regular, FontWeight.Normal),
    Font(R.font.body_medium, FontWeight.Medium),
    Font(R.font.body_semibold, FontWeight.SemiBold),
    Font(R.font.body_bold, FontWeight.Bold),
)

private fun display(size: Int, line: Int, weight: FontWeight = FontWeight.ExtraBold) = TextStyle(
    fontFamily = DisplayFamily,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
)

private fun body(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) =
    TextStyle(
        fontFamily = BodyFamily,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = line.sp,
        letterSpacing = tracking.sp,
    )

/**
 * A modular scale of roughly 1.25 from a 15sp body. Display sizes are for
 * numbers, headline sizes for screen and card titles, the rest is Manrope.
 */
private val BpmTypography = Typography(
    displayLarge = display(96, 88),
    displayMedium = display(72, 68),
    displaySmall = display(52, 50),
    headlineLarge = display(40, 42),
    headlineMedium = display(32, 34),
    headlineSmall = display(26, 28, FontWeight.Bold),
    titleLarge = body(20, 26, FontWeight.Bold),
    titleMedium = body(16, 22, FontWeight.SemiBold),
    titleSmall = body(14, 20, FontWeight.SemiBold),
    bodyLarge = body(16, 24),
    bodyMedium = body(15, 22),
    bodySmall = body(13, 19),
    labelLarge = body(14, 20, FontWeight.SemiBold, 0.1),
    labelMedium = body(12, 16, FontWeight.SemiBold, 0.2),
    labelSmall = body(11, 14, FontWeight.Medium, 0.2),
)

/**
 * Radii follow hierarchy rather than being one value everywhere: small parts
 * are tighter, the big surfaces softer.
 */
private val BpmShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/**
 * Dark only, on purpose: this is used mid-workout and at night. Every "on"
 * colour is set explicitly, because leaving them to Material defaults is what
 * once made the app look like it sat behind a dimmed dialog.
 */
private val BpmColors = darkColorScheme(
    primary = Bpm.Pulse,
    onPrimary = Bpm.OnPulse,
    primaryContainer = Color(0xFF3B1A10),
    onPrimaryContainer = Color(0xFFFFDBCF),

    secondary = Bpm.Tempo,
    onSecondary = Bpm.OnTempo,
    secondaryContainer = Color(0xFF0B3A33),
    onSecondaryContainer = Color(0xFFC4F3EA),

    tertiary = Bpm.Caution,
    onTertiary = Color(0xFF2A1A00),

    background = Bpm.Ink,
    onBackground = Bpm.Text,

    surface = Bpm.Ink,
    onSurface = Bpm.Text,
    surfaceVariant = Bpm.Panel,
    onSurfaceVariant = Bpm.Muted,
    surfaceContainer = Bpm.Panel,
    surfaceContainerLow = Bpm.Panel,
    surfaceContainerHigh = Bpm.PanelRaised,
    surfaceContainerHighest = Bpm.PanelRaised,

    outline = Color(0xFF3A4044),
    outlineVariant = Bpm.Line,

    error = Bpm.Stop,
    onError = Color(0xFF2A0005),
)

@Composable
fun BpmusicTheme(content: @Composable () -> Unit) {
    // The system font size setting is honoured up to a point and no further.
    // Every label here is sized to sit on one line of a button or a tile, and
    // at the largest system setting those same labels wrapped to two lines
    // and pushed the numbers off their cards.
    val density = LocalDensity.current
    val capped = Density(density.density, density.fontScale.coerceAtMost(MAX_FONT_SCALE))
    CompositionLocalProvider(LocalDensity provides capped) {
        MaterialTheme(colorScheme = BpmColors, typography = BpmTypography, shapes = BpmShapes) {
            // Without this nothing paints the scheme's background and the
            // Activity's window background shows through instead.
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
                content = content,
            )
        }
    }
}

private const val MAX_FONT_SCALE = 1.15f
