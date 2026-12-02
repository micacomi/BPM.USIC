package com.bpmusic.mobile.data

import android.content.Context
import com.bpmusic.core.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The BPM index. A JSON file rather than a database on purpose: the whole point
 * is a flat list you scan in memory once per track change, and even 10k tracks
 * is a couple of megabytes. Swap in Room if you ever need queries.
 */
class TrackLibrary(context: Context) {

    private val file = File(context.filesDir, "library.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    private val _tracks = MutableStateFlow(load())
    val tracks: StateFlow<List<Track>> = _tracks

    val analysedCount: Int get() = _tracks.value.count { it.bpm != null }

    private fun load(): List<Track> = runCatching {
        if (file.exists()) json.decodeFromString<List<Track>>(file.readText()) else emptyList()
    }.getOrDefault(emptyList())

    /**
     * Adds tracks to the library, keeping everything already in it.
     *
     * An earlier version replaced the library with whatever was passed in.
     * That was harmless for the very first local scan and quietly destructive
     * everywhere else: importing one Spotify playlist erased the previous
     * ones, and a background top-up of six tracks in the middle of a session
     * erased all but those six, which is exactly when the selector then
     * reported nothing near the target tempo.
     *
     * Known tracks keep their measured tempo. New tags win over old ones only
     * when there are new tags to give.
     */
    suspend fun mergeDiscovered(discovered: List<Track>) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val incoming = discovered.associateBy { it.id }
            val kept = _tracks.value.map { old ->
                val found = incoming[old.id] ?: return@map old
                found.copy(
                    bpm = old.bpm ?: found.bpm,
                    beatOffsetSec = old.beatOffsetSec ?: found.beatOffsetSec,
                    analysisConfidence = if (old.bpm != null) old.analysisConfidence else found.analysisConfidence,
                    genres = found.genres.ifEmpty { old.genres },
                )
            }
            val known = _tracks.value.map { it.id }.toSet()
            val added = discovered.filter { it.id !in known }.distinctBy { it.id }
            val merged = kept + added
            _tracks.value = merged
            persist(merged)
        }
    }

    suspend fun updateAnalysis(
        id: String,
        bpm: Double,
        beatOffsetSec: Double,
        confidence: Double,
    ) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val updated = _tracks.value.map {
                if (it.id == id) it.copy(
                    bpm = bpm,
                    beatOffsetSec = beatOffsetSec,
                    analysisConfidence = confidence,
                ) else it
            }
            _tracks.value = updated
            persist(updated)
        }
    }

    /**
     * A tempo that was looked up rather than measured. The confidence is
     * lower than a real analysis on purpose: the selector weighs it, so a
     * looked-up tempo loses to a measured one when both are close. Genres
     * from the same source fill in only where Spotify gave none.
     */
    suspend fun updateTempo(id: String, bpm: Double, genres: List<String>) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val updated = _tracks.value.map {
                if (it.id == id) it.copy(
                    bpm = bpm,
                    beatOffsetSec = 0.0,
                    analysisConfidence = 0.5,
                    genres = it.genres.ifEmpty { genres },
                ) else it
            }
            _tracks.value = updated
            persist(updated)
        }
    }

    /**
     * Local files still waiting on the audio analyser. Spotify tracks are
     * excluded: there is no file to decode, so the analyser would churn
     * through them and fail on every one. They go to [pendingTempoLookup].
     */
    fun pendingAnalysis(): List<Track> =
        _tracks.value.filter { it.bpm == null && !it.uri.startsWith("spotify:") }

    /** Spotify tracks whose tempo has to come from an external database. */
    fun pendingTempoLookup(): List<Track> =
        _tracks.value.filter { it.bpm == null && it.uri.startsWith("spotify:") }

    private fun persist(tracks: List<Track>) {
        runCatching { file.writeText(json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Track.serializer()), tracks)) }
    }
}
