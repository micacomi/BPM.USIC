package com.bpmusic.mobile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bpmusic.core.SessionMode
import com.bpmusic.core.SafetyState
import com.bpmusic.core.TrackChoice
import com.bpmusic.core.UserProfile
import com.bpmusic.mobile.App
import kotlinx.coroutines.delay

/*
 * Shared pieces. Every screen is built from these, which is what keeps
 * spacing, radii and colour consistent without each screen re-deciding them.
 */

/**
 * The standard page: one scrolling column, and under it a dock that does not
 * scroll. The dock holds the screen's one main action, so Start and Stop are
 * always under the thumb in the same place and never below the fold.
 */
@Composable
fun Page(
    dock: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val margin = pageMargin()
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .wrapContentWidth(Alignment.CenterHorizontally)
                    .widthIn(max = MAX_CONTENT_WIDTH)
                    .fillMaxWidth()
                    .padding(start = margin, end = margin, top = 8.dp, bottom = 24.dp),
                content = content,
            )
            // Content fades out above the dock instead of stopping at a hard
            // line. The line made the dock read as a box with the round play
            // button stuck inside it.
            if (dock != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(32.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Bpm.Ink)))
                )
            }
        }
        if (dock != null) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .wrapContentWidth(Alignment.CenterHorizontally)
                    .widthIn(max = MAX_CONTENT_WIDTH)
                    .fillMaxWidth()
                    .padding(start = margin, end = margin, top = 10.dp, bottom = 14.dp),
                content = dock,
            )
        }
    }
}

/**
 * Text that stays on one line whatever happens. Everything on a button, a
 * pill or a tile goes through this.
 *
 * A label that does not fit is first made smaller, a step at a time, down to
 * [minScale] of its size. Only if it still does not fit is it cut with an
 * ellipsis. Cutting first is what made "Recovery" read "Reco..." on a narrow
 * phone with large system text, where shrinking it by a fifth was enough.
 *
 * The scale is remembered per text length, so an animated number that ticks
 * from 99 to 100 can shrink once, while ticking within the same width does
 * not re-measure from full size on every frame.
 */
@Composable
fun OneLine(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    align: TextAlign? = null,
    minScale: Float = 0.7f,
) {
    var scale by remember(text.length, style) { mutableFloatStateOf(1f) }
    val fitted = if (scale >= 1f || !style.fontSize.isSp) style else style.copy(
        fontSize = style.fontSize * scale,
        lineHeight = if (style.lineHeight.isSp) style.lineHeight * scale else style.lineHeight,
    )
    Text(
        text,
        modifier,
        color = color,
        style = fitted,
        textAlign = align,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { result ->
            if (result.hasVisualOverflow && scale > minScale) {
                scale = (scale - 0.06f).coerceAtLeast(minScale)
            }
        },
    )
}

/**
 * True on a phone that is narrow for the text it has to hold: a small screen,
 * display zoom turned up, or large system text, which all come to the same
 * thing. Layouts use it to put four things in two rows instead of one.
 *
 * Measured as width in dp divided by the font scale, so a 411dp wide screen
 * at 1.15x text counts as about 357dp of room for words.
 */
@Composable
fun isCompact(): Boolean {
    val width = LocalConfiguration.current.screenWidthDp
    val fontScale = LocalDensity.current.fontScale
    return width / fontScale < COMPACT_TEXT_ROOM_DP
}

/**
 * Four mode pills need about this much to sit in one row at full size:
 * "Recovery" alone is some 66dp of text plus padding. Found on a 360dp
 * Galaxy S22 at normal text size, where one row forced it to shrink.
 */
private const val COMPACT_TEXT_ROOM_DP = 400f

/** Side margin of every page: tighter where every dp counts. */
@Composable
fun pageMargin() = if (isCompact()) 14.dp else 18.dp

/**
 * Content never stretches wider than this. On a tablet or a phone turned
 * sideways the column sits in the middle instead of spreading tiles and
 * buttons across the whole screen.
 */
private val MAX_CONTENT_WIDTH = 600.dp

/** A short line of explanation under a screen's title. */
@Composable
fun Lead(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Bpm.Muted)
}

/** Names a group of controls. Sentence case, muted, never shouting. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = Bpm.Muted,
    )
}

@Composable
fun Gap(height: Int) = Spacer(Modifier.height(height.dp))

/**
 * What sits behind every screen: plain black. An earlier version washed the
 * page in faint red and green light; it was one effect too many, and a
 * quiet page is what lets the live numbers be the loudest thing on it.
 */
fun Modifier.ambientGlow(): Modifier = background(Bpm.Ink)

/**
 * The one surface: a flat, rounded card a step lighter than the page. No
 * border unless it is selected, which is shown by an accent outline, never by
 * a fill change, so selected and unselected cards keep the same weight.
 */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    accent: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val border by animateColorAsState(accent ?: Color.Transparent, tween(250), label = "panelBorder")
    val shape = MaterialTheme.shapes.large
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Bpm.Panel)
            .then(if (accent != null) Modifier.border(1.5.dp, border, shape) else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(16.dp),
        content = content,
    )
}

