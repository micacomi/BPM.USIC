package com.bpmusic.core.dsp

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Synthesises a kick and hat pattern at a known tempo and checks we recover it.
 * These cases are not decoration: 128, 150 and 174 BPM all failed as half or
 * third tempo on the first two versions of this estimator.
 */
class TempoEstimatorTest {

    private val sampleRate = 44100

    @Test
    fun `detects common tempos without octave errors`() {
        listOf(75.0, 90.0, 100.0, 118.0, 128.0, 140.0, 150.0, 174.0).forEach { trueBpm ->
            val estimate = TempoEstimator.estimate(clickTrack(trueBpm, 30), sampleRate)
            assertNotNull("no estimate for $trueBpm", estimate)
            assertTrue(
                "expected $trueBpm, got ${estimate!!.bpm}",
                abs(estimate.bpm - trueBpm) < 2.0,
            )
        }
    }

    @Test
    fun `tolerates sloppy human timing`() {
        val estimate = TempoEstimator.estimate(
            clickTrack(128.0, 30, jitterSec = 0.015), sampleRate
        )
        assertNotNull(estimate)
        assertTrue(abs(estimate!!.bpm - 128.0) < 3.0)
    }

    @Test
    fun `silence does not produce a confident answer`() {
        val estimate = TempoEstimator.estimate(FloatArray(sampleRate * 20), sampleRate)
        assertTrue(estimate == null || estimate.confidence < 0.3)
    }

    private fun clickTrack(bpm: Double, seconds: Int, jitterSec: Double = 0.0): FloatArray {
        val total = seconds * sampleRate
        val out = FloatArray(total)
        val beatSec = 60.0 / bpm
        val random = Random(7)
        var beat = 0
        while (true) {
            val jitter = if (jitterSec > 0) random.nextDouble(-jitterSec, jitterSec) else 0.0
            val start = ((beat * beatSec + jitter) * sampleRate).toInt()
            if (start >= total) break
            hit(out, start, freq = 60.0, amp = 0.9, decay = 40.0)
            hit(out, start + (beatSec / 2 * sampleRate).toInt(),
                freq = 7000.0, amp = 0.25, decay = 220.0)
            beat++
        }
        for (i in out.indices) out[i] += (random.nextFloat() - 0.5f) * 0.01f
        return out
    }

    private fun hit(buffer: FloatArray, start: Int, freq: Double, amp: Double, decay: Double) {
        if (start < 0) return
        val length = (sampleRate * 0.25).toInt()
        for (i in 0 until length) {
            val index = start + i
            if (index >= buffer.size) return
            val t = i.toDouble() / sampleRate
            buffer[index] += (amp * exp(-decay * t) * sin(2 * Math.PI * freq * t)).toFloat()
        }
    }
}
