package com.bpmusic.wear

import android.content.Context
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.CircularProgressIndicator
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.ProgressIndicatorColors
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.EdgeContentLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture

/**
 * The tile: heart rate, effort and the music tempo, one swipe from the clock.
 *
 * A tile is not Compose. The layout is built as a data structure, handed to
 * the system, and rendered by another process, which is why none of the app's
 * UI can be reused here and why the colours are repeated as raw values.
 *
 * It also cannot stream. It shows a snapshot and is redrawn when something
 * asks, so [requestUpdate] is called from the heart rate service as readings
 * change.
 *
 * Two states, because they answer different questions:
 *  - idle: what is this, and how do I start. One button.
 *  - running: how hard am I working and what is the music doing. The ring is
 *    effort and changes colour when the safety controller steps in, the big
 *    number is the heart, the small one is the music.
 */
class BpmTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest,
    ): ListenableFuture<TileBuilders.Tile> {
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            // The system caches tiles. Without this it would show the same
            // numbers until something explicitly refreshed it.
            .setFreshnessIntervalMillis(FRESHNESS_MS)
            .setTileTimeline(
                TimelineBuilders.Timeline.fromLayoutElement(
                    layout(this, requestParams.deviceConfiguration)
                )
            )
            .build()
        return immediate(tile)
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> =
        // No images, so nothing to declare. The version still has to match
        // what the tile claims or the renderer refuses it.
        immediate(
            ResourceBuilders.Resources.Builder()
                .setVersion(RESOURCES_VERSION)
                .build()
        )

    private fun layout(
        context: Context,
        device: DeviceParameters,
    ): LayoutElementBuilders.LayoutElement {
        val state = HeartRateService.State
        return if (state.running.value) {
            runningLayout(context, device, state)
        } else {
            idleLayout(context, device)
        }
    }

    private fun idleLayout(context: Context, device: DeviceParameters): LayoutElementBuilders.LayoutElement {
        val start = launch(context, MainActivity.ACTION_START)

        val content = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(wordmark(context))
            .addContent(text(context, "Follows your pulse", Typography.TYPOGRAPHY_CAPTION2, MUTED))
            .addContent(spacer(10f))
            .addContent(
                // Play green, the same Start as the phone and the app.
                CompactChip.Builder(context, "Start", start, device)
                    .setChipColors(ChipColors(argb(TEMPO), argb(ON_TEMPO)))
                    .build()
            )
            .build()

        return EdgeContentLayout.Builder(device)
            .setEdgeContent(ring(IDLE_SWEEP, LINE))
            .setContent(content)
            .build()
            .let { clickableWhole(it, start) }
    }

    private fun runningLayout(
        context: Context,
        device: DeviceParameters,
        state: HeartRateService.State,
    ): LayoutElementBuilders.LayoutElement {
        val bpm = state.lastBpm.value
        val musicBpm = state.musicBpm.value
        val effort = state.intensity.value.coerceIn(0.0, 1.0).toFloat()
        val title = state.trackTitle.value
        val mode = state.mode.value
        val safety = state.safety.value

        // The ring keeps its meaning (effort) and only its colour reports the
        // safety controller, so a glance tells you both without reading.
        val ringColour = when (safety) {
            "HARD_STOP" -> STOP
            "ABOVE_CEILING", "COOLING_DOWN" -> CAUTION
            else -> PULSE
        }

        val musicLine = when {
            safety == "HARD_STOP" -> "Stop and rest"
            safety == "COOLING_DOWN" -> "Easing off"
            musicBpm != null && musicBpm > 0 -> "${musicBpm.toInt()} music"
            else -> "Finding tempo"
        }

        val content = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(
                text(
                    context,
                    bpm?.toInt()?.toString() ?: "--",
                    Typography.TYPOGRAPHY_DISPLAY1,
                    INK_TEXT,
                )
            )
            .addContent(text(context, "heart bpm", Typography.TYPOGRAPHY_CAPTION3, ringColour))
            .addContent(spacer(4f))
            .addContent(
                text(
                    context,
                    musicLine,
                    Typography.TYPOGRAPHY_CAPTION1,
                    if (safety == "OK") TEMPO else ringColour,
                )
            )
            .build()

        val open = launch(context, null)
        return EdgeContentLayout.Builder(device)
            .setEdgeContent(ring(MIN_SWEEP + (1f - MIN_SWEEP) * effort, ringColour))
            .setPrimaryLabelTextContent(
                text(context, mode.ifEmpty { "Session" }, Typography.TYPOGRAPHY_CAPTION3, ringColour)
            )
            .setContent(content)
            .setSecondaryLabelTextContent(
                text(
                    context,
                    title.ifEmpty { "${(effort * 100).toInt()}% effort" }.take(TITLE_CHARS),
                    Typography.TYPOGRAPHY_CAPTION3,
                    MUTED,
                )
            )
            .build()
            .let { clickableWhole(it, open) }
    }

    // ---- building blocks ---------------------------------------------------

    private fun ring(progress: Float, colour: Int) =
        CircularProgressIndicator.Builder()
            .setProgress(progress.coerceIn(0f, 1f))
            .setStrokeWidth(dp(RING_DP))
            .setCircularProgressIndicatorColors(ProgressIndicatorColors(argb(colour), argb(LINE)))
            .build()

    private fun text(context: Context, value: String, typography: Int, colour: Int, lines: Int = 1) =
        Text.Builder(context, value)
            .setTypography(typography)
            .setColor(argb(colour))
            .setMaxLines(lines)
            .build()

    /** BPM:USIC with the colon in the heart colour, as on the phone and the watch. */
    private fun wordmark(context: Context): LayoutElementBuilders.LayoutElement {
        fun part(value: String, colour: Int) = LayoutElementBuilders.SpanText.Builder()
            .setText(value)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(androidx.wear.protolayout.DimensionBuilders.sp(24f))
                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                    .setColor(argb(colour))
                    .build()
            )
            .build()
        return LayoutElementBuilders.Spannable.Builder()
            .addSpan(part("BPM", INK_TEXT))
            .addSpan(part(":", PULSE))
            .addSpan(part("USIC", INK_TEXT))
            .build()
    }

    private fun spacer(heightDp: Float) =
        LayoutElementBuilders.Spacer.Builder().setHeight(dp(heightDp)).build()

    /**
     * Opens the watch app. With [action] set the app also starts the heart
     * rate service on arrival, which is what makes Start on the tile one tap
     * rather than two.
     */
    private fun launch(context: Context, action: String?): ModifiersBuilders.Clickable {
        val activity = ActionBuilders.AndroidActivity.Builder()
            .setPackageName(context.packageName)
            .setClassName(MainActivity::class.java.name)
        if (action != null) {
            activity.addKeyToExtraMapping(
                MainActivity.EXTRA_ACTION,
                ActionBuilders.AndroidStringExtra.Builder().setValue(action).build(),
            )
        }
        return ModifiersBuilders.Clickable.Builder()
            .setId(action ?: "open")
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(activity.build())
                    .build()
            )
            .build()
    }

    /**
     * On a watch the whole face is the target, not only the button.
     *
     * The explicit size is not optional. A box sizes itself to its content by
     * default, the layout inside asks to fill its parent, and a tile renderer
     * faced with that circle gives up and draws nothing at all. The first
     * version of this tile was blank for exactly that reason.
     */
    private fun clickableWhole(
        layout: LayoutElementBuilders.LayoutElement,
        clickable: ModifiersBuilders.Clickable,
    ): LayoutElementBuilders.LayoutElement =
        LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(clickable)
                    .build()
            )
            .addContent(layout)
            .build()

    private fun <T> immediate(value: T): ListenableFuture<T> =
        CallbackToFutureAdapter.getFuture { completer ->
            completer.set(value)
            "bpmusic-tile"
        }

    companion object {
        private const val RESOURCES_VERSION = "4"

        /** Roughly how often the system may redraw us on its own. */
        private const val FRESHNESS_MS = 20_000L

        private const val MIN_SWEEP = 0.06f
        private const val IDLE_SWEEP = 0f
        private const val RING_DP = 7f
        private const val TITLE_CHARS = 18

        // The app's palette, Wada's combination 340, repeated because a tile
        // cannot read the theme.
        private const val INK_TEXT = 0xFFF3F1EA.toInt()
        private const val MUTED = 0xFFB6BFC1.toInt()
        private const val LINE = 0xFF2B3033.toInt()
        private const val PULSE = 0xFFF15A30.toInt()
        private const val TEMPO = 0xFF00B49B.toInt()
        private const val ON_TEMPO = 0xFF00140F.toInt()
        private const val CAUTION = 0xFFFFDD00.toInt()
        private const val STOP = 0xFFE31F26.toInt()

        /** Ask the system to redraw the tile now, after a reading changes. */
        fun requestUpdate(context: Context) {
            runCatching {
                TileService.getUpdater(context).requestUpdate(BpmTileService::class.java)
            }
        }
    }
}