/**
 * Start, as one big round play button with the music's glow under it: the
 * single bright object on a dark page, and the thing a thumb finds without
 * looking. The label under it says what pressing it will start.
 */
@Composable
fun PlayButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    size: Int = 76,
    icon: ImageVector = Icons.Filled.PlayArrow,
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(size.dp)
                .then(
                    if (enabled) Modifier.shadow(22.dp, CircleShape, ambientColor = Bpm.Tempo, spotColor = Bpm.Tempo)
                    else Modifier
                )
                .clip(CircleShape)
                .background(if (enabled) Bpm.Tempo else Bpm.Line)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = if (enabled) Bpm.OnTempo else Bpm.Muted,
                modifier = Modifier.size((size * if (icon == Icons.Filled.PlayArrow) 0.46f else 0.38f).dp),
            )
        }
        Gap(8)
        OneLine(label, MaterialTheme.typography.labelLarge, color = if (enabled) Bpm.Text else Bpm.Muted)
    }
}

/**
 * Where the music comes from, chosen right beside the button that starts it:
 * your local music on the left, Spotify on the right, play in the middle. Picking
 * the source and pressing play are one gesture apart, and the row fills the
 * width so the round button no longer floats alone in a strip.
 */
@Composable
fun StartRow(
    useSpotify: Boolean,
    onSource: (Boolean) -> Unit,
    phoneCaption: String?,
    spotifyCaption: String?,
    enabled: Boolean = true,
    centre: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        SourceChoice(
            "Local", Icons.Filled.LibraryMusic, phoneCaption,
            selected = !useSpotify, enabled = enabled, onClick = { onSource(false) },
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.weight(1.3f)) { centre() }
        SourceChoice(
            "Spotify", Icons.Filled.GraphicEq, spotifyCaption,
            selected = useSpotify, enabled = enabled, onClick = { onSource(true) },
            modifier = Modifier.weight(1f),
        )
    }
}

/** One side of [StartRow]: a small round toggle, lit in music green when chosen. */
@Composable
private fun SourceChoice(
    label: String,
    icon: ImageVector,
    caption: String?,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fill by animateColorAsState(if (selected) Bpm.Tempo.copy(alpha = 0.16f) else Color.Transparent, tween(200), label = "srcFill")
    val edge by animateColorAsState(if (selected) Bpm.Tempo else Bpm.Line, tween(200), label = "srcEdge")
    Column(
        modifier
            // The whole column is the touch target, but it draws no press
            // highlight: a grey box flashing round a round button is the
            // "invisible rectangle" this row exists to get rid of. The circle
            // lighting up green is the feedback.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(top = 12.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(fill)
                .border(1.5.dp, edge, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (selected) Bpm.Tempo else Bpm.Muted, modifier = Modifier.size(22.dp))
        }
        Gap(6)
        OneLine(label, MaterialTheme.typography.labelLarge, color = if (selected) Bpm.Text else Bpm.Muted)
        if (caption != null) OneLine(caption, MaterialTheme.typography.labelSmall, color = Bpm.Faint)
    }
}

/** Stop, the round dark twin of [PlayButton]: same place, no glow, so it never competes. */
@Composable
fun StopButton(label: String, onClick: () -> Unit, size: Int = 64) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(size.dp)
                .clip(CircleShape)
                .background(Bpm.PanelRaised)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Stop,
                contentDescription = label,
                tint = Bpm.Text,
                modifier = Modifier.size((size * 0.40f).dp),
            )
        }
        Gap(8)
        OneLine(label, MaterialTheme.typography.labelLarge, color = Bpm.Muted)
    }
}

/**
 * The heartbeat as a monitor trace: a faint line of beats with a bright sweep
 * running along it at the actual heart rate, two beats per width. Flat and
 * dim when there is no pulse, so it also answers "is the watch talking".
 */
