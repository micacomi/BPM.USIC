package com.bpmusic.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionSummaryTest {

    // Age 30: maximum 208 - 0.7 * 30 = 187.
    private val profile = UserProfile(age = 30, restingHrBpm = 60.0, weightKg = 75.0)

    @Test
    fun `average is weighted by time, not by number of readings`() {
        val r = SessionRecorder(profile, SessionMode.WORKOUT, 0)
        r.heartSample(100.0, 60.0)          // a minute at 100
        repeat(60) { r.heartSample(160.0, 1.0) } // a minute at 160, in many readings
        val s = r.finish(120_000)
        assertEquals(130, s.avgHr)
        assertEquals(160, s.maxHr)
        assertEquals(120, s.durationSec)
    }

    @Test
    fun `time lands in the right heart rate zones`() {
        val r = SessionRecorder(profile, SessionMode.WORKOUT, 0)
        r.heartSample(80.0, 10.0)   // 43% of 187: rest
        r.heartSample(120.0, 20.0)  // 64%: zone 2
        r.heartSample(160.0, 30.0)  // 86%: zone 4
        r.heartSample(180.0, 40.0)  // 96%: zone 5
        val s = r.finish(100_000)
        assertEquals(10, s.restSeconds)
        assertEquals(listOf(0, 20, 0, 30, 40), s.zoneSeconds)
    }

    @Test
    fun `calories need a weight and grow with effort`() {
        val noWeight = SessionRecorder(profile.copy(weightKg = null), SessionMode.WORKOUT, 0)
        noWeight.heartSample(150.0, 600.0)
        assertNull(noWeight.finish(600_000).calories)

        val easy = SessionRecorder(profile, SessionMode.WORKOUT, 0).apply { heartSample(110.0, 600.0) }
        val hard = SessionRecorder(profile, SessionMode.WORKOUT, 0).apply { heartSample(160.0, 600.0) }
        val easyKcal = easy.finish(600_000).calories!!
        val hardKcal = hard.finish(600_000).calories!!
        assertTrue("10 min hard: $hardKcal kcal", hardKcal in 80..200)
        assertTrue(hardKcal > easyKcal)
    }

    @Test
    fun `tracks are listed with when they started`() {
        val r = SessionRecorder(profile, SessionMode.WORKOUT, 1_000)
        val t = Track("1", "spotify:track:1", "Song", "Artist", 200_000, bpm = 128.0)
        r.trackStarted(t, 128.0, 31_000)
        r.liked()
        r.skipped()
        val s = r.finish(61_000)
        assertEquals(1, s.tracks.size)
        assertEquals(30, s.tracks[0].atSec)
        assertEquals(1, s.likes)
        assertEquals(1, s.skips)
    }
}
