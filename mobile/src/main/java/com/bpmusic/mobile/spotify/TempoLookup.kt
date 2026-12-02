package com.bpmusic.mobile.spotify

import com.bpmusic.core.Track
import com.bpmusic.mobile.BuildConfig
import com.bpmusic.mobile.data.TrackLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class LookupProgress(
    val done: Int,
    val total: Int,
    val found: Int,
    val running: Boolean,
)

/** A tempo, and the genres the database lists for the artist. */
data class TempoHit(val bpm: Double, val genres: List<String>)

/**
 * Tempo for Spotify tracks, from an external database.
 *
 * This exists only because Spotify closed its audio-features endpoint to new
 * applications in late 2024. For local files the app analyses the audio itself
 * (see BpmAnalyzer), which is both more accurate and verifiable. Here there is
 * no audio to analyse: the SDK plays a stream we never get bytes from, so the
 * tempo has to be looked up by name.
 *
 * Two consequences worth being honest about. Matching is by title and artist,
 * so a remix or a live version can match the studio cut and bring the wrong
 * tempo with it. And coverage is partial, so some tracks come back with
 * nothing and stay invisible to the selector. That is the price of the
 * platform restriction, not a bug to fix.
 */
class TempoLookup(private val library: TrackLibrary, private val scope: CoroutineScope) {

    private var job: Job? = null

    private val _progress = MutableStateFlow(LookupProgress(0, 0, 0, false))
    val progress: StateFlow<LookupProgress> = _progress

    @Volatile private var errorsLogged = 0

    fun start() {
        if (job?.isActive == true) return
        if (API_KEY.isBlank()) {
            SpotifyLog.add("no GetSongBPM key in this build, tempo lookup cannot run")
            return
        }

        job = scope.launch(Dispatchers.IO) {
            val pending = library.pendingTempoLookup()
            var found = 0
            _progress.value = LookupProgress(0, pending.size, 0, true)

            pending.forEachIndexed { index, track ->
                if (!isActive) return@launch

                val hit = runCatching { lookup(track) }.getOrNull()
                if (hit != null) {
                    found++
                    library.updateTempo(track.id, hit.bpm, hit.genres)
                }
                _progress.value = LookupProgress(index + 1, pending.size, found, true)

                // Being a good citizen with someone else's free API.
                delay(THROTTLE_MS)
            }

            _progress.value = _progress.value.copy(running = false)
            SpotifyLog.add("tempo lookup finished: $found of ${pending.size} found")
        }
    }

    fun cancel() {
        job?.cancel()
        _progress.value = _progress.value.copy(running = false)
    }

    /** Tempo for one track, or null if the database has never heard of it. */
    suspend fun lookup(track: Track): TempoHit? {
        val title = cleanTitle(track.title)
        val artist = cleanArtist(track.artist)
        if (title.isEmpty()) return null

        // The precise query first. The "song: artist:" syntax only works
        // together with type=both, and its results carry the tempo.
        search("both", "song:$title artist:$artist", artist, title)?.let { return it }

        // Then the title alone, which needs type=song and a plain lookup.
        // Artist strings are where the two catalogues disagree most ("Tiesto"
        // against "Tiësto"), which is why this fallback matters. An earlier
        // version sent the wrong syntax here and got HTTP 400 every time.
        return search("song", title, artist, title)
    }

