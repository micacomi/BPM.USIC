package com.bpmusic.core

/** Wear <-> phone Data Layer contract. Keep both modules in sync via :core. */
object Protocol {
    /**
     * Watch -> phone, ~1 Hz. Payload: "<bpm>;<epochMillis>;<accuracy>".
     * A bpm of 0 is not a reading: it means [NO_PULSE], the watch has lost
     * the pulse (taken off, slipped, sensor gave up) and the phone must stop
     * showing or using the last value.
     */
    const val PATH_HEART_RATE = "/bpmusic/hr"

    /** Sent as the bpm when the watch can no longer read a pulse. */
    const val NO_PULSE = 0.0

    fun isNoPulse(bpm: Double): Boolean = bpm <= 0.0

    /** Phone -> watch. Payload: "<musicBpm>;<safetyState>;<modeLabel>" */
    const val PATH_SESSION_STATE = "/bpmusic/state"

    /** Phone -> watch: start/stop streaming. Payload: "start" | "stop" */
    const val PATH_CONTROL = "/bpmusic/control"

    /** Watch -> phone, every few seconds while moving. Payload: "<stepsPerMinute>;<epochMillis>" */
    const val PATH_CADENCE = "/bpmusic/cadence"

    /** Watch -> phone: the wearer pressed a button. Payload: [ACTION_LIKE] | [ACTION_SKIP] */
    const val PATH_ACTION = "/bpmusic/action"
    const val ACTION_LIKE = "like"
    const val ACTION_SKIP = "skip"

    const val CAPABILITY_PHONE = "bpmusic_phone"

    fun encodeHeartRate(bpm: Double, epochMillis: Long, accuracy: Int): ByteArray =
        "$bpm;$epochMillis;$accuracy".toByteArray()

    fun decodeHeartRate(bytes: ByteArray): Triple<Double, Long, Int>? {
        val parts = String(bytes).split(";")
        if (parts.size < 3) return null
        val bpm = parts[0].toDoubleOrNull() ?: return null
        val ts = parts[1].toLongOrNull() ?: return null
        val acc = parts[2].toIntOrNull() ?: 0
        return Triple(bpm, ts, acc)
    }

    /**
     * Semicolon separated because the payload is five short fields and a
     * serialiser would be heavier than the thing it serialises. Fields are
     * positional, so new ones go on the end and the watch tolerates their
     * absence, which keeps an older watch build working against a newer phone.
     *
     * The title has its semicolons stripped rather than escaped. A song called
     * "Hello; Goodbye" is rarer than the bug an escaping scheme would hide.
     */
    fun encodeSessionState(
        musicBpm: Double,
        safety: String,
        mode: String,
        intensity: Double = 0.0,
        title: String = "",
    ): ByteArray =
        "$musicBpm;$safety;$mode;$intensity;${title.replace(";", " ")}".toByteArray()
}
