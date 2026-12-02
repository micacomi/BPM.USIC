package com.bpmusic.core.streaming

/**
 * A remote player that behaves as badly as the real one, on a clock the test
 * controls.
 *
 * Every knob here is a failure that was seen on a real phone: state that
 * trails reality by seconds, a device that accepts commands and ignores them,
 * a track that loads and never starts, a device id that goes stale. The
 * player under test has to cope with each without being told which one it is
 * facing, because the real service does not tell it either.
 */
class FakeSpotify(private val clock: () -> Long) : ConnectApi {

    /** Every command that reached the service, as "time verb argument". */
    val commands = mutableListOf<String>()

    var devices: List<ConnectDevice>? =
        listOf(ConnectDevice(PHONE, "Test Phone", "Smartphone", active = true))

    /** Reported state is this far behind what is really happening. */
    var stateLagMs = 0L

    /** Time between a play command and sound. */
    var startDelayMs = 400L

    /** Accept play commands and do nothing, like an app that is asleep. */
    var asleep = false

    /** Whether a transfer with play wakes an [asleep] device. */
    var transferWakes = false

    /** Tracks that load and then sit there. */
    val unplayable = mutableSetOf<String>()

    /** Answer the next play command with this instead of success. */
    var nextPlayResult: CommandResult? = null

    var snapshotsFail = false

    /** What the service puts on when a single track runs out. Null means it stops. */
    var autoplay: String? = null

    val durations = mutableMapOf<String, Long>()

    /** "Repeat one", left on by the user. A track restarts instead of ending. */
    var repeatOne = false

    /** A service that takes the repeat command and keeps repeating anyway. */
    var repeatIgnoresCommands = false

    private class Sim {
        var uri: String? = null
        var playing = false
        var progress = 0L
        var at = 0L
        var device: String = PHONE
        var deviceName: String = "Test Phone"
        var repeat = false
        val queue = ArrayDeque<String>()
    }

    private val events = mutableListOf<Pair<Long, (Sim) -> Unit>>()

    private fun at(time: Long, change: (Sim) -> Unit) {
        events += time to change
    }

    fun durationOf(uri: String?): Long = durations[uri] ?: 180_000L

    private fun advance(sim: Sim, to: Long) {
        while (sim.playing) {
            val endsAt = sim.at + (durationOf(sim.uri) - sim.progress)
            if (endsAt > to) {
                sim.progress += to - sim.at
                break
            }
            sim.progress = 0
            sim.at = endsAt
            if (sim.repeat) continue
            val next = sim.queue.removeFirstOrNull() ?: autoplay
            if (next != null) {
                sim.uri = next
            } else {
                sim.playing = false
            }
        }
        sim.at = to
    }

    private fun stateAt(time: Long): Sim {
        val sim = Sim()
        for ((when_, change) in events.sortedBy { it.first }) {
            if (when_ > time) break
            advance(sim, when_)
            change(sim)
        }
        advance(sim, time)
        return sim
    }

    /** What is really happening, with no lag. For assertions. */
    fun reallyPlaying(): String? = stateAt(clock()).let { if (it.playing) it.uri else null }

    fun commandCount(verb: String): Int = commands.count { it.split(" ")[1] == verb }

    private fun record(verb: String, argument: String = "") {
        commands += "${clock()} $verb $argument".trim()
    }

    // ---- things a user does behind the app's back --------------------------

    fun userPauses() = at(clock()) { it.playing = false }

    fun userResumes() = at(clock()) { it.playing = true }

    fun userPlays(uri: String) = at(clock()) {
        it.uri = uri
        it.progress = 0
        it.playing = true
    }

    fun userMovesTo(deviceId: String, name: String) = at(clock()) {
        it.device = deviceId
        it.deviceName = name
    }

    // ---- the API ------------------------------------------------------------

    override suspend fun devices(): List<ConnectDevice>? {
        record("devices")
        return devices
    }

    override suspend fun snapshot(): PlayerSnapshot? {
        if (snapshotsFail) return null
        val sim = stateAt(clock() - stateLagMs)
        val uri = sim.uri ?: return PlayerSnapshot.NOTHING
        return PlayerSnapshot(
            deviceId = sim.device,
            deviceName = sim.deviceName,
            isPlaying = sim.playing,
            uri = uri,
            title = titleOf(uri),
            progressMs = sim.progress,
            durationMs = durationOf(uri),
        )
    }

    override suspend fun play(deviceId: String, uri: String): CommandResult {
        record("play", uri)
        nextPlayResult?.let {
            nextPlayResult = null
            return it
        }
        if (devices.orEmpty().none { it.id == deviceId }) return CommandResult(404, "Device not found")
        if (asleep) return CommandResult(204)

        val now = clock()
        val repeating = repeatOne
        at(now) {
            it.uri = uri
            it.progress = 0
            it.playing = false
            it.repeat = repeating
            it.device = deviceId
            it.deviceName = devices.orEmpty().first { d -> d.id == deviceId }.name
        }
        if (uri !in unplayable) {
            at(now + startDelayMs) { if (it.uri == uri) it.playing = true }
        }
        return CommandResult(204)
    }

    override suspend fun resume(deviceId: String): CommandResult {
        record("resume")
        at(clock()) { if (it.uri != null && it.uri !in unplayable) it.playing = true }
        return CommandResult(204)
    }

    override suspend fun queue(deviceId: String, uri: String): CommandResult {
        record("queue", uri)
        at(clock()) { it.queue.addLast(uri) }
        return CommandResult(204)
    }

    override suspend fun transfer(deviceId: String, play: Boolean): CommandResult {
        record("transfer", if (play) "play" else "quiet")
        if (transferWakes) asleep = false
        at(clock()) {
            it.device = deviceId
            if (play && it.uri != null && it.uri !in unplayable) it.playing = true
        }
        return CommandResult(204)
    }

    override suspend fun pause(deviceId: String): CommandResult {
        record("pause")
        // The real service refuses to pause what is already paused.
        if (!stateAt(clock()).playing) return CommandResult(403, "Player command failed: Restriction violated")
        at(clock()) { it.playing = false }
        return CommandResult(204)
    }

    override suspend fun repeatOff(deviceId: String): CommandResult {
        record("repeat", "off")
        if (!repeatIgnoresCommands) {
            repeatOne = false
            at(clock()) { it.repeat = false }
        }
        return CommandResult(204)
    }

    companion object {
        const val PHONE = "phone-id"
        fun titleOf(uri: String) = "Title of $uri"
        fun track(name: String, durationMs: Long = 180_000L) =
            StreamTrack(id = name, uri = "spotify:track:$name", title = titleOf("spotify:track:$name"), durationMs = durationMs)
    }
}
