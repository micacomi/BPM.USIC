package com.bpmusic.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TempoControllerTest {

    private val profile = UserProfile(age = 25, restingHrBpm = 60.0)

    /** The user's own example: 100 -> 80 -> 70 -> 120 must glide, never jump. */
    @Test
    fun `tempo never changes faster than the slew limit`() {
        val c = TempoController(profile, SessionMode.WORKOUT)
        val hrSequence = List(30) { 100.0 } + List(30) { 80.0 } +
            List(30) { 70.0 } + List(60) { 120.0 }

        var previous: Double? = null
        var maxJump = 0.0
        hrSequence.forEach { hr ->
            val state = c.update(hr, dtSec = 1.0)
            previous?.let { maxJump = maxOf(maxJump, abs(state.musicBpm - it)) }
            previous = state.musicBpm
        }
        // 1s tick, 2 BPM/s budget, x2.5 if cooling down. Never cooling here.
        assertTrue("jumped $maxJump BPM in one second", maxJump <= 2.0001)
    }

    @Test
    fun `tempo stays inside the mode window`() {
        val c = TempoController(profile, SessionMode.WORKOUT)
        repeat(300) {
            val state = c.update(hrBpm = 205.0, dtSec = 1.0)
            assertTrue(state.musicBpm <= SessionMode.WORKOUT.maxMusicBpm + 0.001)
            assertTrue(state.musicBpm >= SessionMode.WORKOUT.minMusicBpm - 0.001)
        }
    }

    @Test
    fun `sustained high intensity triggers cooldown and pushes tempo down`() {
        val c = TempoController(profile, SessionMode.WORKOUT)
        // Ceiling is 0.85 of reserve. Reserve = 190.5 - 60 = 130.5, so 0.85 -> ~171 bpm.
        var last = c.update(180.0, 1.0)
        repeat(60) { last = c.update(180.0, 1.0) }
        assertEquals(SafetyState.COOLING_DOWN, last.safety)

        val cooled = last.musicBpm
        val peakAllowed = SessionMode.WORKOUT.maxMusicBpm
        assertTrue("cooldown did not reduce tempo: $cooled", cooled < peakAllowed)
    }

    @Test
    fun `screened users get a lower ceiling`() {
        val flagged = profile.copy(
            screening = HealthScreening(diagnosedHeartCondition = true)
        )
        assertEquals(SafetyPolicy.RESTRICTED_CEILING, SafetyPolicy(flagged).intensityCeiling, 0.0001)
        assertEquals(SafetyPolicy.NORMAL_CEILING, SafetyPolicy(profile).intensityCeiling, 0.0001)
    }

    @Test
    fun `sleep mode descends regardless of heart rate`() {
        val c = TempoController(
            profile, SessionMode.SLEEP,
            TempoConfig(leadDescentBpmPerSec = 0.5)
        )
        val first = c.update(78.0, 1.0)
        var last = first
        repeat(200) { last = c.update(78.0, 1.0) }
        assertTrue("did not descend: ${first.musicBpm} -> ${last.musicBpm}",
            last.musicBpm < first.musicBpm)
    }
}

class IntervalModeTest {

    private val profile = UserProfile(age = 30, restingHrBpm = 60.0)

    @Test
    fun `work and rest alternate every minute regardless of heart rate`() {
        val c = TempoController(profile, SessionMode.INTERVAL)
        var t = 0.0
        fun runTo(sec: Double): TempoState {
            var last: TempoState? = null
            while (t < sec) { last = c.update(100.0, 0.2); t += 0.2 }
            return last!!
        }
        val work = runTo(30.0)
        assertTrue(work.interval!!.working)
        assertEquals(SessionMode.INTERVAL.maxMusicBpm, work.musicBpm, 0.5)

        val rest = runTo(100.0)
        assertFalse(rest.interval!!.working)
        assertEquals(SessionMode.INTERVAL.minMusicBpm, rest.musicBpm, 0.5)

        val nextWork = runTo(150.0)
        assertTrue(nextWork.interval!!.working)
        assertEquals(2, nextWork.interval!!.round)
    }