@Composable
fun HeartbeatLine(bpm: Double?, modifier: Modifier = Modifier, colour: Color = Bpm.Pulse) {
    val beatMs = bpm?.let { (60_000.0 / it).toInt() }?.coerceIn(300, 2000) ?: 1000
    val transition = rememberInfiniteTransition(label = "ecg")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(beatMs * 2, easing = LinearEasing)),
        label = "ecgSweep",
    )
    Canvas(modifier.fillMaxWidth().height(46.dp)) {
        val w = size.width
        val h = size.height
        val mid = h * 0.58f
        if (bpm == null) {
            drawLine(Bpm.Line, Offset(0f, mid), Offset(w, mid), 2.dp.toPx())
            return@Canvas
        }
        // One PQRST complex per half width: a small P bump, the tall R spike
        // between a dip either side, and the rounder T wave after it.
        val beat = w / 2f
        val path = Path().apply {
            moveTo(0f, mid)
            for (b in 0..1) {
                val x0 = b * beat
                fun p(fx: Float, dy: Float) = lineTo(x0 + beat * fx, mid + h * dy)
                p(0.28f, 0f); p(0.33f, -0.10f); p(0.38f, 0f)
                p(0.45f, 0f); p(0.48f, 0.10f); p(0.52f, -0.52f); p(0.56f, 0.24f); p(0.59f, 0f)
                p(0.68f, 0f); p(0.74f, -0.14f); p(0.80f, 0f)
                p(1.0f, 0f)
            }
        }
        val stroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(path, colour.copy(alpha = 0.22f), style = stroke)
        // The bright part trails the sweep, fading out behind it, the way a
        // monitor's trace does.
        val head = sweep * w
        val tail = w * 0.38f
        clipRect(left = head - tail, right = head) {
            drawPath(
                path,
                Brush.horizontalGradient(
                    listOf(Color.Transparent, colour),
                    startX = head - tail,
                    endX = head,
                ),
                style = stroke,
            )
        }
    }
}

/**
 * The four modes as chips, centred and wrapping as space allows. The chosen
 * one is filled in play green, the rest are outlines, so the choice reads at
 * a glance without four competing colours.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModeChips(selected: SessionMode, onPick: (SessionMode) -> Unit, enabled: Boolean = true) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        // Two and two where four do not fit, rather than three and a lone
        // Sleep on its own row.
        maxItemsInEachRow = if (isCompact()) 2 else 4,
    ) {
        SessionMode.entries.forEach { m ->
            val active = m == selected
            Box(
                Modifier
                    .heightIn(min = 38.dp)
                    .clip(CircleShape)
                    .background(if (active) Bpm.Tempo else Color.Transparent)
                    .border(1.dp, if (active) Bpm.Tempo else Bpm.Line, CircleShape)
                    .clickable(enabled = enabled) { onPick(m) }
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                OneLine(
                    m.label,
                    MaterialTheme.typography.labelLarge,
                    color = if (active) Bpm.OnTempo else Bpm.Muted,
                )
            }
        }
    }
}

/**
 * The main action on a screen when it is not Start: Connect, Build, Scan. A
 * plain pill in the music colour; the glow is kept for the play button.
 */
@Composable
fun PrimaryAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    colour: Color = Bpm.Tempo,
    onColour: Color = Bpm.OnTempo,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colour,
            contentColor = onColour,
            disabledContainerColor = Bpm.Line,
            disabledContentColor = Bpm.Muted,
        ),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        ActionLabel(text, MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
    }
}

@Composable
fun SecondaryAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = 50.dp),
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 14.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Bpm.Text),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        ActionLabel(text, MaterialTheme.typography.labelLarge)
    }
}

/** A button's label. The weight is what lets the ellipsis work next to an icon. */
@Composable
private fun RowScope.ActionLabel(text: String, style: TextStyle) {
    OneLine(text, style, Modifier.weight(1f, fill = false))
}

/** A line of help that belongs to the action below it. Wraps freely, because it is not a label. */
@Composable
fun DockNote(text: String, colour: Color = Bpm.Muted) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        style = MaterialTheme.typography.bodySmall,
        color = colour,
        textAlign = TextAlign.Center,
    )
}

/**
 * A small choice: a mode, a preset, a genre. Fixed height, one line, and the
 * selected one takes its colour as border, text and a faint fill.
 */
@Composable
fun Pill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    colour: Color = Bpm.Pulse,
    enabled: Boolean = true,
) {
    val shape = MaterialTheme.shapes.small
    Box(
        modifier
            .heightIn(min = 40.dp)
            .clip(shape)
            .background(if (active) colour.copy(alpha = 0.16f) else Bpm.Panel)
            .border(1.dp, if (active) colour else Bpm.Line, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        OneLine(
            label,
            MaterialTheme.typography.labelLarge,
            color = if (active) colour else Bpm.Muted,
        )
    }
}

/**
 * The four modes at equal widths, for screens that start a session. Side by
 * side where there is room, two by two where there is not: four words in a
 * row on a narrow phone leaves each pill about the width of "Reco".
 */
@Composable
fun ModePills(selected: SessionMode, onPick: (SessionMode) -> Unit, enabled: Boolean = true) {
    val perRow = if (isCompact()) 2 else SessionMode.entries.size
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SessionMode.entries.chunked(perRow).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { m ->
                    Pill(
                        m.label,
                        active = m == selected,
                        onClick = { onPick(m) },
                        modifier = Modifier.weight(1f),
                        colour = modeColour(m),
                        enabled = enabled,
                    )
                }
            }
        }
    }
}

/**
 * A two-way switch drawn as one control, for choices where both options are
 * always visible: local files or Spotify.
 */
