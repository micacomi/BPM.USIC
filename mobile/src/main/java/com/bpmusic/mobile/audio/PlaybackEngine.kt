package com.bpmusic.mobile.audio

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.bpmusic.core.TrackChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Two ExoPlayer instances so we can crossfade between tracks instead of cutting.
 *
 * Tempo: PlaybackParameters(speed, pitch = 1.0). ExoPlayer routes this through
 * Sonic, which time-stretches while preserving pitch. It sounds clean roughly
 * within 0.85x..1.20x, which is exactly why TrackSelector refuses to hand us
 * anything outside that range. If you want a wider window later, SoundTouch
 * (LGPL) or Rubber Band (GPL or commercial) via the NDK are the options.
 */
class PlaybackEngine(
    private val context: Context,
    private val scope: CoroutineScope,
) : MusicBackend {
    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private fun newPlayer() = ExoPlayer.Builder(context)
        .setLooper(Looper.getMainLooper())
        .build()
        .apply {
            setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            // ExoPlayer's own lock while it plays, as its docs ask for any
            // playback that should survive the screen going off. The session
            // service holds one too; this one also covers the player itself.
            setWakeMode(C.WAKE_MODE_LOCAL)
            volume = 0f
        }

    private var playerA = newPlayer()
    private var playerB = newPlayer()
    private var activeIsA = true

    private val active: ExoPlayer get() = if (activeIsA) playerA else playerB
    private val idle: ExoPlayer get() = if (activeIsA) playerB else playerA

    private val _nowPlaying = MutableStateFlow<TrackChoice?>(null)
    override val nowPlaying: StateFlow<TrackChoice?> = _nowPlaying

    private val _speed = MutableStateFlow(1.0)
    val speed: StateFlow<Double> = _speed

    override var masterVolume: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            active.volume = field
        }

    /** Seconds into the current track, adjusted for playback speed. */
    override val positionSec: Double
        get() = active.currentPosition / 1000.0

    val isPlaying: Boolean get() = active.isPlaying

    override fun play(choice: TrackChoice, crossfadeMs: Long) {
        val first = _nowPlaying.value == null
        val next = idle
        next.setMediaItem(MediaItem.fromUri(Uri.parse(choice.track.uri)))
        next.setPlaybackParameters(PlaybackParameters(choice.speed.toFloat(), 1.0f))
        next.repeatMode = Player.REPEAT_MODE_OFF
        next.volume = 0f
        next.prepare()
        next.play()

        _nowPlaying.value = choice
        _speed.value = choice.speed

        if (first) {
            scope.launch { fade(next, from = 0f, to = masterVolume, durationMs = 800) }
            activeIsA = !activeIsA
            return
        }

        val previous = active
        activeIsA = !activeIsA
        scope.launch {
            crossfade(previous, next, crossfadeMs)
            previous.stop()
            previous.clearMediaItems()
        }
    }

    /**
     * Apply a new musical tempo to whatever is playing. Call this ONLY on a bar
     * boundary. Changing playback rate mid-bar is audible as a wobble, and the
     * whole illusion depends on the listener not noticing the mechanism.
     *
     * Returns false if the requested tempo is outside what this track can do
     * cleanly, which is the caller's signal to pick a different track.
     */
    override fun applyTempo(targetBpm: Double): Boolean {
        val choice = _nowPlaying.value ?: return false
        val trackBpm = choice.effectiveBpm / choice.speed
        val newSpeed = targetBpm / trackBpm
        if (newSpeed !in MIN_SPEED..MAX_SPEED) return false
        if (abs(newSpeed - _speed.value) < 0.002) return true

        active.setPlaybackParameters(PlaybackParameters(newSpeed.toFloat(), 1.0f))
        _speed.value = newSpeed
        _nowPlaying.value = choice.copy(speed = newSpeed, effectiveBpm = targetBpm)
        return true
    }

    /** True when the track is close enough to the end that we should queue the next. */
    override fun nearingEnd(): Boolean {
        val thresholdMs = DEFAULT_CROSSFADE_MS + 1500
        val duration = active.duration
        if (duration == C.TIME_UNSET) return false
        return duration - active.currentPosition <= thresholdMs
    }

    override fun pause() { active.pause() }

    override fun resume() { active.play() }

    override fun stop() {
        playerA.stop(); playerB.stop()
        _nowPlaying.value = null
    }

    override fun release() {
        playerA.release()
        playerB.release()
    }

    private suspend fun crossfade(out: ExoPlayer, into: ExoPlayer, durationMs: Long) {
        val steps = (durationMs / FADE_STEP_MS).toInt().coerceAtLeast(1)
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            // Equal-power curve. A linear fade dips in the middle and you hear it.
            out.volume = masterVolume * kotlin.math.cos(t * Math.PI.toFloat() / 2f)
            into.volume = masterVolume * kotlin.math.sin(t * Math.PI.toFloat() / 2f)
            delay(FADE_STEP_MS)
        }
        out.volume = 0f
        into.volume = masterVolume
    }

    private suspend fun fade(player: ExoPlayer, from: Float, to: Float, durationMs: Long) {
        val steps = (durationMs / FADE_STEP_MS).toInt().coerceAtLeast(1)
        for (i in 0..steps) {
            player.volume = from + (to - from) * (i.toFloat() / steps)
            delay(FADE_STEP_MS)
        }
        player.volume = to
    }

    companion object {
        const val DEFAULT_CROSSFADE_MS = 4000L
        const val MIN_SPEED = 0.85
        const val MAX_SPEED = 1.20
        const val FADE_STEP_MS = 40L
    }
}
