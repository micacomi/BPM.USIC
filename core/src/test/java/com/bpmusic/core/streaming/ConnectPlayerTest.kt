package com.bpmusic.core.streaming

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player against a service that misbehaves. Each test is a failure that
 * happened on a real phone, replayed on a fake clock.
 */
class ConnectPlayerTest {

    private var now = 0L
    private val fake = FakeSpotify { now }
    private val log = mutableListOf<String>()
    private var quietWakes = 0
    private var loudWakes = 0

    private fun player(
        names: List<String> = listOf("Test Phone"),
        wakers: List<Waker> = emptyList(),
    ) = ConnectPlayer(
        api = fake,
        matcher = DeviceMatcher(names),
        wakers = wakers,
        clock = { now },
        log = { log += "$now $it" },
        sleeper = { now += it },
    )

    /** Drive the loop on the fake clock for a stretch of pretend time. */
    private fun ConnectPlayer.runFor(ms: Long) = runBlocking {
        val end = now + ms
        while (now < end && isRunning) {
            val wait = step()
            now += wait.coerceIn(50, 1000)
        }
    }

    private fun ConnectPlayer.connected(): ConnectPlayer {
        assertNull(runBlocking { connect() })
        return this
    }

    private val a = FakeSpotify.track("a")
    private val b = FakeSpotify.track("b")
    private val c = FakeSpotify.track("c")
    private val d = FakeSpotify.track("d")

    @Test
    fun `a track that starts normally is sent once and confirmed`() {
        val player = player().connected()
        player.play(a)
        player.runFor(5_000)

        assertEquals(a.uri, fake.reallyPlaying())
        assertTrue(player.status.value.confirmed)
        assertEquals(1, fake.commandCount("play"))
    }

    @Test
    fun `an app pause holds playback and resume carries on`() {
        // The watch came off the wrist: the session pauses Spotify itself,
        // says why, and picks up again when the pulse is back.
        val player = player().connected()
        player.play(a)
        player.runFor(5_000)
        player.pause("Watch is off your wrist")
        player.runFor(5_000)

        assertEquals(1, fake.commandCount("pause"))
        assertEquals("Watch is off your wrist", player.status.value.held)
        assertEquals(1, fake.commandCount("play"))

        player.resume()
        player.runFor(5_000)
        assertNull(player.status.value.held)
        assertEquals(a.uri, fake.reallyPlaying())
    }

    @Test
    fun `slow reported state does not cause the track to be sent again`() {
        // The service starts the track promptly but takes five seconds to say
        // so. Resending here is what restarts a track over and over.
        fake.stateLagMs = 5_000
        val player = player().connected()
        player.play(a)
        player.runFor(20_000)

        assertTrue(player.status.value.confirmed)
        assertEquals(1, fake.commandCount("play"))
        assertEquals(0, fake.commandCount("transfer"))
    }

    @Test
    fun `only the newest of several quick requests reaches the service`() {
        val player = player().connected()
        player.play(a)
        player.play(b)
        player.play(c)
        player.runFor(6_000)

        assertEquals(c.uri, fake.reallyPlaying())
        assertEquals(listOf(c.uri), fake.commands.filter { " play " in it }.map { it.substringAfterLast(" ") })
    }

    @Test
    fun `commands are never sent closer together than the minimum gap`() {
        val player = player().connected()
        repeat(40) { i ->
            player.play(if (i % 2 == 0) a else b)
            player.runFor(200)
        }
        val times = fake.commands
            .filter { it.split(" ")[1] in setOf("play", "pause", "transfer", "queue", "resume", "repeat") }
            .map { it.substringBefore(" ").toLong() }
        times.zipWithNext().forEach { (first, second) ->
            assertTrue("commands ${second - first} ms apart", second - first >= 700)
        }
    }

    @Test
    fun `a device that accepts and ignores is nudged awake`() {
        // Exactly what the phone did: the command comes back as a success and
        // nothing plays.
        fake.asleep = true
        fake.transferWakes = true
        val player = player().connected()
        player.play(a)
        player.runFor(20_000)

        assertEquals(a.uri, fake.reallyPlaying())
        assertTrue(player.status.value.confirmed)
        assertNull(player.status.value.problem)
        assertEquals(1, fake.commandCount("transfer"))
    }

    @Test
    fun `a track that never starts is rejected and the next one plays`() {
        fake.unplayable += a.uri
        val player = player().connected()
        player.play(a)
        player.runFor(40_000)

        assertNull("the caller must see nothing playing", player.status.value.track)
        assertTrue(a.id in player.rejected)

        player.play(b)
        player.runFor(5_000)
        assertEquals(b.uri, fake.reallyPlaying())
        assertTrue(player.status.value.confirmed)
    }

