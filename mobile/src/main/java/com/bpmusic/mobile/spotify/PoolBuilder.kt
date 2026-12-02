package com.bpmusic.mobile.spotify

import com.bpmusic.core.SessionMode
import com.bpmusic.core.Track
import com.bpmusic.mobile.data.TrackLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class BuildProgress(
    val mode: SessionMode? = null,
    val checked: Int = 0,
    val kept: Int = 0,
    val running: Boolean = false,
    val message: String? = null,
)

/**
 * Fills each mode with music, without the user curating anything.
 *
 * This exists because the honest version of the app otherwise asks people to
 * hand-pick a library before it does anything useful, which nobody will do.
 *
 * Spotify used to solve this in one call: the recommendations endpoint took
 * seed artists and a `target_tempo` and returned tracks. It was closed to new
 * applications at the end of 2024, so discovery has to be rebuilt from parts
 * that still work:
 *
 *  1. The artists the user actually listens to, filtered to the ones whose
 *     genres suit the mode, and their top tracks.
 *  2. Genre search, to reach past the user's existing taste, since a library
 *     built only from what they already play will not cover a mode they have
 *     never had music for.
 *
 * Each candidate then needs a tempo, which is the slow part: one request per
 * track against a third party database, deliberately throttled. A pool of
 * forty usually costs a couple of hundred lookups and a few minutes. It runs
 * in the background and tops up, so the cost is paid once.
 */
