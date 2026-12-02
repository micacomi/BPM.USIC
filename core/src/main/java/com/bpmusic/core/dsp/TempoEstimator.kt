package com.bpmusic.core.dsp

import kotlin.math.abs
import kotlin.math.ln

data class TempoEstimate(
    val bpm: Double,
    /** Seconds from the start of the analysed buffer to the first beat. */
    val beatOffsetSec: Double,
    /** How far the winning tempo beat the runners-up, 0..1. */
    val confidence: Double,
)

/**
 * Pure DSP: mono float PCM in, tempo out. No Android dependency on purpose, so
 * it can be tested on a synthetic click track instead of guessing.
 *
 * Pipeline: spectral flux onset envelope -> autocorrelation with harmonic
 * summing -> beat phase.
 *
 * Harmonic summing is the part that matters. A plain autocorrelation peak picks
 * the strongest periodicity, which for a lot of music is the half or double
 * tempo, and you end up with a library full of 85 BPM tracks that are really
 * 170. Summing the score at 2x and 3x the lag biases the answer toward the true
 * pulse.
 */
object TempoEstimator {

    const val FRAME = 1024
    const val HOP = 512
    private const val MIN_BPM = 55.0
    private const val MAX_BPM = 210.0
    private const val SUBHARMONIC_2 = 0.9
    private const val SUBHARMONIC_3 = 0.5

    fun estimate(samples: FloatArray, sampleRate: Int): TempoEstimate? {
        val envelope = onsetEnvelope(samples)
        if (envelope.size < 64) return null
        return fromEnvelope(envelope, sampleRate.toDouble() / HOP)
    }

    /**
     * Half-wave rectified spectral flux on a log-magnitude spectrogram. Log
     * compression is what stops loud sections from drowning out quiet ones.
     */
    fun onsetEnvelope(samples: FloatArray): DoubleArray {
        val window = Fft.hann(FRAME)
        val frames = (samples.size - FRAME) / HOP
        if (frames < 8) return DoubleArray(0)

        val envelope = DoubleArray(frames)
        var previous: FloatArray? = null
        val frameBuf = FloatArray(FRAME)

        for (i in 0 until frames) {
            System.arraycopy(samples, i * HOP, frameBuf, 0, FRAME)
            val magnitude = Fft.magnitudes(frameBuf, window)
            for (k in magnitude.indices) {
                magnitude[k] = ln(1.0 + 1000.0 * magnitude[k]).toFloat()
            }
            previous?.let { prev ->
                var flux = 0.0
                for (k in magnitude.indices) {
                    val d = magnitude[k] - prev[k]
                    if (d > 0) flux += d
                }
                envelope[i] = flux
            }
            previous = magnitude
        }
        return normalize(envelope)
    }

    /** Subtract a local mean so slow loudness changes do not look like onsets. */
    private fun normalize(envelope: DoubleArray): DoubleArray {
        if (envelope.isEmpty()) return envelope
        val radius = 16
        val out = DoubleArray(envelope.size)
        for (i in envelope.indices) {
            var sum = 0.0
            var count = 0
            val lo = (i - radius).coerceAtLeast(0)
            val hi = (i + radius).coerceAtMost(envelope.size - 1)
            for (j in lo..hi) { sum += envelope[j]; count++ }
            out[i] = (envelope[i] - sum / count).coerceAtLeast(0.0)
        }
        val peak = out.maxOrNull() ?: return out
        if (peak > 0) for (i in out.indices) out[i] /= peak
        return out
    }

