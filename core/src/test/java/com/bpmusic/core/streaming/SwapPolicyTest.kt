package com.bpmusic.core.streaming

import com.bpmusic.core.SafetyState
import com.bpmusic.core.SessionMode
import com.bpmusic.core.TempoController
import com.bpmusic.core.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

class SwapPolicyTest {

    @Test
    fun `a track near the target is left alone forever`() {
        val policy = SwapPolicy()
        policy.onTrackStarted(0.0)
        for (second in 0..600) {
            assertFalse(policy.shouldSwap(second.toDouble(), 128.0 + (second % 5), 126.0, SafetyState.OK))
        }
    }

    @Test
    fun `half time and double time count as a match`() {
        // This was the endless swap: a 70 BPM track chosen for a 140 target
        // was judged 70 BPM wrong, replaced, and its replacement likewise.
        val policy = SwapPolicy()
        policy.onTrackStarted(0.0)
        for (second in 0..300) {
            assertFalse(policy.shouldSwap(second.toDouble(), 140.0, 70.0, SafetyState.OK))
            assertFalse(policy.shouldSwap(second.toDouble(), 70.0, 141.0, SafetyState.OK))
        }
        assertEquals(1.0, SwapPolicy.octaveDistance(140.0, 70.5), 1e-9)
    }

    @Test
    fun `a brief excursion does not cut the track`() {
        val policy = SwapPolicy()
        policy.onTrackStarted(0.0)
        // Three seconds out of tolerance well after the dwell, then back in.
        assertFalse(policy.shouldSwap(100.0, 145.0, 128.0, SafetyState.OK))
        assertFalse(policy.shouldSwap(103.0, 145.0, 128.0, SafetyState.OK))
        assertFalse(policy.shouldSwap(104.0, 130.0, 128.0, SafetyState.OK))
        assertFalse(policy.shouldSwap(110.0, 145.0, 128.0, SafetyState.OK))
    }

    @Test
    fun `a track the selector accepted is not then judged wrong`() {
        // From a phone: 145 BPM chosen for a 154 target, within the
        // selector's 5 percent, and condemned by a tolerance of 8.
        val policy = SwapPolicy()
        policy.onTrackStarted(0.0)
        for (second in 0..600) {
            assertFalse(policy.shouldSwap(second.toDouble(), 154.0, 145.0, SafetyState.OK))
        }
    }

    @Test
    fun `a moderate mismatch waits for the track to end, with a backstop`() {
        // 12 BPM off is worth fixing, not worth a cut: the session queues a
        // better track near the end instead. Only a very long track is cut.
        val policy = SwapPolicy()
        policy.onTrackStarted(0.0)
        assertFalse(policy.shouldSwap(1.0, 140.0, 128.0, SafetyState.OK))
        assertFalse(policy.shouldSwap(26.0, 140.0, 128.0, SafetyState.OK))
        assertFalse(policy.shouldSwap(80.0, 140.0, 128.0, SafetyState.OK))
        assertTrue(policy.shouldSwap(91.0, 140.0, 128.0, SafetyState.OK))
    }

    @Test
    fun `a big mismatch is fixed sooner`() {
        val policy = SwapPolicy()
        policy.onTrackStarted(0.0)
        assertFalse(policy.shouldSwap(1.0, 160.0, 125.0, SafetyState.OK))
        assertFalse(policy.shouldSwap(11.0, 160.0, 125.0, SafetyState.OK))
        assertTrue(policy.shouldSwap(21.0, 160.0, 125.0, SafetyState.OK))
    }

    @Test
    fun `a rise in heart rate is one cut, not one per step of the ramp`() {
        // Seen on a phone: heart 70 to 140, and the music changed track at
        // 36 s and again at 46 s, because each pick chased the tempo while it
        // was still climbing. Picking for where the tempo is going, which is
        // what the session now does for streams, settles it in one.
        val profile = UserProfile(age = 25, restingHrBpm = 60.0)
        val controller = TempoController(profile, SessionMode.WORKOUT)
        val policy = SwapPolicy()
        val library = (100..180 step 2).map { it.toDouble() }

        var playing = 0.0
        val cuts = mutableListOf<Double>()
        var t = 0.0
        while (t < 120.0) {
            val hr = if (t < 10.0) 70.0 else 140.0
            val tempo = controller.update(hr, 0.2)
            if (playing == 0.0 || policy.shouldSwap(t, tempo.targetBpm, playing, tempo.safety)) {
                playing = library.minByOrNull { SwapPolicy.octaveDistance(tempo.targetBpm, it) }!!
                policy.onTrackStarted(t)
                cuts += t
            }
            t += 0.2
        }
        assertEquals("cuts at $cuts", 2, cuts.size)
    }

    @Test
    fun `safety slows the music down without waiting out the dwell`() {
        val policy = SwapPolicy()
        policy.onTrackStarted(0.0)
        assertFalse(policy.shouldSwap(1.0, 150.0, 170.0, SafetyState.COOLING_DOWN))
        assertTrue(policy.shouldSwap(7.0, 150.0, 170.0, SafetyState.COOLING_DOWN))
    }

    @Test
    fun `the demo sweep changes track at a rate a player can keep up with`() {
        // Heart rate swinging from rest to hard and back every 90 seconds is
        // the worst case this app has, and the one shown to an audience.
        // With no policy this produced a new track every bar.
        val profile = UserProfile(age = 25, restingHrBpm = 60.0)
        val controller = TempoController(profile, SessionMode.WORKOUT)
        val policy = SwapPolicy()
        val library = (100..180 step 4).map { it.toDouble() }

        var playing = 0.0
        val cuts = mutableListOf<Double>()
        var t = 0.0
        while (t < 360.0) {
            val hr = 115.0 - 50.0 * cos(2 * Math.PI * t / 90.0)
            val tempo = controller.update(hr, 0.2)
            if (playing == 0.0 || policy.shouldSwap(t, tempo.targetBpm, playing, tempo.safety)) {
                playing = library.minByOrNull { SwapPolicy.octaveDistance(tempo.targetBpm, it) }!!
                policy.onTrackStarted(t)
                cuts += t
            }
            t += 0.2
        }

        cuts.zipWithNext().forEach { (first, second) ->
            assertTrue("tracks ${second - first} s apart", second - first >= 6.0)
        }
        // Still following: a sweep this wide cannot be met by one track. But
        // no more often than every twenty seconds or so on average.
        assertTrue("${cuts.size} cuts in six minutes: $cuts", cuts.size in 4..18)
    }
}
