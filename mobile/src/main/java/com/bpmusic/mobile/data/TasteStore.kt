package com.bpmusic.mobile.data

import android.content.Context
import com.bpmusic.core.Taste
import com.bpmusic.core.TasteData
import com.bpmusic.core.TasteEvent
import com.bpmusic.core.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The listener's taste, kept on the phone in app-private storage next to the
 * library, like the heart data. It is never sent anywhere: what someone
 * skips is as personal as their pulse.
 */
class TasteStore(context: Context, private val scope: CoroutineScope) {

    private val file = File(context.filesDir, "taste.json")
    private val json = Json { ignoreUnknownKeys = true }

    val taste = Taste(load())

    private val _data = MutableStateFlow(taste.data)
    /** For the screens: which tracks are liked, which are banned. */
    val data: StateFlow<TasteData> = _data

    fun record(event: TasteEvent, track: Track) {
        taste.record(event, track)
        changed()
    }

    fun unlike(track: Track) {
        taste.unlike(track)
        changed()
    }

    /** Right to erasure: forget everything learned, and delete the file. */
    fun wipe() {
        taste.reset()
        _data.value = taste.data
        scope.launch(Dispatchers.IO) { runCatching { file.delete() } }
    }

    private fun changed() {
        val snapshot = taste.data
        _data.value = snapshot
        scope.launch(Dispatchers.IO) {
            runCatching { file.writeText(json.encodeToString(TasteData.serializer(), snapshot)) }
        }
    }

    private fun load(): TasteData = runCatching {
        if (file.exists()) json.decodeFromString(TasteData.serializer(), file.readText()) else TasteData()
    }.getOrDefault(TasteData())
}