@Composable
fun <T> Segmented(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    caption: (T) -> String? = { null },
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(Bpm.Panel)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            val fill by animateColorAsState(
                if (active) Bpm.PanelRaised else Bpm.Panel,
                tween(200),
                label = "segment",
            )
            Column(
                Modifier
                    .weight(1f)
                    .clip(MaterialTheme.shapes.small)
                    .background(fill)
                    .clickable(enabled = enabled) { onSelect(value) }
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                OneLine(
                    label,
                    MaterialTheme.typography.labelLarge,
                    color = if (active) Bpm.Text else Bpm.Muted,
                )
                caption(value)?.let {
                    OneLine(it, MaterialTheme.typography.labelSmall, color = Bpm.Muted)
                }
            }
        }
    }
}

/** Neutral, caution or stop. Each message says what happened and what to do. */
enum class Tone { INFO, CAUTION, STOP }

@Composable
fun Notice(text: String, tone: Tone = Tone.INFO, modifier: Modifier = Modifier) {
    val colour = when (tone) {
        Tone.INFO -> Bpm.Tempo
        Tone.CAUTION -> Bpm.Caution
        Tone.STOP -> Bpm.Stop
    }
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(MaterialTheme.shapes.medium)
            .background(Bpm.Panel),
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(colour))
        Text(
            text,
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = if (tone == Tone.INFO) Bpm.Text else colour,
            fontWeight = if (tone == Tone.STOP) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

/**
 * A dot that beats at the given rate. The only ambient motion in the app, and
 * it is never decoration: it shows the heart rate signal is alive.
 */
@Composable
fun BeatDot(bpm: Double?, colour: Color = Bpm.Pulse, size: Int = 10) {
    val period = bpm?.let { (60_000.0 / it).toInt() }?.coerceIn(280, 2000) ?: 1600
    val transition = rememberInfiniteTransition(label = "beat")
    val beat by transition.animateFloat(
        initialValue = 0.75f,
        targetValue = 1.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(period / 2, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "beatScale",
    )
    Box(
        Modifier
            .size(size.dp)
            .scale(if (bpm != null) beat else 1f)
            .clip(CircleShape)
            .background(if (bpm != null) colour else Bpm.Line)
    )
}

/** The lowest and highest tempo any mode uses, so every band shares one axis. */
const val AXIS_MIN = 40.0
const val AXIS_MAX = 190.0

/**
 * Where a range sits on the tempo axis, as a bar. Putting every mode on the
 * same axis is what makes Sleep and Workout look different at a glance,
 * instead of being four identical cards with different words on them.
 */
@Composable
fun TempoBand(
    min: Double,
    max: Double,
    colour: Color,
    modifier: Modifier = Modifier,
    marker: Double? = null,
) {
    Canvas(modifier.fillMaxWidth().height(10.dp)) {
        val h = size.height
        val track = h * 0.3f
        fun x(v: Double) = (size.width * ((v - AXIS_MIN) / (AXIS_MAX - AXIS_MIN))).toFloat()
            .coerceIn(0f, size.width)

        drawLine(Bpm.Line, Offset(0f, h / 2), Offset(size.width, h / 2), track, StrokeCap.Round)
        drawLine(colour, Offset(x(min), h / 2), Offset(x(max), h / 2), h * 0.6f, StrokeCap.Round)
        marker?.let {
            drawCircle(Bpm.Text, radius = h / 2, center = Offset(x(it), h / 2))
        }
    }
}

/**
 * One big number with what it is underneath. The colour says heart or music,
 * the label says it again for anyone who has not learned the colours yet.
 */
@Composable
fun Reading(
    value: Double?,
    label: String,
    colour: Color,
    modifier: Modifier = Modifier,
    big: Boolean = true,
    trailing: @Composable (() -> Unit)? = null,
) {
    val animated by animateFloatAsState(
        targetValue = (value ?: 0.0).toFloat(),
        animationSpec = tween(600, easing = FastOutSlowInEasing),
        label = label,
    )
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OneLine(label, MaterialTheme.typography.labelLarge, Modifier.weight(1f, fill = false), color = colour)
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
        }
        OneLine(
            if (value == null || value <= 0.0) "--" else animated.toInt().toString(),
            if (big) MaterialTheme.typography.displayLarge else MaterialTheme.typography.displaySmall,
            color = Bpm.Text,
        )
    }
}

/**
 * Effort as a bar with the safety ceiling marked on it. The ceiling is the
 * point past which the controller starts pulling the tempo down, so showing
 * it explains the behaviour before the user has to wonder about it.
 */
