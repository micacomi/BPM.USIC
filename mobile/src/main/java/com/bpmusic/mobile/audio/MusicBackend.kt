package com.bpmusic.mobile.audio

import com.bpmusic.core.TrackChoice
import kotlinx.coroutines.flow.StateFlow

/**
 * Whatever is actually making sound.
 *
 * Two implementations, and the difference between them is the whole story of
 * this app's streaming support. [PlaybackEngine] owns the audio, so it can
 * time-stretch a track to any tempo in range. The Spotify backend does not:
 * the SDK hands you play, pause and skip and nothing that changes playback
 * rate. So it reaches a target tempo the only way it can, by choosing a
 * different track.
 *
 * [applyTempo] is where that difference lives. Returning false means "I cannot
 * reach that tempo with what is playing", which the session engine already
 * knows how to handle: it picks another track. The local engine says false when
 * the stretch would sound bad. The Spotify backend says false as soon as the
 * target drifts away from the track's natural tempo, because it cannot stretch
 * at all.
 */
interface MusicBackend {

    val nowPlaying: StateFlow<TrackChoice?>

    /** Seconds into the current track. */
    val positionSec: Double

    /**
     * 0..1. The safety layer ducks this when heart rate is dangerous.
     * Spotify ignores it, because the SDK exposes no volume control.
     */
    var masterVolume: Float

    /**
     * Whether a playing track can be sped up or slowed down. When it cannot,
     * the session reaches a new tempo by replacing the track, and has to be
     * far more reluctant about doing so.
     */
    val stretches: Boolean get() = true

    /**
     * Get ready to make sound. Null on success, or a message for the user.
     *
     * Called by the session after it has stopped whatever ran before, which
     * is the point: an earlier design connected first and stopped second,
     * and the stop tore down the connection that had just been made.
     */
    suspend fun prepare(): String? = null

    /** Tracks that were tried this session and would not play. */
    val rejected: Set<String> get() = emptySet()

    /**
     * Non-null while the backend is deliberately leaving playback alone, for
     * example because the user paused from the Spotify app. The session makes
     * no decisions while this is set.
     */
    val held: String? get() = null

    /** Something is wrong that the user can do something about. */
    val problem: String? get() = null

    fun play(choice: TrackChoice, crossfadeMs: Long = 0L)

    /**
     * Hand the next track over early and let the backend transition on its own
     * terms, instead of cutting to it with [play].
     *
     * Returns false when the backend has nothing better to offer, which is the
     * caller's cue to fall back to [play]. The local engine returns false
     * because it already crossfades properly. Spotify returns true: queueing
     * is the only way to get a transition out of it, since a direct play call
     * is a hard cut.
     */
    fun queueNext(choice: TrackChoice): Boolean = false

    /** False means the caller should pick a different track. */
    fun applyTempo(targetBpm: Double): Boolean

    /** True when the track is close enough to the end to queue the next. */
    fun nearingEnd(): Boolean

    fun pause()

    /**
     * Pause on the app's own initiative, with a reason for the screen, such
     * as the watch coming off the wrist. [resume] carries on.
     */
    fun pauseBecause(reason: String) = pause()

    fun resume()

    fun stop()

    fun release()
}