class PoolBuilder(
    private val api: SpotifyWebApi,
    private val tempo: TempoLookup,
    private val library: TrackLibrary,
    private val scope: CoroutineScope,
    /** Where the finds are saved in Spotify itself. Null in tests. */
    private val playlists: ModePlaylists? = null,
) {
    private var job: Job? = null
    private var topUpJob: Job? = null
    private var lastTopUp = 0L

    private val _progress = MutableStateFlow(BuildProgress())
    val progress: StateFlow<BuildProgress> = _progress

    fun build(modes: List<SessionMode>, genresFor: (SessionMode) -> List<String>) {
        if (job?.isActive == true) return

        job = scope.launch(Dispatchers.IO) {
            val top = runCatching { api.topArtists() }.getOrDefault(emptyList())
            if (top.isEmpty()) {
                SpotifyLog.add("no top artists came back, building from genre search only")
            }

            var added = 0
            var saved = 0
            modes.forEach { mode ->
                if (!isActive) return@launch
                val keepers = buildOne(mode, genresFor(mode), top)
                added += keepers.size
                if (keepers.isNotEmpty()) {
                    saved += runCatching { playlists?.add(mode, keepers) }.getOrNull() ?: 0
                }
            }

            _progress.value = _progress.value.copy(
                running = false,
                mode = null,
                message = when {
                    added == 0 -> "Nothing new fitted. Try different genres, or import playlists you already like."
                    saved > 0 -> "Done. $added tracks found, $saved added to your \"BPMusic\" playlists in Spotify."
                    playlists != null -> "Done. $added tracks found. They are in the app, but saving them " +
                        "to Spotify failed: the log below says why."
                    else -> "Done. $added tracks with a known tempo were added across ${modes.size} modes."
                },
            )
        }
    }

    private suspend fun buildOne(
        mode: SessionMode,
        genres: List<String>,
        topArtists: List<SpotifyArtist>,
    ): List<Track> {
        _progress.value = BuildProgress(mode = mode, running = true)

        val existing = library.tracks.value.associateBy { it.id }
        val candidates = linkedMapOf<String, Track>()
        // Songs this mode's playlist already has are not worth finding again,
        // and the search starts where the last build of this mode stopped.
        // Without both, building a mode a second time found the same songs
        // and added nothing.
        val alreadySaved = runCatching { playlists?.urisFor(mode) }.getOrNull().orEmpty()
        val round = playlists?.nextRound(mode) ?: 0

        // Taste first. A mode built from artists the user already plays will
        // feel like theirs, which matters more than breadth. Spotify has
        // stopped returning genres for many artists, so when none of the top
        // artists carries any, they are all candidates and the tempo band
        // does the sorting instead.
        val tagged = topArtists.any { it.genres.isNotEmpty() }
        topArtists
            .filter { artist ->
                !tagged || artist.genres.any { tag -> genres.any { tag.contains(it) || it.contains(tag) } }
            }
            .take(if (tagged) 12 else 8)
            .forEach { artist ->
                if (!currentCoroutineContext().isActive) return emptyList()
                runCatching { api.artistTopTracks(artist) }
                    .getOrDefault(emptyList())
                    .forEach { track ->
                        if (track.uri !in alreadySaved) candidates[track.id] = track.copy(genres = artist.genres)
                    }
                delay(API_THROTTLE_MS)
            }

        // Then reach outwards, because a mode the user has no music for would
        // otherwise come back empty. Search returns ten at a time now, so a
        // few pages per genre stand in for what used to be one request.
        genres.take(4).forEach { genre ->
            if (!currentCoroutineContext().isActive) return emptyList()
            for (pageIndex in round * SEARCH_PAGES until (round + 1) * SEARCH_PAGES) {
                val found = runCatching { api.searchTracks(genre, pageIndex * SpotifyWebApi.SEARCH_PAGE) }
                    .getOrDefault(emptyList())
                found.forEach { track ->
                    if (track.id !in candidates && track.uri !in alreadySaved) {
                        candidates[track.id] = track.copy(genres = listOf(genre))
                    }
                }
                delay(API_THROTTLE_MS)
                if (found.isEmpty()) break
            }
        }

        var checked = 0
        var kept = 0
        val keepers = mutableListOf<Track>()

        for (candidate in candidates.values) {
            if (!currentCoroutineContext().isActive || kept >= TARGET_PER_MODE) break

            // Something already in the library with a known tempo costs nothing
            // to reuse, and the lookup is the expensive part.
            val known = existing[candidate.id]?.bpm
            val hit = if (known != null) null else runCatching { tempo.lookup(candidate) }.getOrNull()
            val bpm = known ?: hit?.bpm
            checked++

            if (bpm != null && fitsMode(bpm, mode)) {
                keepers += candidate.copy(
                    bpm = bpm,
                    analysisConfidence = 0.5,
                    genres = candidate.genres.ifEmpty { hit?.genres.orEmpty() },
                )
                kept++
            }

            _progress.value = BuildProgress(
                mode = mode,
                checked = checked,
                kept = kept,
                running = true,
            )

            if (known == null) delay(LOOKUP_THROTTLE_MS)
        }

        if (keepers.isNotEmpty()) library.mergeDiscovered(keepers)
        SpotifyLog.add("${mode.label}: kept $kept of $checked tracks checked")
        return keepers
    }

    /**
     * Whether a track can serve this mode, counting half and double time the
     * same way the selector does. A 150 BPM track is usable in a 75 BPM mode,
     * and refusing it here would throw away most of the library.
     */
    private fun fitsMode(bpm: Double, mode: SessionMode): Boolean =
        listOf(bpm, bpm / 2.0, bpm * 2.0).any {
            it >= mode.minMusicBpm - BAND_SLACK && it <= mode.maxMusicBpm + BAND_SLACK
        }

    /**
     * Go and find a few tracks near one specific tempo, right now.
     *
     * The session engine calls this when the selector comes up empty, which
     * is the moment the user actually notices a thin library: the music stops
     * and a message appears. Topping up in the background means the gap
     * closes on its own within a minute instead of needing the user to go
     * away and curate something.
     *
     * Deliberately small and narrow. This runs during a session, so it looks
     * for a handful of tracks around one tempo rather than rebuilding a pool.
     */
    fun topUp(targetBpm: Double, genres: List<String>) {
        if (topUpJob?.isActive == true) return
        if (System.currentTimeMillis() - lastTopUp < TOP_UP_COOLDOWN_MS) return
        lastTopUp = System.currentTimeMillis()

        topUpJob = scope.launch(Dispatchers.IO) {
            val seen = library.tracks.value.map { it.id }.toSet()
            val candidates = linkedMapOf<String, Track>()

            genres.take(3).forEach { genre ->
                if (!currentCoroutineContext().isActive) return@launch
                // A random page, so repeated top ups do not keep finding the
                // same ten tracks.
                runCatching { api.searchTracks(genre, offset = (0..9).random() * SpotifyWebApi.SEARCH_PAGE) }
                    .getOrDefault(emptyList())
                    .forEach { track ->
                        if (track.id !in seen) {
                            candidates[track.id] = track.copy(genres = listOf(genre))
                        }
                    }
                delay(API_THROTTLE_MS)
            }

            val keepers = mutableListOf<Track>()
            for (candidate in candidates.values) {
                if (!currentCoroutineContext().isActive || keepers.size >= TOP_UP_TARGET) break
                val hit = runCatching { tempo.lookup(candidate) }.getOrNull()
                if (hit != null && near(hit.bpm, targetBpm)) {
                    keepers += candidate.copy(bpm = hit.bpm, analysisConfidence = 0.5)
                }
                delay(LOOKUP_THROTTLE_MS)
            }

            if (keepers.isNotEmpty()) {
                library.mergeDiscovered(keepers)
                SpotifyLog.add("found ${keepers.size} more tracks near ${targetBpm.toInt()} BPM")
                // Into the playlist of every mode they suit, like a full build.
                SessionMode.entries.forEach { mode ->
                    val fitting = keepers.filter { t -> t.bpm?.let { fitsMode(it, mode) } == true }
                    if (fitting.isNotEmpty()) runCatching { playlists?.add(mode, fitting) }
                }
            } else {
                SpotifyLog.add("looked for more tracks near ${targetBpm.toInt()} BPM, found none")
            }
        }
    }

    /** Counting half and double time, the way the selector does. */
    private fun near(bpm: Double, target: Double): Boolean =
        listOf(bpm, bpm / 2.0, bpm * 2.0).any { kotlin.math.abs(it - target) <= TOP_UP_WINDOW }

    fun cancel() {
        job?.cancel()
        _progress.value = _progress.value.copy(running = false)
    }

    private companion object {
        const val TARGET_PER_MODE = 40
        const val BAND_SLACK = 6.0
        const val API_THROTTLE_MS = 120L
        const val SEARCH_PAGES = 4
        const val LOOKUP_THROTTLE_MS = 350L
        const val TOP_UP_TARGET = 6
        const val TOP_UP_WINDOW = 8.0

        /**
         * One top up a minute at most. Without this a mode with no matching
         * music would hammer both APIs for the whole session.
         */
        const val TOP_UP_COOLDOWN_MS = 60_000L
    }
}
