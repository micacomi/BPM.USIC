package com.bpmusic.wear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.graphics.Brush
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import com.bpmusic.core.Protocol
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import androidx.compose.runtime.setValue

/** Phone-side safety state, as something worth reading on a wrist. */
private fun safetyLabel(safety: String): String? = when (safety) {
    "ABOVE_CEILING" -> "easing off"
    "COOLING_DOWN" -> "cool down"
    "HARD_STOP" -> "stop and rest"
    else -> null
}

class MainActivity : ComponentActivity() {

    /** Set when the tile's Start button opened us, so permissions can finish first. */
    private var startWhenAllowed = false

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val heartAllowed = result[heartPermission()] == true || hasHeartPermission()
            if (startWhenAllowed && heartAllowed) HeartRateService.start(this)
            startWhenAllowed = false
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Only on a fresh launch: a rotation or process restore must not
        // restart a session the user has since stopped.
        if (savedInstanceState == null) handleTileAction(intent)
        requestHeartRatePermission()
        setContent { BpmusicWatchTheme { WatchScreen() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleTileAction(intent)) requestHeartRatePermission()
    }

    /** True when the tile asked us to start. The start itself waits for permission. */
    private fun handleTileAction(intent: Intent?): Boolean {
        if (intent == null || intent.getStringExtra(EXTRA_ACTION) != ACTION_START) return false
        intent.removeExtra(EXTRA_ACTION)
        if (HeartRateService.State.running.value) return false
        startWhenAllowed = true
        return true
    }

    /**
     * Wear OS 6 (API 36) replaced BODY_SENSORS with the Health permission. Ask
     * for whichever one this watch actually understands.
     */
    private fun heartPermission(): String =
        if (Build.VERSION.SDK_INT >= 36) {
            "android.permission.health.READ_HEART_RATE"
        } else {
            Manifest.permission.BODY_SENSORS
        }

    private fun hasHeartPermission(): Boolean =
        checkSelfPermission(heartPermission()) == PackageManager.PERMISSION_GRANTED

    private fun requestHeartRatePermission() {
        val permissions = mutableListOf(heartPermission())
        if (Build.VERSION.SDK_INT >= 33) {
            permissions += Manifest.permission.POST_NOTIFICATIONS
        }
        // ExerciseClient refuses to start without this one.
        permissions += Manifest.permission.ACTIVITY_RECOGNITION
        requestPermissions.launch(permissions.toTypedArray())
    }

    companion object {
        const val EXTRA_ACTION = "com.bpmusic.wear.extra.ACTION"
        const val ACTION_START = "start"
    }
}

/**
 * One screen, two states, and every size on it is a fraction of the screen
 * width. A watch has no room for text to wrap and no two watches are the same
 * size, so nothing here is left to the system font setting: each line is cut
 * to fit and the layout is identical on a 40 and a 44 mm case.
 */
@Composable
private fun WatchScreen() {
    val context = LocalContext.current
    val bpm by HeartRateService.State.lastBpm.collectAsState()
    val status by HeartRateService.State.status.collectAsState()
    val running by HeartRateService.State.running.collectAsState()
    val musicBpm by HeartRateService.State.musicBpm.collectAsState()
    val intensity by HeartRateService.State.intensity.collectAsState()
    val safety by HeartRateService.State.safety.collectAsState()
    val mode by HeartRateService.State.mode.collectAsState()

    val warning = safetyLabel(safety)
    val music = musicBpm
    val accent = when (safety) {
        "HARD_STOP" -> WatchPalette.Stop
        "ABOVE_CEILING", "COOLING_DOWN" -> WatchPalette.Caution
        else -> WatchPalette.Pulse
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colors.background),
        contentAlignment = Alignment.Center,
    ) {
        val w = maxWidth
        PulseRing(bpm = if (running) bpm else null, effort = if (running) intensity else 0.0, colour = accent)

        Column(
            Modifier.width(w * 0.72f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (running) {
                Line(mode.ifEmpty { "Session" }, w * 0.055f, accent, BodyBold)
                Line(
                    bpm?.toInt()?.toString() ?: "--",
                    w * 0.33f,
                    MaterialTheme.colors.onBackground,
                    Display,
                    lineHeight = w * 0.30f,
                )
                Line("heart bpm", w * 0.05f, accent, BodySemi)
                WatchHeartbeat(bpm, accent, width = w * 0.46f, height = w * 0.075f)
                Line(
                    // Safety outranks everything else on a wrist: "stop and
                    // rest" matters more than the tempo when both are true.
                    when {
                        warning != null -> warning
                        music != null && music > 0 -> "${music.toInt()} music"
                        else -> "finding tempo"
                    },
                    w * 0.062f,
                    when {
                        warning != null -> accent
                        music != null && music > 0 -> MaterialTheme.colors.secondary
                        else -> MaterialTheme.colors.onSurfaceVariant
                    },
                    BodyBold,
                )
                Spacer(Modifier.height(w * 0.035f))
                // Like and skip either side of Stop: the same as the phone's
                // buttons, for when the phone is in a pocket.
                androidx.compose.foundation.layout.Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(w * 0.025f),
                ) {
                    WatchGlyphButton(Glyph.HEART, w * 0.15f, "Like") { sendAction(context, Protocol.ACTION_LIKE) }
                    WatchButton(
                        "Stop",
                        width = w * 0.30f,
                        height = w * 0.155f,
                        textSize = w * 0.06f,
                        fill = MaterialTheme.colors.surface,
                        content = MaterialTheme.colors.onSurface,
                    ) { HeartRateService.stop(context) }
                    WatchGlyphButton(Glyph.SKIP, w * 0.15f, "Skip") { sendAction(context, Protocol.ACTION_SKIP) }
                }
            } else {
                Wordmark(w * 0.115f)
                Line(status.ifEmpty { "Ready" }, w * 0.052f, MaterialTheme.colors.onSurfaceVariant, BodySemi)
                Spacer(Modifier.height(w * 0.06f))
                WatchButton(
                    "Start",
                    width = w * 0.50f,
                    height = w * 0.20f,
                    textSize = w * 0.075f,
                    fill = MaterialTheme.colors.primary,
                    content = MaterialTheme.colors.onPrimary,
                ) { HeartRateService.start(context) }
            }
        }
    }
}

