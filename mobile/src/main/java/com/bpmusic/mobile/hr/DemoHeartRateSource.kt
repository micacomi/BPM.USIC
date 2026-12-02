package com.bpmusic.mobile.hr

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.delay
import kotlin.math.sin

/**
 * A heart rate you can drive by hand, for showing the app to a room.
 *
 * The simulator this replaces was removed because it was the default source
 * and quietly produced fake resting rates. This one is the opposite: it is
 * never selected by accident, lives behind its own screen, and exists so a
 * demo does not require the presenter to go for a run.
 *
 * Two ways to drive it. The slider sets a value directly, which is the honest
 * way to say "watch what happens when effort climbs" and then make it climb.
 * The sweep walks between a floor and a ceiling on a fixed cycle, for when you
 * want the thing to perform while you talk over it.
 */
class DemoHeartRateSource : HeartRateSource {

    override val id = "demo"
    override val displayName = "Demo"

    private val statusFlow = MutableStateFlow(SourceStatus.STREAMING)
    override fun status(): Flow<SourceStatus> = statusFlow

    override suspend fun isAvailable(): Boolean = true

    private val _bpm = MutableStateFlow(70.0)
    val bpm: StateFlow<Double> = _bpm

    private val _sweeping = MutableStateFlow(false)
    val sweeping: StateFlow<Boolean> = _sweeping

    /** Full cycle, floor to ceiling and back. */
    var sweepSeconds: Double = 90.0

    var floorBpm: Double = 65.0
    var ceilingBpm: Double = 165.0

    fun set(value: Double) {
        _sweeping.value = false
        _bpm.value = value
    }

    fun startSweep() {
        _sweeping.value = true
    }

    fun stopSweep() {
        _sweeping.value = false
    }

    /**
     * One sample a second, same rate the watch delivers, so the filter and the
     * controller behave exactly as they would on real hardware. A demo that
     * fed the controller faster would flatter it.
     */
    override fun samples(): Flow<HeartRateSample> = flow {
        var elapsed = 0.0
        while (true) {
            if (_sweeping.value) {
                // A sine rather than a sawtooth, so the turns at the top and
                // bottom are gradual and the tempo controller has something
                // realistic to track.
                val phase = 2.0 * Math.PI * elapsed / sweepSeconds
                val mid = (floorBpm + ceilingBpm) / 2.0
                val amplitude = (ceilingBpm - floorBpm) / 2.0
                _bpm.value = mid - amplitude * kotlin.math.cos(phase)
            }

            emit(
                HeartRateSample(
                    bpm = _bpm.value,
                    epochMillis = System.currentTimeMillis(),
                    accuracy = 3,
                )
            )

            delay(TICK_MS)
            elapsed += TICK_MS / 1000.0
        }
    }

    private companion object {
        const val TICK_MS = 1000L
    }
}
