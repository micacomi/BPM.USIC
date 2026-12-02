package com.bpmusic.core

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

data class TempoConfig(
    /** Ignore target changes smaller than this. Stops audible hunting. */
    val deadbandBpm: Double = 3.0,
    /** Max musical BPM change per second. The thing that makes ramps feel smooth. */
    val maxSlewBpmPerSec: Double = 2.0,
    /** LEAD modes descend at this rate regardless of HR. Default: 1 BPM per 30s. */
    val leadDescentBpmPerSec: Double = 1.0 / 30.0,
    /** Slew is multiplied by this during a safety cooldown: come down faster than you went up. */
    val cooldownSlewMultiplier: Double = 2.5,
    /** How much faster a LEAD mode bails out when safety trips. */
    val leadSafetyMultiplier: Double = 6.0,
    /** Interval mode: seconds of work, then seconds of rest, repeated. */
    val intervalWorkSec: Double = 60.0,
    val intervalRestSec: Double = 60.0,
    /**
     * Interval mode changes tempo fast on purpose: at the normal two BPM a
     * second, the 65 BPM swing would take half of each one minute interval.
     */
    val intervalSlewBpmPerSec: Double = 8.0,
)

/** Where an interval session is: working or resting, and for how much longer. */
data class IntervalPhase(val working: Boolean, val secondsLeft: Double, val round: Int)

data class TempoState(
    val musicBpm: Double,
    val targetBpm: Double,
    val intensity: Double,
    val safety: SafetyState,
    val secondsAboveCeiling: Double,
    /** Interval mode only. */
    val interval: IntervalPhase? = null,
)

/**
 * Turns a filtered heart rate into a musical tempo, smoothly and safely.
 *
 * Pipeline per tick:
 *   HR -> Karvonen intensity -> safety governor -> target BPM (mode window)
 *      -> deadband -> slew limit -> committed BPM
 *
 * The caller should only APPLY the resulting BPM on a bar boundary (see
 * [shouldCommit]); changing playback rate mid-bar is audible as a wobble.
 */