private val Display = FontFamily(Font(R.font.display_extrabold, FontWeight.ExtraBold))
private val BodyBold = FontFamily(Font(R.font.body_bold, FontWeight.Bold))
private val BodySemi = FontFamily(Font(R.font.body_semibold, FontWeight.SemiBold))

/** A size in dp as text size, deliberately ignoring the system font scale. */
@Composable
private fun Dp.asText(): TextUnit = with(LocalDensity.current) { (value / fontScale).sp }

/** One line of text, never two. */
@Composable
private fun Line(text: String, size: Dp, colour: Color, family: FontFamily, lineHeight: Dp = size * 1.3f) {
    Text(
        text,
        fontSize = size.asText(),
        lineHeight = lineHeight.asText(),
        fontFamily = family,
        color = colour,
        textAlign = TextAlign.Center,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Wordmark(size: Dp) {
    Text(
        buildAnnotatedString {
            append("BPM")
            withStyle(SpanStyle(color = WatchPalette.Pulse)) { append(":") }
            append("USIC")
        },
        fontSize = size.asText(),
        fontFamily = Display,
        color = WatchPalette.Text,
        maxLines = 1,
        softWrap = false,
    )
}

private enum class Glyph { HEART, SKIP }

/**
 * A small round button with a drawn symbol. Drawn rather than an icon font
 * because the watch app carries no icon library, and two shapes do not
 * justify one. Flashes the music colour when pressed, since the result
 * happens on the phone and the wrist would otherwise get no feedback.
 */
@Composable
private fun WatchGlyphButton(glyph: Glyph, size: Dp, label: String, onClick: () -> Unit) {
    var flash by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(flash) {
        if (flash) {
            kotlinx.coroutines.delay(400)
            flash = false
        }
    }
    val tint = if (flash) WatchPalette.Tempo else WatchPalette.Text
    Box(
        Modifier
            .size(size.coerceAtLeast(36.dp))
            .clip(CircleShape)
            .background(WatchPalette.Panel)
            .clickable(onClickLabel = label) {
                flash = true
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.5f)) {
            val w = this.size.width
            val h = this.size.height
            when (glyph) {
                Glyph.HEART -> {
                    val path = Path().apply {
                        moveTo(w / 2, h * 0.92f)
                        cubicTo(w * -0.1f, h * 0.45f, w * 0.12f, h * -0.05f, w / 2, h * 0.28f)
                        cubicTo(w * 0.88f, h * -0.05f, w * 1.1f, h * 0.45f, w / 2, h * 0.92f)
                        close()
                    }
                    drawPath(path, if (flash) WatchPalette.Pulse else tint)
                }
                Glyph.SKIP -> {
                    val path = Path().apply {
                        moveTo(w * 0.1f, h * 0.12f)
                        lineTo(w * 0.72f, h / 2)
                        lineTo(w * 0.1f, h * 0.88f)
                        close()
                    }
                    drawPath(path, tint)
                    drawRect(tint, Offset(w * 0.76f, h * 0.12f), Size(w * 0.14f, h * 0.76f))
                }
            }
        }
    }
}

/** Tells the phone what was pressed. Fire and forget: the phone does the work. */
private fun sendAction(context: android.content.Context, action: String) {
    // The application context: a press can outlive the screen it came from.
    val app = context.applicationContext
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
        android.util.Log.d("BPMusic", "button pressed: $action")
        runCatching {
            val nodes = Wearable.getNodeClient(app).connectedNodes.await()
            if (nodes.isEmpty()) android.util.Log.w("BPMusic", "no phone connected, $action not sent")
            nodes.forEach { node ->
                Wearable.getMessageClient(app)
                    .sendMessage(node.id, Protocol.PATH_ACTION, action.toByteArray())
                    .await()
                android.util.Log.d("BPMusic", "sent $action to ${node.displayName}")
            }
        }.onFailure { android.util.Log.e("BPMusic", "sending $action failed", it) }
    }
}