@Composable
fun EffortBar(effort: Double, ceiling: Double, safety: SafetyState) {
    val fill by animateFloatAsState(
        effort.coerceIn(0.0, 1.0).toFloat(),
        tween(900, easing = FastOutSlowInEasing),
        label = "effort",
    )
    val colour by animateColorAsState(safetyColour(safety), tween(500), label = "effortColour")

    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Effort", style = MaterialTheme.typography.labelLarge, color = Bpm.Muted)
            Text(
                "${(effort * 100).toInt()}%",
                style = MaterialTheme.typography.labelLarge,
                color = if (safety == SafetyState.OK) Bpm.Text else colour,
            )
        }
        Gap(8)
        Canvas(Modifier.fillMaxWidth().height(14.dp)) {
            val h = size.height
            drawLine(Bpm.Line, Offset(h / 2, h / 2), Offset(size.width - h / 2, h / 2), h, StrokeCap.Round)
            if (fill > 0.005f) {
                val end = (h / 2 + (size.width - h) * fill)
                drawLine(colour, Offset(h / 2, h / 2), Offset(end, h / 2), h, StrokeCap.Round)
            }
            val cx = h / 2 + (size.width - h) * ceiling.toFloat()
            drawLine(Bpm.Caution, Offset(cx, -4f), Offset(cx, h + 4f), 2.dp.toPx())
        }
    }
}

fun safetyColour(safety: SafetyState): Color = when (safety) {
    SafetyState.OK -> Bpm.Pulse
    SafetyState.ABOVE_CEILING, SafetyState.COOLING_DOWN -> Bpm.Caution
    SafetyState.HARD_STOP -> Bpm.Stop
}

/** The heart rate at which the controller starts pulling back. */
fun ceilingHr(profile: UserProfile): Double {
    val fraction = if (profile.screening.anyFlag) 0.60 else 0.85
    return profile.restingHrBpm + profile.heartRateReserve * fraction
}

fun ceilingFraction(profile: UserProfile): Double = if (profile.screening.anyFlag) 0.60 else 0.85

/** One second of heart rate against music tempo. */
data class TracePoint(val heart: Double, val music: Double)

/**
 * The last three minutes of the session, sampled once a second. Sampled on a
 * timer rather than on every state change so the x axis is real time, which
 * is what makes the lag between heart and music visible.
 */
@Composable
fun rememberSessionTrace(): SnapshotStateList<TracePoint> {
    val engine = App.components.sessionEngine
    val trace = remember { mutableStateListOf<TracePoint>() }
    LaunchedEffect(Unit) {
        while (true) {
            val s = engine.state.value
            val hr = s.filteredHr
            if (s.running && hr != null) {
                trace.add(TracePoint(hr, s.musicBpm))
                if (trace.size > TRACE_SECONDS) trace.removeAt(0)
            }
            delay(1000)
        }
    }
    return trace
}

private const val TRACE_SECONDS = 180

/**
 * Heart rate and music tempo on one chart, with the ceiling as a dashed line.
 * This is the picture of the control loop: the blue line chasing the red one,
 * and flattening out when the red one crosses the dashes.
 */
@Composable
fun TraceChart(trace: List<TracePoint>, ceiling: Double?, modifier: Modifier = Modifier, height: Int = 110) {
    Column(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            LegendKey(Bpm.Pulse, "Heart")
            LegendKey(Bpm.Tempo, "Music")
            if (ceiling != null) LegendKey(Bpm.Caution, "Ceiling ${ceiling.toInt()}", dashed = true)
        }
        Gap(10)
        Box(Modifier.fillMaxWidth().height(height.dp)) {
            if (trace.size < 2) {
                // At the bottom, not the centre: with no data the scale is
                // built around the ceiling alone, which puts its dashed line
                // exactly through the middle.
                Text(
                    "Fills in once a session is running",
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = Bpm.Muted,
                )
            }
            Canvas(Modifier.fillMaxSize()) {
                val values = trace.flatMap { listOf(it.heart, it.music) }.filter { it > 0 } +
                    listOfNotNull(ceiling)
                val lo = ((values.minOrNull() ?: 60.0) - 10).coerceAtLeast(30.0)
                val hi = ((values.maxOrNull() ?: 160.0) + 10).coerceAtMost(220.0)
                fun y(v: Double) = (size.height * (1 - (v - lo) / (hi - lo))).toFloat()

                // Quiet guide lines every 20 bpm so the scale is readable
                // without an axis competing with the data.
                var g = (lo / 20).toInt() * 20.0 + 20
                while (g < hi) {
                    drawLine(Bpm.Line, Offset(0f, y(g)), Offset(size.width, y(g)), 1f)
                    g += 20
                }

                ceiling?.let {
                    drawLine(
                        Bpm.Caution.copy(alpha = 0.8f),
                        Offset(0f, y(it)),
                        Offset(size.width, y(it)),
                        2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)),
                    )
                }

                if (trace.size >= 2) {
                    val step = size.width / (TRACE_SECONDS - 1)
                    // Anchored to the right edge, so the newest second is
                    // always at the same place and the line grows leftwards.
                    val startX = size.width - step * (trace.size - 1)
                    fun series(pick: (TracePoint) -> Double, colour: Color, filled: Boolean) {
                        val path = Path()
                        var started = false
                        var firstX = 0f
                        var lastX = 0f
                        trace.forEachIndexed { i, p ->
                            val v = pick(p)
                            if (v <= 0) return@forEachIndexed
                            val px = startX + step * i
                            if (!started) {
                                path.moveTo(px, y(v)); started = true; firstX = px
                            } else {
                                path.lineTo(px, y(v))
                            }
                            lastX = px
                        }
                        if (!started) return
                        if (filled) {
                            // The music as a lit area, fading to nothing at
                            // the floor: the shape of the session at a glance.
                            val area = Path().apply {
                                addPath(path)
                                lineTo(lastX, size.height)
                                lineTo(firstX, size.height)
                                close()
                            }
                            drawPath(
                                area,
                                Brush.verticalGradient(listOf(colour.copy(alpha = 0.28f), Color.Transparent)),
                            )
                        }
                        drawPath(
                            path,
                            colour,
                            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                    series({ it.music }, Bpm.Tempo, filled = true)
                    series({ it.heart }, Bpm.Pulse, filled = false)
                }
            }
        }
    }
}