    fun fromEnvelope(envelope: DoubleArray, envRate: Double): TempoEstimate? {
        val minLag = (60.0 / MAX_BPM * envRate).toInt().coerceAtLeast(2)
        val maxLag = (60.0 / MIN_BPM * envRate).toInt().coerceAtMost(envelope.size / 2)
        if (maxLag <= minLag) return null

        // Widen the onset peaks before correlating. Without this the whole
        // estimator is at the mercy of bin quantisation: a true period of 34.45
        // frames correlates badly at integer lag 34 but beautifully at lag 69,
        // where the rounding error happens to be smaller, so the detector
        // confidently reports half tempo. Smoothing makes a half-frame
        // misalignment cost almost nothing.
        val smoothed = smooth(envelope)

        // Biased autocorrelation: divide by the full length, not the overlap.
        // The resulting taper suppresses long lags, which is exactly the bias we
        // want, because long lags are slow tempos and slow tempos are where
        // octave errors live.
        val acf = DoubleArray(maxLag + 1)
        val n = smoothed.size.toDouble()
        for (lag in 1..maxLag) {
            var sum = 0.0
            for (i in lag until smoothed.size) sum += smoothed[i] * smoothed[i - lag]
            acf[lag] = sum / n
        }

        val scores = DoubleArray(maxLag + 1)
        for (lag in minLag..maxLag) {
            // Subharmonic penalty. If a candidate is really the half or third
            // of the true tempo, the ACF will ALSO peak at half and a third of
            // this lag. A genuine fundamental has nothing there.
            //
            // This replaces the more obvious "sum the harmonics" approach, which
            // sounds right and is wrong: rewarding energy at 2x and 3x the lag
            // rewards slow candidates, because every multiple of a slow lag is
            // also a multiple of the fast one. It reported 128 BPM tracks as 64.
            var penalty = 0.0
            if (lag / 2 >= 1) penalty += SUBHARMONIC_2 * acf[lag / 2]
            if (lag / 3 >= 1) penalty += SUBHARMONIC_3 * acf[lag / 3]

            scores[lag] = (acf[lag] - penalty) * tempoPrior(60.0 * envRate / lag)
        }

        val bestLag = (minLag..maxLag).maxByOrNull { scores[it] } ?: return null
        if (scores[bestLag] <= 0.0) return null

        val positive = (minLag..maxLag).map { scores[it].coerceAtLeast(0.0) }
        val mean = positive.average()
        val confidence =
            if (mean > 0) ((scores[bestLag] / mean - 1.0) / 6.0).coerceIn(0.0, 1.0) else 0.0

        return TempoEstimate(
            bpm = 60.0 * envRate / parabolicRefine(scores, bestLag),
            beatOffsetSec = beatPhase(envelope, bestLag) / envRate,
            confidence = confidence,
        )
    }

    /** Gaussian-ish 5 tap smoothing, sigma about one envelope frame. */
    private fun smooth(envelope: DoubleArray): DoubleArray {
        val kernel = doubleArrayOf(0.06, 0.24, 0.40, 0.24, 0.06)
        val out = DoubleArray(envelope.size)
        for (i in envelope.indices) {
            var sum = 0.0
            for (k in kernel.indices) {
                val j = i + k - 2
                if (j in envelope.indices) sum += envelope[j] * kernel[k]
            }
            out[i] = sum
        }
        return out
    }

    /** Log-normal prior centred on 120 BPM. Standard in tempo estimation. */
    private fun tempoPrior(bpm: Double): Double {
        val z = ln(bpm / 120.0) / 0.9
        return Math.exp(-0.5 * z * z)
    }

    /** Sub-bin interpolation, otherwise tempo resolution is chunky at high BPM. */
    private fun parabolicRefine(scores: DoubleArray, lag: Int): Double {
        if (lag <= 0 || lag >= scores.size - 1) return lag.toDouble()
        val a = scores[lag - 1]
        val b = scores[lag]
        val c = scores[lag + 1]
        val denominator = a - 2 * b + c
        if (abs(denominator) < 1e-12) return lag.toDouble()
        return lag + 0.5 * (a - c) / denominator
    }

    /** Where in the cycle the beats fall, for beat-matched crossfades. */
    private fun beatPhase(envelope: DoubleArray, lag: Int): Double {
        var bestPhase = 0
        var bestSum = -1.0
        for (phase in 0 until lag) {
            var sum = 0.0
            var i = phase
            while (i < envelope.size) { sum += envelope[i]; i += lag }
            if (sum > bestSum) { bestSum = sum; bestPhase = phase }
        }
        return bestPhase.toDouble()
    }
}
