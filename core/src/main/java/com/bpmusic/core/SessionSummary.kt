package com.bpmusic.core

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@Serializable
data class PlayedTrack(
    val title: String,
    val artist: String,
    /** The tempo it was played at, after half or double time. */
    val bpm: Double?,
    /** Seconds into the session when it started. */
    val atSec: Int,
)

/** What a finished session amounts to, for the screen after Stop. */
@Serializable
data class SessionSummary(
    val mode: SessionMode,
    val startedAtMillis: Long,
    val durationSec: Int,
    val avgHr: Int?,
    val maxHr: Int?,
    /**
     * Seconds in each zone, by share of maximum heart rate: 50-60, 60-70,
     * 70-80, 80-90 and 90 percent up. The five zones most watches use.
     */
    val zoneSeconds: List<Int>,
    /** Seconds under 50 percent of maximum: resting, or not moving. */
    val restSeconds: Int,
    /** Null without a weight in the profile, which the estimate needs. */
    val calories: Int?,
    val tracks: List<PlayedTrack>,
    val likes: Int,
    val skips: Int,
)

/**
 * Collects a session as it happens and turns it into a [SessionSummary].
 *
 * Heart rate is integrated over time rather than averaged per sample, so a
 * stretch where readings came in quickly does not count for more than one
 * where they came slowly.
 */
class SessionRecorder(
    private val profile: UserProfile,
    private val mode: SessionMode,
    private val startedAtMillis: Long,
) {
    private var hrSeconds = 0.0
    private var hrWeighted = 0.0
    private var maxHr = 0.0
    private val zones = DoubleArray(5)
    private var rest = 0.0
    private var kcal = 0.0
    private val tracks = mutableListOf<PlayedTrack>()
    private var likes = 0
    private var skips = 0

    @Synchronized
    fun heartSample(hr: Double, dtSec: Double) {
        if (hr <= 0 || dtSec <= 0) return
        hrSeconds += dtSec
        hrWeighted += hr * dtSec
        if (hr > maxHr) maxHr = hr
        val share = hr / profile.estimatedMaxHrBpm
        when {
            share < 0.5 -> rest += dtSec
            share >= 0.9 -> zones[4] += dtSec
            else -> zones[((share - 0.5) * 10).toInt().coerceIn(0, 3)] += dtSec
        }
        profile.weightKg?.let { kcal += kcalPerMinute(hr, it) * dtSec / 60.0 }
    }

    @Synchronized
    fun trackStarted(track: Track, playedBpm: Double?, atMillis: Long) {
        tracks += PlayedTrack(
            title = track.title,
            artist = track.artist,
            bpm = playedBpm,
            atSec = ((atMillis - startedAtMillis) / 1000).toInt().coerceAtLeast(0),
        )
    }

    @Synchronized fun liked() { likes++ }
    @Synchronized fun skipped() { skips++ }

    @Synchronized
    fun finish(endedAtMillis: Long) = SessionSummary(
        mode = mode,
        startedAtMillis = startedAtMillis,
        durationSec = ((endedAtMillis - startedAtMillis) / 1000).toInt().coerceAtLeast(0),
        avgHr = if (hrSeconds > 0) (hrWeighted / hrSeconds).roundToInt() else null,
        maxHr = if (maxHr > 0) maxHr.roundToInt() else null,
        zoneSeconds = zones.map { it.roundToInt() },
        restSeconds = rest.roundToInt(),
        calories = if (profile.weightKg != null) kcal.roundToInt() else null,
        tracks = tracks.toList(),
        likes = likes,
        skips = skips,
    )

    /**
     * Keytel et al. (2005), energy expenditure from heart rate, in kcal per
     * minute. The paper gives separate equations for men and women; the
     * profile does not ask, so this is the mean of the two. An estimate,
     * shown as one, and floored at zero, since at a resting pulse the
     * equations go negative.
     */
    private fun kcalPerMinute(hr: Double, weightKg: Double): Double {
        val age = profile.age.toDouble()
        val male = -55.0969 + 0.6309 * hr + 0.1988 * weightKg + 0.2017 * age
        val female = -20.4022 + 0.4472 * hr - 0.1263 * weightKg + 0.074 * age
        return ((male + female) / 2 / KJ_PER_KCAL).coerceAtLeast(0.0)
    }

    private companion object {
        const val KJ_PER_KCAL = 4.184
    }
}