class TempoController(
    private val profile: UserProfile,
    private var mode: SessionMode,
    private val config: TempoConfig = TempoConfig(),
) {
    private val safety = SafetyPolicy(profile)

    private var musicBpm: Double = mode.minMusicBpm
    private var targetBpm: Double = mode.minMusicBpm
    private var secondsAboveCeiling: Double = 0.0
    private var firstTick = true

    /** LEAD modes integrate their own descending target. See [leadTarget]. */
    private var leadAnchor: Double? = null

    val safetyPolicy: SafetyPolicy get() = safety

    fun setMode(newMode: SessionMode) {
        mode = newMode
        firstTick = true
        leadAnchor = null
        intervalElapsed = 0.0
        targetBpm = targetBpm.coerceIn(newMode.minMusicBpm, newMode.maxMusicBpm)
    }

    /**
     * @param hrBpm filtered heart rate
     * @param dtSec seconds since the previous call
     * @param cadenceSpm steps per minute from the watch, for Run mode. Null
     *   when there is no fresh reading.
     */
    fun update(hrBpm: Double, dtSec: Double, cadenceSpm: Double? = null): TempoState {
        val intensity = safety.intensityOf(hrBpm)

        secondsAboveCeiling = if (intensity > safety.intensityCeiling) {
            secondsAboveCeiling + dtSec
        } else {
            (secondsAboveCeiling - dtSec * 2.0).coerceAtLeast(0.0)
        }

        val state = safety.state(hrBpm, secondsAboveCeiling)
        val governed = safety.governedIntensity(hrBpm, state)

        when (mode.strategy) {
            SessionMode.Strategy.FOLLOW -> {
                val desired = followTarget(governed)
                // Deadband: only move the target if the change is worth hearing.
                if (firstTick || abs(desired - targetBpm) > config.deadbandBpm) {
                    targetBpm = desired
                }
            }
            SessionMode.Strategy.LEAD -> {
                // No deadband here. The whole point of a LEAD mode is a drift
                // slower than the deadband would ever let through; applying one
                // would silently freeze the descent.
                targetBpm = leadTarget(hrBpm, dtSec, state)
            }
            SessionMode.Strategy.INTERVAL -> {
                intervalElapsed += dtSec
                val phase = intervalPhase()
                // Safety outranks the timer: over the ceiling, it is a rest
                // interval whatever the clock says.
                targetBpm = if (phase.working && state == SafetyState.OK) mode.maxMusicBpm else mode.minMusicBpm
            }
            SessionMode.Strategy.CADENCE -> {
                // One beat per step while running. Standing or walking slowly
                // there is no stride worth matching, so the heart leads, as
                // in Workout. And safety caps it: over the ceiling the music
                // never runs ahead of what the heart says.
                val stride = cadenceSpm?.takeIf { it >= MIN_RUNNING_CADENCE }
                    ?.coerceIn(mode.minMusicBpm, mode.maxMusicBpm)
                val byHeart = followTarget(governed)
                val desired = when {
                    stride == null -> byHeart
                    state != SafetyState.OK -> minOf(stride, byHeart)
                    else -> stride
                }
                if (firstTick || abs(desired - targetBpm) > config.deadbandBpm) targetBpm = desired
            }
        }

        if (firstTick) {
            // Start where the body already is instead of ramping in from the
            // bottom of the mode window for the first half minute.
            musicBpm = targetBpm
            firstTick = false
        } else {
            // Slew limit: this is what turns 100 -> 80 -> 70 -> 120 into a glide
            // instead of a jump cut.
            val multiplier = if (state == SafetyState.COOLING_DOWN || state == SafetyState.HARD_STOP) {
                config.cooldownSlewMultiplier
            } else {
                1.0
            }
            val slew = if (mode.strategy == SessionMode.Strategy.INTERVAL) {
                config.intervalSlewBpmPerSec
            } else {
                config.maxSlewBpmPerSec
            }
            val budget = slew * multiplier * dtSec
            val delta = targetBpm - musicBpm
            musicBpm += sign(delta) * min(abs(delta), budget)
        }

        return TempoState(
            musicBpm = musicBpm,
            targetBpm = targetBpm,
            intensity = intensity,
            safety = state,
            secondsAboveCeiling = secondsAboveCeiling,
            interval = if (mode.strategy == SessionMode.Strategy.INTERVAL) intervalPhase() else null,
        )
    }

    /** Seconds since an interval session began. */
    private var intervalElapsed = 0.0

    private fun intervalPhase(): IntervalPhase {
        val cycle = config.intervalWorkSec + config.intervalRestSec
        val into = intervalElapsed % cycle
        val working = into < config.intervalWorkSec
        val left = if (working) config.intervalWorkSec - into else cycle - into
        return IntervalPhase(working, left, (intervalElapsed / cycle).toInt() + 1)
    }

    private fun followTarget(intensity: Double): Double {
        val span = mode.maxMusicBpm - mode.minMusicBpm
        val normalized = (intensity / safety.intensityCeiling).coerceIn(0.0, 1.0)
        return mode.minMusicBpm + normalized * span
    }

    /**
     * LEAD (sleep, wind-down). We do not chase the heart, we walk in front of
     * it: anchor near where they are so the first track does not feel jarring,
     * then descend at a fixed slow rate and let entrainment pull the heart rate
     * along. Safety can still interrupt and accelerate the descent.
     */
    private fun leadTarget(hrBpm: Double, dtSec: Double, state: SafetyState): Double {
        val anchor = leadAnchor
        if (anchor == null) {
            val start = hrBpm.coerceIn(mode.minMusicBpm, mode.maxMusicBpm)
            leadAnchor = start
            return start
        }
        val rate = if (state == SafetyState.OK) {
            config.leadDescentBpmPerSec
        } else {
            config.leadDescentBpmPerSec * config.leadSafetyMultiplier
        }
        val next = (anchor - rate * dtSec).coerceAtLeast(mode.minMusicBpm)
        leadAnchor = next
        return next
    }

    /**
     * Apply tempo changes on bar boundaries only.
     *
     * @param positionSec position in the current track, in real seconds
     * @param currentBpm the tempo the track is currently sounding at
     */
    fun shouldCommit(positionSec: Double, currentBpm: Double, beatsPerBar: Int = 4): Boolean {
        if (currentBpm <= 0) return true
        val barSec = beatsPerBar * 60.0 / currentBpm
        return (positionSec % barSec) < COMMIT_WINDOW_SEC
    }

    companion object {
        const val COMMIT_WINDOW_SEC = 0.12

        /** Below this many steps a minute it is walking, not a stride to run to. */
        const val MIN_RUNNING_CADENCE = 120.0
    }
}
