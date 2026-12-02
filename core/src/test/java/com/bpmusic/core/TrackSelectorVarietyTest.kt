package com.bpmusic.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A small library must not collapse into one song on a loop. */
class TrackSelectorVarietyTest {

    private fun track(id: String, bpm: Double) =
        Track(id = id, uri = "spotify:track:$id", title = id, artist = "x", durationMs = 180_000, bpm = bpm)

    private val library = listOf(track("exact", 130.0), track("near", 118.0), track("far", 96.0))

    @Test
    fun `without repeats a played track is not offered again`() {
        val selector = TrackSelector(minSpeed = 0.95, maxSpeed = 1.05)
        assertEquals("exact", selector.select(library, 130.0, emptyList(), allowRepeats = false)?.track?.id)
        assertNull(selector.select(library, 130.0, emptyList(), allowRepeats = false))
    }

    @Test
    fun `widening the window finds a different track before repeating`() {
        val selector = TrackSelector(minSpeed = 0.95, maxSpeed = 1.05)
        selector.select(library, 130.0, emptyList(), allowRepeats = false)
        val next = selector.select(library, 130.0, emptyList(), allowRepeats = false, speedRange = 0.5..2.0)
        assertEquals("near", next?.track?.id)
        val third = selector.select(library, 130.0, emptyList(), allowRepeats = false, speedRange = 0.5..2.0)
        assertEquals("far", third?.track?.id)
    }

    @Test
    fun `sessions do not all open with the same track`() {
        // From the phone: every Workout began with the one track at exactly
        // 118 BPM, because the best match always won. Twelve tracks sit
        // within a stream's window of 118 here; fresh sessions should not
        // keep landing on the same one.
        val near118 = (0 until 12).map { track("t$it", 113.0 + it) }
        val openers = (1..40).map { seed ->
            TrackSelector(minSpeed = 0.95, maxSpeed = 1.05, varietySlack = 0.05, random = kotlin.random.Random(seed))
                .select(near118, 118.0, emptyList(), allowRepeats = false)!!.track.id
        }
        assertTrue("only ${openers.toSet().size} different openers", openers.toSet().size >= 8)
    }

    @Test
    fun `variety never reaches past a clearly better match`() {
        // An exact match and one 10% off: the slack must not make them equal.
        val selector = TrackSelector(minSpeed = 0.85, maxSpeed = 1.20)
        repeat(20) {
            selector.reset()
            assertEquals("exact", selector.select(library, 130.0, emptyList())?.track?.id)
        }
    }

    @Test
    fun `repeats come back only when everything has been played`() {
        val selector = TrackSelector(minSpeed = 0.5, maxSpeed = 2.0)
        repeat(3) { assertNotNull(selector.select(library, 130.0, emptyList(), allowRepeats = false)) }
        assertNull(selector.select(library, 130.0, emptyList(), allowRepeats = false))
        assertEquals("exact", selector.select(library, 130.0, emptyList())?.track?.id)
    }
}