@Composable
private fun LegendKey(colour: Color, label: String, dashed: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.width(16.dp).height(4.dp)) {
            drawLine(
                colour,
                Offset(0f, size.height / 2),
                Offset(size.width, size.height / 2),
                size.height,
                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 4f)) else null,
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = Bpm.Muted)
    }
}

/**
 * The music, as one card: the tempo it is playing at in the music colour, and
 * next to it what is playing. The third line explains choices that otherwise
 * look like bugs, such as a 140 BPM track under a 70 BPM target (half time).
 */
@Composable
fun MusicCard(
    musicBpm: Double?,
    choice: TrackChoice?,
    waiting: String,
    starting: Boolean = false,
    liked: Boolean = false,
    onLike: (() -> Unit)? = null,
    onSkip: (() -> Unit)? = null,
    onBan: (() -> Unit)? = null,
) {
    val shown by animateFloatAsState(
        (musicBpm ?: 0.0).toFloat(),
        tween(600, easing = FastOutSlowInEasing),
        label = "musicBpm",
    )
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OneLine(
                if (musicBpm == null || musicBpm <= 0.0) "--" else shown.toInt().toString(),
                MaterialTheme.typography.displaySmall.copy(fontSize = 46.sp, lineHeight = 46.sp),
                Modifier.width(78.dp),
                color = Bpm.Tempo,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OneLine("music bpm", MaterialTheme.typography.labelLarge, color = Bpm.Tempo)
                    Spacer(Modifier.width(8.dp))
                    EqualizerBars(
                        bpm = musicBpm?.takeIf { choice != null && !starting && it > 0 },
                    )
                }
                if (choice == null) {
                    OneLine(waiting, MaterialTheme.typography.bodySmall, color = Bpm.Muted)
                } else {
                    // A song title is not a label: shrinking it to fit makes
                    // a long one unreadable, so it gets a second line instead.
                    Text(
                        "${choice.track.title}, ${choice.track.artist}",
                        style = MaterialTheme.typography.titleSmall,
                        color = Bpm.Text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    OneLine(
                        // Asked for is not the same as playing. Until Spotify
                        // confirms, the card says so instead of pretending.
                        if (starting) "Waiting for Spotify" else trackTempoLabel(choice),
                        MaterialTheme.typography.labelMedium,
                        color = Bpm.Muted,
                    )
                }
            }
        }
        if (choice != null && (onLike != null || onSkip != null || onBan != null)) {
            Gap(12)
            // What do you think of this one. Each press also teaches the app
            // about the artist and genre, not just this song.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                onLike?.let {
                    TrackAction(
                        if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        if (liked) "Liked" else "Like",
                        if (liked) Bpm.Pulse else Bpm.Muted,
                        it,
                    )
                }
                onSkip?.let { TrackAction(Icons.Filled.SkipNext, "Skip", Bpm.Muted, it) }
                onBan?.let { TrackAction(Icons.Filled.Block, "Never", Bpm.Muted, it) }
            }
        }
    }
}

/** One of the like / skip / never buttons: an icon over a word, no box around it. */
@Composable
private fun TrackAction(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(24.dp))
        Gap(2)
        OneLine(label, MaterialTheme.typography.labelMedium, color = tint)
    }
}

/**
 * Four bars that bounce on the beat of the music, the music's equivalent of
 * the heart's [BeatDot]. Each bar is a beat long and they are out of phase,
 * so together they move like a level meter rather than a metronome. Flat and
 * dim when nothing is playing, so they also answer "is anything playing".
 */
