package com.bpmusic.mobile.data

import android.content.Context
import com.bpmusic.core.SessionSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Past sessions, newest first, kept on the phone in app-private storage.
 *
 * Heart rate over time is health data, so this lives where the profile does
 * and goes where the profile goes: nowhere, and away entirely on erasure.
 */
class SessionHistory(context: Context, private val scope: CoroutineScope) {

    private val file = File(context.filesDir, "sessions.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(SessionSummary.serializer())

    private val _sessions = MutableStateFlow(load())
    val sessions: StateFlow<List<SessionSummary>> = _sessions

    fun add(summary: SessionSummary) {
        val updated = (listOf(summary) + _sessions.value).take(MAX_SESSIONS)
        _sessions.value = updated
        save(updated)
    }

    fun remove(summary: SessionSummary) {
        val updated = _sessions.value.filterNot { it.startedAtMillis == summary.startedAtMillis }
        _sessions.value = updated
        save(updated)
    }

    /** Right to erasure: the file goes, not just its contents. */
    fun wipe() {
        _sessions.value = emptyList()
        scope.launch(Dispatchers.IO) { runCatching { file.delete() } }
    }

    private fun save(list: List<SessionSummary>) {
        scope.launch(Dispatchers.IO) {
            runCatching { file.writeText(json.encodeToString(serializer, list)) }
        }
    }

    private fun load(): List<SessionSummary> = runCatching {
        if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyList()
    }.getOrDefault(emptyList())

    private companion object {
        /** A couple of years of a session every few days. Each is a few kilobytes. */
        const val MAX_SESSIONS = 200
    }
}
