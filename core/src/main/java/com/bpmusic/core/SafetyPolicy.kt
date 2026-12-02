package com.bpmusic.core

import kotlin.math.max

/**
 * The guard rail between "music reacts to your body" and "music pushes your
 * body somewhere it shouldn't go".
 *
 * The failure mode this exists to prevent: faster music makes people work
 * harder, working harder raises HR, higher HR makes the music faster. That is a
 * positive feedback loop with a human heart inside it. So the controller gets a
 * hard intensity ceiling and, above it, actively drives the tempo DOWN.
 */
class SafetyPolicy(
    private val profile: UserProfile,
) {
    /** Fraction of heart rate reserve we will never deliberately exceed. */
    val intensityCeiling: Double =
        if (profile.screening.anyFlag) RESTRICTED_CEILING else NORMAL_CEILING

    /** Absolute BPM at which we stop the session outright and tell the user. */
    val hardStopHrBpm: Double =
        profile.restingHrBpm + profile.heartRateReserve * HARD_STOP_FRACTION

    val adaptiveModeAllowed: Boolean = !profile.screening.blockAdaptiveMode

    /** Karvonen: where this heart rate sits in the person's own reserve, 0..1. */
    fun intensityOf(hrBpm: Double): Double =
        ((hrBpm - profile.restingHrBpm) / profile.heartRateReserve).coerceIn(0.0, 1.5)

    fun state(hrBpm: Double, secondsAboveCeiling: Double): SafetyState = when {
        hrBpm >= hardStopHrBpm -> SafetyState.HARD_STOP
        secondsAboveCeiling >= COOLDOWN_AFTER_SECONDS -> SafetyState.COOLING_DOWN
        intensityOf(hrBpm) > intensityCeiling -> SafetyState.ABOVE_CEILING
        else -> SafetyState.OK
    }

    /**
     * Intensity the tempo mapping is actually allowed to use. Above the ceiling
     * we do not just clamp, we push back down, so the music stops rewarding the
     * user for going higher.
     */
    fun governedIntensity(hrBpm: Double, state: SafetyState): Double {
        val raw = intensityOf(hrBpm)
        return when (state) {
            SafetyState.OK -> raw.coerceIn(0.0, intensityCeiling)
            SafetyState.ABOVE_CEILING -> intensityCeiling
            SafetyState.COOLING_DOWN -> max(0.0, intensityCeiling - COOLDOWN_PUSHBACK)
            SafetyState.HARD_STOP -> 0.0
        }
    }

    companion object {
        const val NORMAL_CEILING = 0.85
        const val RESTRICTED_CEILING = 0.60
        const val HARD_STOP_FRACTION = 0.95
        const val COOLDOWN_AFTER_SECONDS = 20.0
        const val COOLDOWN_PUSHBACK = 0.20
    }
}

enum class SafetyState { OK, ABOVE_CEILING, COOLING_DOWN, HARD_STOP }