    @Test
    fun `the tempo swing lands within a few seconds, not half the interval`() {
        val c = TempoController(profile, SessionMode.INTERVAL)
        var t = 0.0
        while (t < 60.0) { c.update(100.0, 0.2); t += 0.2 }
        // Rest has just begun. Ten seconds later the music should be there.
        var state: TempoState? = null
        while (t < 70.0) { state = c.update(100.0, 0.2); t += 0.2 }
        assertEquals(SessionMode.INTERVAL.minMusicBpm, state!!.musicBpm, 0.5)
    }

    @Test
    fun `over the safety ceiling it rests even during a work interval`() {
        val c = TempoController(profile, SessionMode.INTERVAL)
        var state: TempoState? = null
        // A minute well over the ceiling, inside the first work interval.
        repeat(250) { state = c.update(185.0, 0.2) }
        assertTrue(state!!.interval!!.working)
        assertTrue(state!!.targetBpm < SessionMode.INTERVAL.maxMusicBpm)
    }
}

class CadenceModeTest {

    private val profile = UserProfile(age = 30, restingHrBpm = 60.0)

    @Test
    fun `the music matches the runner's stride`() {
        val c = TempoController(profile, SessionMode.RUN)
        var s: TempoState? = null
        repeat(200) { s = c.update(140.0, 0.2, cadenceSpm = 172.0) }
        assertEquals(172.0, s!!.musicBpm, 0.5)
    }

    @Test
    fun `walking falls back to following the heart`() {
        val walking = TempoController(profile, SessionMode.RUN)
        val noStride = TempoController(profile, SessionMode.RUN)
        var s: TempoState? = null
        var byHeart: TempoState? = null
        repeat(200) {
            s = walking.update(100.0, 0.2, cadenceSpm = 95.0)
            byHeart = noStride.update(100.0, 0.2, cadenceSpm = null)
        }
        // A walking 95 is ignored: the tempo is exactly what the heart gives.
        assertEquals(byHeart!!.musicBpm, s!!.musicBpm, 0.01)
        assertTrue(s!!.musicBpm >= SessionMode.RUN.minMusicBpm)
    }

    @Test
    fun `over the safety ceiling the stride does not push the music up`() {
        val c = TempoController(profile, SessionMode.RUN)
        var s: TempoState? = null
        repeat(400) { s = c.update(185.0, 0.2, cadenceSpm = 185.0) }
        assertTrue(s!!.musicBpm < 185.0)
    }
}

class TrackSelectorTest {

    private fun track(id: String, bpm: Double, genre: String = "techno") = Track(
        id = id, uri = "file://$id", title = id, artist = "x",
        durationMs = 200_000, bpm = bpm, genres = listOf(genre),
        analysisConfidence = 0.9,
    )

    @Test
    fun `picks the track needing the least stretch`() {
        val library = listOf(track("a", 128.0), track("b", 150.0), track("c", 90.0))
        val choice = TrackSelector().select(library, targetBpm = 148.0, genres = listOf("techno"))
        assertEquals("b", choice!!.track.id)
        assertTrue(abs(choice.speed - 148.0 / 150.0) < 0.001)
    }

    @Test
    fun `never returns a speed outside the clean stretch range`() {
        val library = listOf(track("a", 128.0), track("b", 150.0))
        repeat(60) { i ->
            val target = 60.0 + i * 2.0
            val choice = TrackSelector().select(library, target, listOf("techno"))
            choice?.let { assertTrue("speed ${it.speed}", it.speed in 0.85..1.20) }
        }
    }

    @Test
    fun `considers half and double time`() {
        // A 70 BPM target from a 140 BPM track: half-time reading is 70, speed 1.0.
        val choice = TrackSelector().select(listOf(track("a", 140.0)), 70.0, listOf("techno"))
        assertEquals(1.0, choice!!.speed, 0.001)
    }
}

class HeartRateFilterTest {
    @Test
    fun `single spike does not move the output much`() {
        val f = HeartRateFilter()
        repeat(10) { f.push(120.0) }
        val before = f.value!!
        f.push(200.0)
        assertTrue(abs(f.value!! - before) < 2.0)
    }

    @Test
    fun `implausible readings are rejected`() {
        val f = HeartRateFilter()
        repeat(10) { f.push(120.0) }
        val before = f.value!!
        f.push(0.0)
        assertEquals(before, f.value!!, 0.0001)
    }
}
