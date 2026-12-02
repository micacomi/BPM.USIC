package com.bpmusic.core

import kotlinx.serialization.Serializable

/**
 * Everything the controller needs to know about the person. Stored on-device
 * only. Heart rate is special-category personal data under GDPR / ZZPL, so it
 * never leaves the phone in this design.
 */
@Serializable
data class UserProfile(
    val age: Int = 30,
    /** Measured during onboarding, 3 minutes sitting still. */
    val restingHrBpm: Double = 65.0,
    /** Optional: if the user knows their real tested max, it beats the estimate. */
    val measuredMaxHrBpm: Double? = null,
    val screening: HealthScreening = HealthScreening(),
    val genrePreferences: Map<String, List<String>> = emptyMap(),
    val onboardingComplete: Boolean = false,
    /** Optional. Only used to estimate calories in the session summary. */
    val weightKg: Double? = null,
) {
    /**
     * Tanaka et al. (2001). Meaningfully more accurate across ages than the
     * folk formula 220 - age, which underestimates for older adults.
     */
    val estimatedMaxHrBpm: Double
        get() = measuredMaxHrBpm ?: (208.0 - 0.7 * age)

    val heartRateReserve: Double
        get() = (estimatedMaxHrBpm - restingHrBpm).coerceAtLeast(1.0)

    fun genresFor(mode: SessionMode): List<String> =
        genrePreferences[mode.name]?.takeIf { it.isNotEmpty() } ?: mode.defaultGenres
}

/**
 * PAR-Q+ style pre-participation screen. If ANY answer is true the app runs in
 * restricted mode: lower intensity ceiling, no LEAD modes, persistent advice to
 * talk to a doctor.
 */
@Serializable
data class HealthScreening(
    val diagnosedHeartCondition: Boolean = false,
    val chestPainWithActivity: Boolean = false,
    val dizzinessOrFainting: Boolean = false,
    val bloodPressureOrHeartMedication: Boolean = false,
    val pacemakerOrIcd: Boolean = false,
    val pregnant: Boolean = false,
    val otherReasonNotToExercise: Boolean = false,
    val acknowledgedDisclaimer: Boolean = false,
) {
    val anyFlag: Boolean
        get() = diagnosedHeartCondition || chestPainWithActivity || dizzinessOrFainting ||
            bloodPressureOrHeartMedication || pacemakerOrIcd || pregnant || otherReasonNotToExercise

    /** A pacemaker/ICD means the PPG number may not reflect paced rhythm at all. */
    val blockAdaptiveMode: Boolean
        get() = pacemakerOrIcd
}
