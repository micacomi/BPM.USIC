package com.bpmusic.mobile.spotify

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Everything the app says to Spotify and hears back, kept where the user can
 * read it.
 *
 * Logcat has the same lines, but logcat needs a cable, a laptop and adb on
 * the PATH. When Spotify accepts a command and then does nothing, the answer
 * to "why" is in these lines, and it has to be reachable from the phone
 * alone: the Spotify screen shows them and can share them as text.
 */
object SpotifyLog {

    private const val TAG = "BPMusicSpotify"
    private const val KEEP = 300

    private val stamp = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    private var lastMessage: String? = null
    private var repeats = 1

    @Synchronized
    fun add(message: String) {
        Log.d(TAG, message)
        val time = stamp.format(Date())
        // The same line again, typically a failing poll, is counted instead
        // of repeated, so twenty identical errors do not push the one useful
        // line off the end.
        if (message == lastMessage) {
            repeats++
            _lines.value = _lines.value.dropLast(1) + "$time  $message  (x$repeats)"
            return
        }
        lastMessage = message
        repeats = 1
        _lines.value = (_lines.value + "$time  $message").takeLast(KEEP)
    }

    @Synchronized
    fun clear() {
        lastMessage = null
        _lines.value = emptyList()
    }

    fun text(): String = _lines.value.joinToString("\n")
}
