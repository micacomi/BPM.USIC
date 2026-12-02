package com.bpmusic.mobile.session

import com.bpmusic.mobile.hr.HeartRateSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

data class BaselineProgress(
    val secondsElapsed: Int,
    val secondsTotal: Int,
    val currentHr: Double?,
    val result: Double? = null,
)

/**
 * Onboarding step: measure resting heart rate before the app is allowed to
 * personalise anything. Without a real RHR the Karvonen intensity is garbage
 * and every safety threshold is guesswork.
 *
 * The lowest sustained window wins rather than the mean: people fidget, and a
 * mean over three minutes of fidgeting reads high.
 */
class BaselineRecorder {

    fun record(
        source: HeartRateSource,
        durationSec: Int = DEFAULT_DURATION_SEC,
    ): Flow<BaselineProgress> = flow {
        val samples = mutableListOf<Double>()
        val start = System.currentTimeMillis()

        emit(BaselineProgress(0, durationSec, null))

        source.samples().collect { sample ->
            // The watch source replays its last reading. One from before this
            // measurement began has no business in a resting average.
            if (sample.epochMillis < start - 2000) return@collect
            val elapsed = ((System.currentTimeMillis() - start) / 1000).toInt()
            // "Pulse lost" from the watch is a 0, not a reading: show none.
            val bpm = sample.bpm.takeUnless { com.bpmusic.core.Protocol.isNoPulse(it) }
            if (bpm != null && bpm in 30.0..140.0) samples += bpm
            emit(BaselineProgress(elapsed, durationSec, bpm))

            if (elapsed >= durationSec) {
                val result = lowestSustained(samples)
                emit(BaselineProgress(durationSec, durationSec, sample.bpm, result))
                return@collect
            }
        }
    }

    /** Mean of the lowest 30 second window we saw. */
    private fun lowestSustained(samples: List<Double>): Double {
        if (samples.isEmpty()) return DEFAULT_RHR
        val window = 30.coerceAtMost(samples.size)
        var best = Double.MAX_VALUE
        for (i in 0..samples.size - window) {
            val mean = samples.subList(i, i + window).average()
            if (mean < best) best = mean
        }
        return if (best == Double.MAX_VALUE) samples.average() else best
    }

    companion object {
        const val DEFAULT_DURATION_SEC = 180
        const val DEFAULT_RHR = 65.0
    }
}
