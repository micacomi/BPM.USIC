package com.bpmusic.core.streaming

import com.bpmusic.core.SafetyState
import kotlin.math.abs

/**
 * When to replace a track that cannot be stretched.
 *
 * A local file follows the target tempo continuously, a little faster or
 * slower every bar. A stream cannot: the only way to change tempo is to stop
 * one track and start another, and that is a hard cut the listener always
 * hears. So the question is not "is this track still exactly right" but "is
 * it wrong enough, for long enough, to be worth interrupting".
 *
 * Without this, a heart rate that wanders by a few beats swaps the track
 * every few seconds, and a remote player that needs a second or two to start
 * each one never gets to play anything at all.
 *
 * Three ideas:
 *  - Tolerance. A track within a few BPM of the target is left alone.
 *  - Octaves. A 70 BPM track under a 140 BPM target is not 70 BPM wrong. It
 *    is felt at double time and is a match, so distance is measured to the
 *    nearest of half, same and double.
 *  - Dwell. Once a track has started it gets a minimum run before it can be
 *    cut, shorter when the mismatch is large, and shortest when the safety
 *    controller wants the tempo down, because that one is not about taste.
 *
 * A moderate mismatch is mostly left to the end of the track. The session
 * queues a better match about twelve seconds before the end, and that hand
 * over is a natural transition Spotify can crossfade, where a cut never is.
 * Its dwell is long so it is a backstop for a long track, not the usual path.
 * Cutting after 25 seconds, as an earlier version did, was heard as the app
 * fidgeting: on a real phone it changed track twice inside ten seconds.
 */
class SwapPolicy(
    /**
     * Wider than the selector's window on purpose. The selector accepts a
     * stream within 5 percent, about 8 BPM at 154, and on a phone it chose a
     * 145 BPM track for a 154 target that this policy, at 8, then judged
     * wrong. Picking a track and condemning it with two different rulers is
     * how a session ends up cutting every song it plays.
     */
    private val toleranceBpm: Double = 10.0,
    /** The mismatch has to last this long. Brief excursions do not count. */
    private val sustainSec: Double = 6.0,
    private val dwellSec: Double = 90.0,
    private val urgentDriftBpm: Double = 20.0,
    private val urgentDwellSec: Double = 20.0,
    private val safetyDwellSec: Double = 6.0,
) {
    private var startedAtSec = 0.0
    private var outSinceSec: Double? = null

    /** Call when a new track begins, however it began. */
    fun onTrackStarted(nowSec: Double) {
        startedAtSec = nowSec
        outSinceSec = null
    }

    /**
     * @param trackBpm the playing track's own tempo
     * @return true when the track should be replaced now
     */
    fun shouldSwap(nowSec: Double, targetBpm: Double, trackBpm: Double, safety: SafetyState): Boolean {
        if (trackBpm <= 0) return false
        val drift = octaveDistance(targetBpm, trackBpm)
        if (drift <= toleranceBpm) {
            outSinceSec = null
            return false
        }
        val since = outSinceSec ?: nowSec.also { outSinceSec = it }
        if (nowSec - since < sustainSec) return false

        val slowingForSafety = safety != SafetyState.OK && feltTempo(targetBpm, trackBpm) > targetBpm
        val dwell = when {
            slowingForSafety -> safetyDwellSec
            drift >= urgentDriftBpm -> urgentDwellSec
            else -> dwellSec
        }
        return nowSec - startedAtSec >= dwell
    }

    /** Whether the track counts as matching the target, with nothing more to do. */
    fun fits(targetBpm: Double, trackBpm: Double): Boolean =
        trackBpm > 0 && octaveDistance(targetBpm, trackBpm) <= toleranceBpm

    companion object {
        /** How far the target is from the track, at whichever octave is nearest. */
        fun octaveDistance(targetBpm: Double, trackBpm: Double): Double =
            abs(targetBpm - feltTempo(targetBpm, trackBpm))

        /** The track's tempo at half, same or double time, whichever sits nearest the target. */
        fun feltTempo(targetBpm: Double, trackBpm: Double): Double =
            listOf(trackBpm, trackBpm / 2.0, trackBpm * 2.0).minByOrNull { abs(targetBpm - it) } ?: trackBpm
    }
}