/** A pill sized for a thumb on a wrist. Never narrower than a touch target. */
@Composable
private fun WatchButton(
    label: String,
    width: Dp,
    height: Dp,
    textSize: Dp,
    fill: Color,
    content: Color,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(width, height.coerceAtLeast(32.dp))
            .clip(CircleShape)
            .background(fill)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Line(label, textSize, content, BodyBold)
    }
}

/**
 * A small heartbeat trace with a sweep running along it at the wearer's heart
 * rate, the same as on the phone's Home screen. One beat per width.
 */
@Composable
private fun WatchHeartbeat(bpm: Double?, colour: Color, width: Dp, height: Dp) {
    val beatMs = bpm?.let { (60_000.0 / it).toInt() }?.coerceIn(300, 2000) ?: 1000
    val transition = rememberInfiniteTransition(label = "ecg")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(beatMs, easing = LinearEasing)),
        label = "ecgSweep",
    )
    Canvas(Modifier.size(width, height)) {
        val w = size.width
        val h = size.height
        val mid = h * 0.6f
        val path = Path().apply {
            moveTo(0f, mid)
            fun p(fx: Float, dy: Float) = lineTo(w * fx, mid + h * dy)
            p(0.30f, 0f); p(0.36f, -0.12f); p(0.41f, 0f)
            p(0.46f, 0.10f); p(0.50f, -0.55f); p(0.54f, 0.25f); p(0.58f, 0f)
            p(0.68f, 0f); p(0.74f, -0.15f); p(0.80f, 0f); p(1f, 0f)
        }
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(path, colour.copy(alpha = 0.25f), style = stroke)
        if (bpm != null) {
            val head = sweep * w
            clipRect(left = head - w * 0.45f, right = head) { drawPath(path, colour, style = stroke) }
        }
    }
}

/**
 * The ring is effort, the same as on the phone and the tile. It breathes at
 * the wearer's actual heart rate, which is the one piece of motion on this
 * screen and the one that means something.
 */
@Composable
private fun PulseRing(bpm: Double?, effort: Double, colour: Color) {
    val periodMs = bpm
        ?.let { (60_000.0 / it).toInt() }
        ?.coerceIn(280, 2000)
        ?: 1600

    val transition = rememberInfiniteTransition(label = "pulse")
    val glow by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(periodMs / 2, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "glow",
    )
    val scale by transition.animateFloat(
        initialValue = 0.985f,
        targetValue = 1.015f,
        animationSpec = infiniteRepeatable(
            animation = tween(periodMs / 2, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "scale",
    )

    val track = WatchPalette.Line

    Canvas(
        Modifier
            .fillMaxSize()
            .padding(5.dp)
            .scale(if (bpm == null) 1f else scale)
    ) {
        val stroke = 7.dp.toPx()
        // Room inside the bezel for the glow to spread outwards.
        val inset = stroke / 2f + 5.dp.toPx()
        val side = size.minDimension - 2 * inset
        val radius = side / 2f
        val topLeft = Offset(inset, inset)
        val arcSize = Size(side, side)

        drawCircle(color = track, radius = radius, style = Stroke(width = stroke))
        // Idle, there is no effort to show. A dim stub of the heart colour
        // read as a stain rather than a reading, so the ring stays bare.
        if (bpm == null) return@Canvas
        // A floor of a few percent so the ring never looks switched off.
        val sweep = 360f * (0.06f + 0.94f * effort.coerceIn(0.0, 1.0).toFloat())
        // Plain and breathing: the arc's brightness pulses with the heart.
        drawArc(
            colour.copy(alpha = glow), -90f, sweep, false, topLeft, arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}