@Composable
fun EqualizerBars(bpm: Double?, colour: Color = Bpm.Tempo) {
    val beatMs = bpm?.let { (60_000.0 / it).toInt() }?.coerceIn(250, 1500) ?: 1000
    val transition = rememberInfiniteTransition(label = "eq")
    val phases = listOf(0.0f, 0.45f, 0.2f, 0.7f)
    val heights = phases.mapIndexed { i, phase ->
        val v by transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(beatMs / 2, delayMillis = (beatMs * phase / 2).toInt(), easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "eq$i",
        )
        v
    }
    Canvas(Modifier.width(18.dp).height(12.dp)) {
        val barW = size.width / 7f
        heights.forEachIndexed { i, v ->
            val h = if (bpm != null) size.height * v else size.height * 0.2f
            drawRoundRect(
                if (bpm != null) colour else Bpm.Line,
                topLeft = Offset(i * barW * 2f, size.height - h),
                size = Size(barW, h),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2),
            )
        }
    }
}

/**
 * The heart, as an instrument. The arc is effort from rest to maximum, the
 * amber tick on it is the ceiling where the music stops pushing, and the arc
 * changes colour when the safety controller steps in. One look answers how
 * hard, how close to the limit, and whether anything is wrong.
 */
@Composable
fun HeartGauge(
    hr: Double?,
    effort: Double,
    ceiling: Double,
    safety: SafetyState,
    modifier: Modifier = Modifier,
    label: String = "heart bpm",
    size: Int = 230,
) {
    val fill by animateFloatAsState(
        effort.coerceIn(0.0, 1.0).toFloat(),
        tween(900, easing = FastOutSlowInEasing),
        label = "gaugeFill",
    )
    val shown by animateFloatAsState(
        (hr ?: 0.0).toFloat(),
        tween(600, easing = FastOutSlowInEasing),
        label = "gaugeHr",
    )
    val colour by animateColorAsState(safetyColour(safety), tween(500), label = "gaugeColour")

    // Never wider than the page leaves room for, and the number inside scales
    // with the dial, so a small phone gets a smaller dial rather than a
    // number that spills over its arc.
    val room = LocalConfiguration.current.screenWidthDp - 2 * pageMargin().value.toInt() - 8
    val dial = size.coerceAtMost(room).coerceAtLeast(160)
    val scale = dial / 244f

    Box(modifier.size(dial.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 12.dp.toPx()
            val inset = stroke / 2 + 4.dp.toPx()
            val arc = Size(this.size.width - 2 * inset, this.size.height - 2 * inset)
            val corner = Offset(inset, inset)

            // A full ring from twelve o'clock, filling clockwise with effort.
            // Plain on purpose: the number in the middle is the instrument.
            drawArc(Bpm.Panel, 0f, 360f, false, corner, arc, style = Stroke(stroke))
            if (hr != null) {
                // A floor of a couple of percent, so a resting heart still
                // shows as a lit dot rather than an empty ring.
                val sweep = GAUGE_SWEEP * fill.coerceAtLeast(0.02f)
                drawArc(colour, GAUGE_START, sweep, false, corner, arc,
                    style = Stroke(stroke, cap = StrokeCap.Round))
            }
            val angle = Math.toRadians((GAUGE_START + GAUGE_SWEEP * ceiling.coerceIn(0.0, 1.0)).toDouble())
            val r = arc.width / 2
            val inner = r - stroke / 2 - 3.dp.toPx()
            val outer = r + stroke / 2 + 3.dp.toPx()
            val cos = kotlin.math.cos(angle).toFloat()
            val sin = kotlin.math.sin(angle).toFloat()
            drawLine(
                Bpm.Caution,
                Offset(center.x + inner * cos, center.y + inner * sin),
                Offset(center.x + outer * cos, center.y + outer * sin),
                3.dp.toPx(),
                StrokeCap.Round,
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            OneLine(
                if (hr == null || hr <= 0.0) "--" else shown.toInt().toString(),
                MaterialTheme.typography.displayLarge.copy(fontSize = (104 * scale).sp, lineHeight = (96 * scale).sp),
                color = Bpm.Text,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                BeatDot(hr, size = 8)
                Spacer(Modifier.width(7.dp))
                OneLine(label, MaterialTheme.typography.labelLarge, color = Bpm.Pulse)
            }
            OneLine(
                if (hr == null) "waiting for a pulse" else "${(effort * 100).toInt()}% effort",
                MaterialTheme.typography.labelMedium,
                color = if (safety == SafetyState.OK) Bpm.Muted else colour,
            )
        }
    }
}

private const val GAUGE_START = -90f
private const val GAUGE_SWEEP = 360f

/**
 * A mode as a tile, for the two by two grid on Home. The band at the bottom
 * puts every mode on one tempo axis, so Sleep sits at the left and Workout at
 * the right and the difference is seen before it is read.
 */
@Composable
fun ModeTile(
    mode: SessionMode,
    ready: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colour = modeColour(mode)
    val border by animateColorAsState(
        if (selected) colour else Color.White.copy(alpha = 0.07f), tween(250), label = "tileBorder",
    )
    val wash by animateFloatAsState(if (selected) 0.30f else 0.07f, tween(300), label = "tileWash")
    val shape = MaterialTheme.shapes.large
    Column(
        modifier
            .heightIn(min = 120.dp)
            .clip(shape)
            .background(Bpm.Panel)
            // Light from the top left corner in the mode's own colour: a glow
            // on the chosen one, a hint on the rest so they stay told apart.
            .background(
                Brush.linearGradient(
                    listOf(lerp(Bpm.Panel, colour, wash), Bpm.Panel),
                    start = Offset.Zero,
                    end = Offset(420f, 520f),
                )
            )
            .border(if (selected) 1.5.dp else 1.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        OneLine(mode.label, MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold), color = Bpm.Text)
        OneLine(
            "${mode.minMusicBpm.toInt()} to ${mode.maxMusicBpm.toInt()} bpm",
            MaterialTheme.typography.labelLarge,
            color = colour,
        )
        OneLine(
            if (ready > 0) "$ready tracks" else "No tracks yet",
            MaterialTheme.typography.labelMedium,
            color = if (ready > 0) Bpm.Muted else Bpm.Caution,
        )
        Spacer(Modifier.weight(1f))
        TempoBand(mode.minMusicBpm, mode.maxMusicBpm, colour)
    }
}

/** Three or so quiet numbers in one strip, each with a one word label. */
@Composable
fun FactStrip(facts: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    val shape = MaterialTheme.shapes.large
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(shape)
            .background(Bpm.Panel)
            .border(1.dp, Bpm.Line, shape),
    ) {
        facts.forEachIndexed { i, (value, label) ->
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(Bpm.Line))
            Column(
                Modifier.weight(1f).padding(vertical = 10.dp, horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                OneLine(value, MaterialTheme.typography.headlineSmall, color = Bpm.Text)
                OneLine(label, MaterialTheme.typography.labelSmall, color = Bpm.Muted)
            }
        }
    }
}