    /**
     * One query. Of several results the one by the right artist wins. A
     * title-only hit by someone else is accepted only when the title matches
     * exactly, since "Top" or "100" by another artist is a different song.
     */
    private suspend fun search(type: String, lookup: String, artist: String, title: String): TempoHit? {
        val root = request(
            "$BASE/search/?api_key=$API_KEY&type=$type&limit=10&lookup=${URLEncoder.encode(lookup, "UTF-8")}"
        ) ?: return null
        // A hit gives an array. A miss gives an object with an "error" key, so
        // asking for the array and getting null is the no-result case.
        val results: JSONArray = root.optJSONArray("search") ?: return null

        val wantArtist = artist.lowercase()
        val wantTitle = title.lowercase()
        var byArtist: JSONObject? = null
        var byTitle: JSONObject? = null
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val name = item.optJSONObject("artist")?.optString("name").orEmpty().lowercase()
            // The two search types name the same fields differently.
            val itemTitle = item.optString("song_title").ifEmpty { item.optString("title") }.lowercase()
            if (byArtist == null && wantArtist.isNotEmpty() && name.isNotEmpty() &&
                (name.contains(wantArtist) || wantArtist.contains(name))
            ) {
                byArtist = item
            }
            if (byTitle == null && itemTitle == wantTitle) byTitle = item
        }
        val pick = byArtist ?: (if (type == "both") results.optJSONObject(0) else byTitle) ?: return null

        val genres = pick.optJSONObject("artist")?.optJSONArray("genres")?.let { list ->
            (0 until list.length()).map { list.optString(it).lowercase() }.filter { it.isNotEmpty() }
        }.orEmpty()

        var tempo = pick.optString("tempo").toDoubleOrNull()
        if (tempo == null) {
            // A title search returns the song without its tempo. One more
            // request, by id, gets the rest.
            val id = pick.optString("song_id").ifEmpty { pick.optString("id") }
            if (id.isNotEmpty()) {
                delay(THROTTLE_MS)
                tempo = request("$BASE/song/?api_key=$API_KEY&id=${URLEncoder.encode(id, "UTF-8")}")
                    ?.optJSONObject("song")?.optString("tempo")?.toDoubleOrNull()
            }
        }
        return tempo?.takeIf { it in 40.0..220.0 }?.let { TempoHit(it, genres) }
    }

    private suspend fun request(url: String): JSONObject? = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            val code = connection.responseCode
            if (code !in 200..299) {
                // Logged a few times, not for every track of a long import.
                if (errorsLogged < MAX_LOGGED_ERRORS) {
                    errorsLogged++
                    val body = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    SpotifyLog.add("tempo database answered $code ${body.take(160)}".trim())
                }
                return@withContext null
            }
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            runCatching { JSONObject(text) }.getOrNull()
        } catch (e: Exception) {
            if (errorsLogged < MAX_LOGGED_ERRORS) {
                errorsLogged++
                SpotifyLog.add("tempo database unreachable: ${e.javaClass.simpleName}")
            }
            null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Streaming titles carry a lot of noise that a tempo database does not
     * have: "(feat. X)", " - Remastered 2011", "(Radio Edit)". Stripping it
     * meaningfully raises the hit rate. Commas are kept here, unlike in the
     * artist, because plenty of song titles contain one.
     */
    private fun cleanTitle(value: String): String = value
        .replace(Regex("\\(feat\\.?[^)]*\\)", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\[feat\\.?[^]]*]", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s[-–]\\s.*(remaster|edit|version|mix|mono|stereo).*", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\((remaster|radio edit|single version|deluxe)[^)]*\\)", RegexOption.IGNORE_CASE), "")
        .trim()

    /** First credited artist only. The database indexes by the primary act. */
    private fun cleanArtist(value: String): String = value
        .substringBefore(",")
        .substringBefore(" & ")
        .replace(Regex("\\sfeat\\.?.*", RegexOption.IGNORE_CASE), "")
        .trim()

    companion object {
        /**
         * Free key from getsongbpm.com/api. Their terms ask for a visible link
         * back to the site, which the Spotify screen carries.
         *
         * Read from local.properties via BuildConfig rather than written here.
         * This repository is public.
         */
        val API_KEY: String = BuildConfig.GETSONGBPM_API_KEY

        private const val BASE = "https://api.getsong.co"
        private const val THROTTLE_MS = 350L
        private const val MAX_LOGGED_ERRORS = 5
    }
}
