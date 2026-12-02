package com.bpmusic.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TasteTest {

    private fun track(id: String, artist: String, bpm: Double = 128.0, genres: List<String> = emptyList()) =
        Track(id = id, uri = "spotify:track:$id", title = id, artist = artist, durationMs = 200_000, bpm = bpm, genres = genres)

    @Test
    fun `a like favours other songs by the same artist`() {
        val taste = Taste()
        taste.record(TasteEvent.LIKE, track("a", "Daft Punk"))
        assertTrue(taste.cost(track("b", "Daft Punk")) < 0)
        assertEquals(0.0, taste.cost(track("c", "Someone Else")), 1e-9)
    }

    @Test
    fun `genres are learned too, more weakly than artists`() {
        val taste = Taste()
        taste.record(TasteEvent.LIKE, track("a", "X", genres = listOf("techno")))
        val sameArtist = taste.cost(track("b", "X"))
        val sameGenre = taste.cost(track("c", "Y", genres = listOf("techno")))
        assertTrue(sameGenre < 0)
        assertTrue(sameArtist < sameGenre)
    }

    @Test
    fun `early skips and bans push an artist down`() {
        val taste = Taste()
        taste.record(TasteEvent.EARLY_SKIP, track("a", "Loud Band"))
        assertTrue(taste.cost(track("b", "Loud Band")) > 0)
        taste.record(TasteEvent.BAN, track("a", "Loud Band"))
        assertTrue(taste.isBanned("a"))
        assertFalse(taste.isBanned("b"))
    }

    @Test
    fun `taste is bounded so it never outweighs tempo`() {
        val taste = Taste()
        repeat(50) { taste.record(TasteEvent.LIKE, track("a", "Fave")) }
        repeat(50) { taste.record(TasteEvent.BAN, track("z", "Hated")) }
        assertEquals(-Taste.MAX_PREFERENCE, taste.cost(track("a", "Fave")), 1e-9)
        assertEquals(Taste.MAX_AVOIDANCE, taste.cost(track("y", "Hated")), 1e-9)
    }

    @Test
    fun `reset forgets everything, for erasure`() {
        val taste = Taste()
        taste.record(TasteEvent.LIKE, track("a", "Daft Punk", genres = listOf("house")))
        taste.record(TasteEvent.BAN, track("b", "Loud Band"))
        taste.reset()
        assertEquals(TasteData(), taste.data)
        assertFalse(taste.isBanned("b"))
    }

    @Test
    fun `unlike takes the like back`() {
        val taste = Taste()
        val song = track("a", "Daft Punk")
        taste.record(TasteEvent.LIKE, song)
        taste.unlike(song)
        assertFalse(taste.isLiked("a"))
        assertEquals(0.0, taste.cost(track("b", "Daft Punk")), 1e-9)
    }

    @Test
    fun `the selector prefers liked artists among tracks that fit equally well`() {
        // Ten tracks within a stream's tempo window. One artist is liked: it
        // should open far more sessions than its one in ten share.
        val library = (0 until 10).map { track("t$it", if (it == 3) "Fave" else "Other $it", bpm = 126.0 + it * 0.4) }
        val taste = Taste().apply { record(TasteEvent.LIKE, track("x", "Fave")) }
        val picks = (1..200).map { seed ->
            TrackSelector(0.95, 1.05, varietySlack = 0.05, random = Random(seed), tasteCost = taste::cost)
                .select(library, 128.0, emptyList(), allowRepeats = false)!!.track.id
        }
        val share = picks.count { it == "t3" } / 200.0
        assertTrue("liked artist picked $share of the time", share > 0.2)
    }

    @Test
    fun `taste never picks a liked song at the wrong tempo`() {
        val library = listOf(track("fave", "Fave", bpm = 100.0), track("fit", "Other", bpm = 128.0))
        val taste = Taste().apply { repeat(20) { record(TasteEvent.LIKE, track("x", "Fave")) } }
        repeat(20) { seed ->
            val pick = TrackSelector(random = Random(seed), tasteCost = taste::cost)
                .select(library, 128.0, emptyList())
            assertEquals("fit", pick?.track?.id)
        }
    }
}