    @Test
    fun `an old request failing does not erase a newer one`() {
        // The caller asks for b while a is still being given up on. The
        // failure of a must not make it look as if nothing was asked for.
        fake.unplayable += a.uri
        val player = player().connected()
        player.play(a)
        player.runFor(3_000)
        player.play(b)
        player.runFor(8_000)

        assertEquals(b, player.status.value.track)
        assertEquals(b.uri, fake.reallyPlaying())
    }

    @Test
    fun `three failures in a row are reported as a problem, not blamed on tracks`() {
        fake.asleep = true
        val player = player().connected()
        for (track in listOf(a, b, c)) {
            player.play(track)
            player.runFor(40_000)
            assertNull(player.status.value.track)
        }

        assertNotNull(player.status.value.problem)
        assertTrue("tracks are forgiven once it is clearly not them", player.rejected.isEmpty())

        // And it recovers by itself when the device comes back.
        fake.asleep = false
        player.play(d)
        player.runFor(40_000)
        assertEquals(d.uri, fake.reallyPlaying())
        assertNull(player.status.value.problem)
    }

    @Test
    fun `a failing device is not hammered`() {
        fake.asleep = true
        val player = player().connected()
        val start = now
        // A caller that asks again the moment it is told nothing is playing.
        repeat(600) {
            if (player.status.value.track == null) player.play(a)
            player.runFor(200)
        }
        val seconds = (now - start) / 1000.0
        val sent = fake.commandCount("play") + fake.commandCount("transfer")
        assertTrue("$sent commands in $seconds s", sent / seconds < 0.5)
    }

    @Test
    fun `a stale device id is looked up again`() {
        val player = player().connected()
        fake.devices = listOf(ConnectDevice("new-id", "Test Phone", "Smartphone", active = true))
        player.play(a)
        player.runFor(6_000)

        assertEquals(a.uri, fake.reallyPlaying())
        assertTrue(player.status.value.confirmed)
    }

    @Test
    fun `a server error is retried and then works`() {
        val player = player().connected()
        fake.nextPlayResult = CommandResult(502, "Bad gateway")
        player.play(a)
        player.runFor(10_000)

        assertEquals(a.uri, fake.reallyPlaying())
        assertEquals(2, fake.commandCount("play"))
    }

    @Test
    fun `premium required is explained instead of retried`() {
        val player = player().connected()
        fake.nextPlayResult = CommandResult(403, "Player command failed: Premium required")
        player.play(a)
        player.runFor(5_000)

        assertTrue(player.status.value.problem.orEmpty().contains("Premium"))
        assertEquals(1, fake.commandCount("play"))
    }

    @Test
    fun `the queued track takes over when the current one ends`() {
        val short = FakeSpotify.track("short", durationMs = 30_000)
        fake.durations[short.uri] = 30_000
        val player = player().connected()
        player.play(short)
        player.runFor(19_000)
        assertTrue("12 seconds from the end it asks for the next track", player.nearingEnd())

        assertTrue(player.queueNext(b))
        assertFalse("and does not ask twice", player.nearingEnd())
        player.runFor(20_000)

        assertEquals(b.uri, fake.reallyPlaying())
        assertEquals(b, player.status.value.track)
        assertEquals(1, fake.commandCount("play"))
    }

    @Test
    fun `repeat left on by the user is switched off so tracks can end`() {
        // The stuck-on-one-song bug: with repeat one on, the track never
        // ends, so the queued track never starts.
        val short = FakeSpotify.track("short", durationMs = 30_000)
        fake.durations[short.uri] = 30_000
        fake.repeatOne = true
        val player = player().connected()
        player.play(short)
        player.runFor(19_000)
        assertTrue(player.queueNext(b))
        player.runFor(20_000)

        assertEquals(1, fake.commandCount("repeat"))
        assertEquals(b.uri, fake.reallyPlaying())
        assertEquals(b, player.status.value.track)
    }

    @Test
    fun `a track that starts over anyway is cut to the next one`() {
        val short = FakeSpotify.track("short", durationMs = 30_000)
        fake.durations[short.uri] = 30_000
        fake.repeatOne = true
        fake.repeatIgnoresCommands = true
        val player = player().connected()
        player.play(short)
        player.runFor(19_000)
        assertTrue(player.queueNext(b))
        player.runFor(30_000)

        assertEquals("the queued track is played directly", b, player.status.value.track)
        assertEquals(2, fake.commandCount("play"))
    }

    @Test
    fun `a track that ends with nothing queued is reported as finished`() {
        val short = FakeSpotify.track("short", durationMs = 20_000)
        fake.durations[short.uri] = 20_000
        val player = player().connected()
        player.play(short)
        player.runFor(30_000)

        assertNull(player.status.value.track)
        assertNull(player.status.value.held)
    }

