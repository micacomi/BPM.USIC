package com.bpmusic.core.streaming

/**
 * The slice of a streaming service's remote control this app needs, with the
 * HTTP taken out.
 *
 * It exists so the part that is actually hard, deciding what to send and
 * whether it worked, can live in plain Kotlin and be tested against a fake
 * that misbehaves on purpose. The Android module supplies the real thing over
 * Spotify's Web API; nothing in here knows what a URL is.
 */
interface ConnectApi {

    /** Null when the request itself failed, which is not the same as no devices. */
    suspend fun devices(): List<ConnectDevice>?

    /**
     * What the service says is happening right now. Null when the request
     * failed. [PlayerSnapshot.NOTHING] when it answered that no player is
     * active.
     */
    suspend fun snapshot(): PlayerSnapshot?

    suspend fun play(deviceId: String, uri: String): CommandResult

    /** Carry on with whatever is loaded, without naming a track. */
    suspend fun resume(deviceId: String): CommandResult

    suspend fun queue(deviceId: String, uri: String): CommandResult

    suspend fun transfer(deviceId: String, play: Boolean): CommandResult

    suspend fun pause(deviceId: String): CommandResult

    /**
     * Turn off repeat. With "repeat one" left on from the user's own
     * listening, a track never ends, the queued one never starts, and the
     * session sits on one song for as long as it runs.
     */
    suspend fun repeatOff(deviceId: String): CommandResult
}

data class ConnectDevice(
    val id: String,
    val name: String,
    val type: String,
    val active: Boolean,
    val restricted: Boolean = false,
)

data class PlayerSnapshot(
    val deviceId: String?,
    val deviceName: String?,
    val isPlaying: Boolean,
    val uri: String?,
    val title: String?,
    val progressMs: Long,
    val durationMs: Long,
) {
    companion object {
        /** The service answered, and said there is no active player. */
        val NOTHING = PlayerSnapshot(null, null, false, null, null, 0, 0)
    }
}

/** HTTP status of a command, or 0 when it never got an answer. */
data class CommandResult(val code: Int, val detail: String = "") {
    val ok: Boolean get() = code in 200..299

    /** The device id is no longer known to the service. Look it up again. */
    val deviceGone: Boolean get() = code == 404

    /** Worth trying again shortly: no answer, rate limited, or their fault. */
    val transient: Boolean get() = code == 0 || code == 429 || code >= 500
}

/** What the player needs to know about a track. Nothing about tempo. */
data class StreamTrack(
    val id: String,
    val uri: String,
    val title: String,
    val durationMs: Long,
)

/**
 * Which of the account's devices is the phone this app is running on.
 *
 * Worth its own class because getting it wrong is silent and looks like a
 * different bug entirely: the command succeeds, and the music starts in
 * another room, or on a phone in a drawer.
 */
class DeviceMatcher(names: List<String>) {

    private val names = names.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    fun pick(devices: List<ConnectDevice>): ConnectDevice? {
        val usable = devices.filter { !it.restricted }

        // By name first. It is the only way to tell this phone from another
        // phone signed in to the same account.
        usable.firstOrNull { device ->
            val name = device.name.trim().lowercase()
            name.isNotEmpty() && (name in names || names.any { name.contains(it) || it.contains(name) })
        }?.let { return it }

        // Then by type, but only when it cannot be confused: the phone that
        // is playing right now, or the only phone on the account.
        val phones = usable.filter { it.type.equals("Smartphone", ignoreCase = true) }
        return phones.firstOrNull { it.active } ?: phones.singleOrNull()
    }
}
