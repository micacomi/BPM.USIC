package com.bpmusic.core

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ln
import kotlin.random.Random

@Serializable
data class Track(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    /** Detected at import time. Null until the analyser has run. */
    val bpm: Double? = null,
    /** Offset in seconds of the first detected downbeat, for beat-matched cuts. */
    val beatOffsetSec: Double? = null,
    /** Free-form tags from the file's genre field, lowercased. */
    val genres: List<String> = emptyList(),
    val analysisConfidence: Double = 0.0,
)

data class TrackChoice(
    val track: Track,
    /** Playback speed to apply, e.g. 1.04. Pitch is preserved by Sonic/ExoPlayer. */
    val speed: Double,
    val effectiveBpm: Double,
)

/**
 * Picks the track that reaches the target tempo with the LEAST time-stretching.
 *
 * This is the whole reason we index the library by BPM. ExoPlayer's pitch-
 * preserving stretch sounds clean roughly within 0.85x..1.20x and turns to mush
 * outside it, so we never stretch one track from 70 to 140. We find a track that
 * is already close and stretch only the residual.
 *
 * Beat trackers routinely report half or double the perceived tempo, so each
 * track is also considered at 0.5x and 2x its detected BPM.
 */
class TrackSelector(
    private val minSpeed: Double = 0.85,
    private val maxSpeed: Double = 1.20,
    private val recentMemory: Int = 12,
    /**
     * How much worse than the best a track may score and still be a candidate
     * for a random pick, in the same units as the score (about 1.0 = a 100%
     * stretch, so 0.03 is a 3% stretch).
     *
     * The best match alone made every session the same: a Workout starts at
     * 118 BPM, one track in the library was exactly 118, and it opened every
     * single workout. Tracks within a few percent of each other are, to a
     * listener, equally right, so the choice among them is random.
     */
    private val varietySlack: Double = 0.03,
    private val random: Random = Random.Default,
    /**
     * The listener's taste, in score units: negative favours a track,
     * positive avoids it. See [Taste.cost], which keeps it small enough that
     * it only ever decides between tracks that already fit the tempo.
     */
    private val tasteCost: (Track) -> Double = { 0.0 },
) {
    private val recentlyPlayed = ArrayDeque<String>()

    /**
     * @param allowRepeats when false, a track heard recently is never offered
     *   again and the answer is null instead. The caller can then widen the
     *   search before settling for a repeat, which is what stops a small
     *   library from playing its one perfect match on a loop.
     * @param speedRange overrides the stretch window for this one call.
     */
    fun select(
        library: List<Track>,
        targetBpm: Double,
        genres: List<String>,
        excludeCurrentId: String? = null,
        allowRepeats: Boolean = true,
        speedRange: ClosedFloatingPointRange<Double>? = null,
    ): TrackChoice? {
        val genreSet = genres.map { it.lowercase() }.toSet()
        val range = speedRange ?: minSpeed..maxSpeed

        var candidates = library.asSequence()
            .filter { it.bpm != null && it.bpm > 0 }
            .filter { it.id != excludeCurrentId }
            .filter { it.id !in recentlyPlayed }
            .mapNotNull { track -> bestChoiceFor(track, targetBpm, range) }
            .toList()

        if (candidates.isEmpty() && allowRepeats) {
            // Everything that fits was played recently. Offer those again,
            // oldest first in effect, because the memory is only forgotten
            // when a repeat is actually chosen.
            candidates = library.asSequence()
                .filter { it.bpm != null && it.bpm > 0 && it.id != excludeCurrentId }
                .mapNotNull { bestChoiceFor(it, targetBpm, range) }
                .toList()
            if (candidates.isNotEmpty()) recentlyPlayed.clear()
        }

        if (candidates.isEmpty()) return null

        // Genre is a filter first and a tiebreaker second. As a soft penalty
        // alone it loses to a very close tempo match, which is how a workout
        // ends up playing a ballad that happens to double to the right number.
        // Only when the requested genres have nothing to offer does everything
        // else come back into play.
        val pool = candidates
            .filter { it.track.genresMatch(genreSet) }
            .ifEmpty { candidates }

        val scored = pool.map { choice ->
            val stretchCost = abs(ln(choice.speed))
            val genreBonus = if (choice.track.genresMatch(genreSet)) 0.0 else GENRE_PENALTY
            val confidenceCost = (1.0 - choice.track.analysisConfidence) * CONFIDENCE_WEIGHT
            choice to stretchCost + genreBonus + confidenceCost + octaveCost(choice) + tasteCost(choice.track)
        }
        val bestScore = scored.minOfOrNull { it.second } ?: return null
        // Everything practically as good as the best, then one of those at
        // random. The penalties above are far larger than the slack, so a
        // genre miss or a doubled ballad never sneaks in through the shortlist.
        val shortlist = scored.filter { it.second <= bestScore + varietySlack }
        // Tempo decides who is on the shortlist; taste decides the odds
        // within it. An even draw ignored taste, since a liked song's small
        // bonus never moved it out of the crowd: a liked artist came up no
        // more often than chance. Weighted, it comes up several times as
        // often, a disliked one rarely, and with no taste data at all every
        // weight is one and the draw is as even as before.
        val weights = shortlist.map { kotlin.math.exp(-tasteCost(it.first.track) / TASTE_TEMPERATURE) }
        var ticket = random.nextDouble() * weights.sum()
        var best = shortlist.last().first
        for (i in shortlist.indices) {
            ticket -= weights[i]
            if (ticket <= 0) {
                best = shortlist[i].first
                break
            }
        }

        recentlyPlayed.addLast(best.track.id)
        while (recentlyPlayed.size > recentMemory) recentlyPlayed.removeFirst()
        return best
    }

    /**
     * What a half or double time reading costs.
     *
     * Reading a track at twice its tempo is legitimate, and it is what makes a
     * modest library usable across the whole range. But it is an
     * interpretation, not a measurement: a 64 BPM ballad technically "is" 128,
     * and it will still feel like a ballad at the gym. So a track that really
     * sits near the target always wins over one that only gets there by
     * doubling.
     */
    private fun octaveCost(choice: TrackChoice): Double {
        val base = choice.track.bpm ?: return 0.0
        val ratio = choice.effectiveBpm / (base * choice.speed)
        return if (ratio < 0.75 || ratio > 1.5) OCTAVE_PENALTY else 0.0
    }

    private fun bestChoiceFor(
        track: Track,
        targetBpm: Double,
        range: ClosedFloatingPointRange<Double>,
    ): TrackChoice? {
        val base = track.bpm ?: return null
        return listOf(base, base / 2.0, base * 2.0)
            .map { candidateBpm -> targetBpm / candidateBpm }
            .filter { it in range }
            .minByOrNull { abs(ln(it)) }
            ?.let { speed -> TrackChoice(track, speed, targetBpm) }
    }

    /**
     * Substring matching in both directions, because tag vocabularies do not
     * agree. Spotify calls things "hard techno" and "contemporary country",
     * while a mode asks for "techno" or "country". Exact set membership
     * matches neither, which quietly disables genre routing entirely and
     * leaves a workout picking whatever sits at the right tempo.
     */
    private fun Track.genresMatch(wanted: Set<String>): Boolean =
        genres.any { tag -> wanted.any { want -> tag.contains(want) || want.contains(tag) } }

    fun reset() = recentlyPlayed.clear()

    companion object {
        const val GENRE_PENALTY = 0.35
        const val OCTAVE_PENALTY = 0.30
        const val CONFIDENCE_WEIGHT = 0.15

        /**
         * How sharply taste shifts the odds. One like (cost about -0.02)
         * makes a track about seven times as likely as a neutral one.
         */
        const val TASTE_TEMPERATURE = 0.01
    }
}