    @Test
    fun `autoplay taking over is noticed and handed back`() {
        val short = FakeSpotify.track("short", durationMs = 20_000)
        fake.durations[short.uri] = 20_000
        fake.autoplay = "spotify:track:something-random"
        val player = player().connected()
        player.play(short)
        player.runFor(30_000)

        assertNull("so the caller picks the next track itself", player.status.value.track)
    }

    @Test
    fun `a pause made in Spotify is respected`() {
        val player = player().connected()
        player.play(a)
        player.runFor(10_000)
        fake.userPauses()
        player.runFor(10_000)

        assertEquals("Paused in Spotify", player.status.value.held)
        val sentBefore = fake.commands.size
        player.runFor(60_000)
        val commandsAfter = fake.commands.drop(sentBefore).filter { " devices" !in it }
        assertTrue("nothing is sent while the user has it paused: $commandsAfter", commandsAfter.isEmpty())

        fake.userResumes()
        player.runFor(6_000)
        assertNull(player.status.value.held)
        assertEquals(a, player.status.value.track)
    }

    @Test
    fun `resume from the app restarts a held track`() {
        val player = player().connected()
        player.play(a)
        player.runFor(10_000)
        fake.userPauses()
        player.runFor(10_000)
        assertNotNull(player.status.value.held)

        player.resume()
        player.runFor(6_000)
        assertEquals(a.uri, fake.reallyPlaying())
        assertNull(player.status.value.held)
    }

    @Test
    fun `moving playback to a speaker is left alone`() {
        val player = player().connected()
        player.play(a)
        player.runFor(10_000)
        fake.userMovesTo("kitchen", "Kitchen")
        player.runFor(10_000)

        assertEquals("Playing on Kitchen", player.status.value.held)
        assertEquals(0, fake.commandCount("transfer"))
    }

    @Test
    fun `position keeps moving between polls`() {
        val player = player().connected()
        player.play(a)
        player.runFor(10_000)
        val first = player.positionMs()
        now += 700
        assertEquals(first + 700, player.positionMs())
    }

    @Test
    fun `stopping pauses once and nothing follows`() {
        val player = player().connected()
        player.play(a)
        player.runFor(10_000)
        player.stop()
        player.runFor(2_000)

        assertNull(fake.reallyPlaying())
        assertEquals(1, fake.commandCount("pause"))
        assertFalse(player.isRunning)
        val after = fake.commands.size
        runBlocking { repeat(20) { player.step(); now += 500 } }
        assertEquals(after, fake.commands.size)
    }

    @Test
    fun `stopping with nothing playing sends no pause`() {
        // Pausing an idle player is refused by the service, and used to fill
        // the log with what looked like a failure.
        val player = player().connected()
        player.stop()
        player.runFor(1_000)
        assertEquals(0, fake.commandCount("pause"))
    }

    @Test
    fun `a second session on the same player works`() {
        // The regression this guards: stopping used to kill the loop that the
        // next start had only just created, so the second session of the day
        // never polled and never noticed a track ending.
        val player = player().connected()
        player.play(a)
        player.runFor(10_000)
        player.stop()
        player.runFor(1_000)

        player.connected()
        player.play(b)
        player.runFor(10_000)
        assertEquals(b.uri, fake.reallyPlaying())
        assertTrue(player.status.value.confirmed)
        assertTrue(player.positionMs() > 5_000)
    }

    // ---- connecting ---------------------------------------------------------

    private fun wakers() = listOf(
        Waker("Waking Spotify", patienceSec = 3, quiet = true) {
            quietWakes++
            false
        },
        Waker("Opening Spotify", patienceSec = 5, quiet = false) {
            loudWakes++
            fake.devices = listOf(ConnectDevice(FakeSpotify.PHONE, "Test Phone", "Smartphone", active = false))
            true
        },
    )

    @Test
    fun `a phone that is already listed is used without waking anything`() {
        player(wakers = wakers()).connected()
        assertEquals(0, quietWakes)
        assertEquals(0, loudWakes)
    }

    @Test
    fun `a missing phone is woken, quietly first`() {
        fake.devices = listOf(ConnectDevice("laptop", "Laptop", "Computer", active = true))
        val player = player(wakers = wakers()).connected()

        assertEquals(1, quietWakes)
        assertEquals(1, loudWakes)
        assertEquals("Test Phone", player.deviceName)
        assertEquals("an inactive phone is made the active device", 1, fake.commandCount("transfer"))
    }

    @Test
    fun `music is never sent to the laptop just because it is active`() {
        fake.devices = listOf(ConnectDevice("laptop", "Laptop", "Computer", active = true))
        val error = runBlocking { player().connect() }
        assertNotNull(error)
        assertTrue(error!!.contains("Laptop"))
    }

    @Test
    fun `no connection is reported as such`() {
        fake.devices = null
        val error = runBlocking { player().connect() }
        assertTrue(error.orEmpty().contains("Could not reach Spotify"))
    }
}