/** The watch sends at least every four seconds while it is measuring. */
private const val LIVE_WINDOW_MS = 12_000L

/**
 * The watch's current reading, or null when it is not streaming. The source
 * replays its last sample, which may be an hour old, so only a recent one
 * counts, and it expires if no more arrive.
 */
@Composable
fun rememberLiveHr(): Double? {
    val source = App.components.wearSource
    var hr by remember { mutableStateOf<Double?>(null) }
    var at by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        source.samples().collect {
            // The watch says outright when it has lost the pulse. Show "--"
            // at once, rather than the last number for another twelve seconds.
            if (com.bpmusic.core.Protocol.isNoPulse(it.bpm)) {
                hr = null
                at = 0L
                return@collect
            }
            if (System.currentTimeMillis() - it.epochMillis < LIVE_WINDOW_MS) {
                hr = it.bpm
                at = it.epochMillis
            }
        }
    }
    LaunchedEffect(at) {
        if (at == 0L) return@LaunchedEffect
        delay(LIVE_WINDOW_MS)
        hr = null
    }
    return hr
}

/** Live pulse in the top bar: enough to see the watch is talking, no more. */
@Composable
fun LivePill(hr: Double?) {
    Row(
        Modifier
            .clip(CircleShape)
            .background(Bpm.Panel)
            .border(1.dp, Bpm.Line, CircleShape)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BeatDot(hr, size = 8)
        Spacer(Modifier.width(8.dp))
        OneLine(
            if (hr != null) "${hr.toInt()} bpm" else "No watch",
            MaterialTheme.typography.labelLarge,
            color = if (hr != null) Bpm.Text else Bpm.Muted,
        )
    }
}

/**
 * The track's own tempo, and whether it is being used at half or double time
 * or stretched.
 */
fun trackTempoLabel(choice: TrackChoice): String {
    val trackBpm = choice.track.bpm ?: return "Tempo unknown"
    val ratio = choice.effectiveBpm / (trackBpm * choice.speed)
    val feel = when {
        ratio < 0.75 -> ", half time"
        ratio > 1.5 -> ", double time"
        else -> ""
    }
    val stretch = if (kotlin.math.abs(choice.speed - 1.0) < 0.005) {
        ""
    } else {
        ", at ${"%.2f".format(choice.speed)}x"
    }
    return "Track is ${trackBpm.toInt()} bpm$feel$stretch"
}

/** A progress line for long background jobs. Indeterminate when total is unknown. */
@Composable
fun JobProgress(label: String, fraction: Float?) {
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Bpm.Text)
        Gap(8)
        if (fraction == null) {
            androidx.compose.material3.LinearProgressIndicator(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                color = Bpm.Tempo,
                trackColor = Bpm.Line,
            )
        } else {
            androidx.compose.material3.LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                color = Bpm.Tempo,
                trackColor = Bpm.Line,
            )
        }
    }
}
