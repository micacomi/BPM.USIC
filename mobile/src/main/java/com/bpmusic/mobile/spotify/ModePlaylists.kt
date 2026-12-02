package com.bpmusic.mobile.spotify

import android.content.Context
import com.bpmusic.core.SessionMode
import com.bpmusic.core.Track
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One real Spotify playlist per mode, in the user's own account: "BPMusic ·
 * Workout" and so on, filled with the tracks the pool builder found for it.
 *
 * Before this, "Build playlists" found music but kept it inside the app, so
 * nothing appeared in Spotify and the screen's name promised something it did
 * not do. Now the finds land somewhere the user can play them without this
 * app, share them, or tidy them by hand.
 *
 * Three rules:
 *  - Private. These are made for the user, not published on their profile.
 *  - Created once. The playlist's id is remembered per mode, and later finds
 *    are appended to it, never written into a second copy. If the user
 *    deletes it in Spotify, the next build makes a fresh one.
 *  - No duplicates. Only tracks not already in it are added.
 */
class ModePlaylists(context: Context, private val api: SpotifyWebApi) {

    private val prefs = context.getSharedPreferences("bpmusic_spotify_playlists", Context.MODE_PRIVATE)

    /** One write at a time, so two builds never create the same playlist twice. */
    private val lock = Mutex()

    fun nameFor(mode: SessionMode) = "BPMusic · ${mode.label}"

    /** Adds what is not there yet. Returns how many tracks were added. */
    suspend fun add(mode: SessionMode, tracks: List<Track>): Int = lock.withLock {
        // Slowest first, so the playlist itself plays as a gentle build.
        val uris = tracks
            .filter { it.isSpotify }
            .sortedBy { it.bpm ?: 0.0 }
            .map { it.uri }
            .distinct()
        if (uris.isEmpty()) return 0

        val id = playlistFor(mode) ?: run {
            SpotifyLog.add("could not make the ${nameFor(mode)} playlist")
            return 0
        }
        val existing = api.playlistUris(id).orEmpty()
        val missing = uris.filter { it !in existing }
        if (missing.isEmpty()) return 0

        if (!api.addToPlaylist(id, missing)) {
            SpotifyLog.add("could not add tracks to ${nameFor(mode)}")
            return 0
        }
        SpotifyLog.add("added ${missing.size} tracks to ${nameFor(mode)}")
        return missing.size
    }

    /**
     * What is already in this mode's playlist, without creating one. The
     * builder skips these, so building a mode again goes looking for songs
     * the playlist does not have yet instead of finding the same forty.
     */
    suspend fun urisFor(mode: SessionMode): Set<String> = lock.withLock {
        val id = prefs.getString(mode.name, null) ?: return emptySet()
        api.playlistUris(id).orEmpty()
    }

    /**
     * Which round of searching this build of the mode is. Each round reads
     * the next pages of results, so every rebuild reaches further than the
     * one before. Spotify's search stops at offset 1000, so after that it
     * wraps round to the start, where skipping known songs keeps it useful.
     */
    fun nextRound(mode: SessionMode): Int {
        val key = "round_${mode.name}"
        val round = prefs.getInt(key, 0)
        prefs.edit().putInt(key, (round + 1) % MAX_ROUNDS).apply()
        return round
    }

    private companion object {
        /** Four pages of ten per round: 25 rounds reach Spotify's 1000 limit. */
        const val MAX_ROUNDS = 25
        const val LIKED_KEY = "liked"
        const val LIKED_NAME = "BPMusic · Liked"
    }

    /**
     * A liked track: into Liked Songs where the connection allows it, and
     * always into a "BPMusic · Liked" playlist, which only needs the
     * permission every connection already has.
     */
    suspend fun saveLiked(track: Track) {
        if (!track.isSpotify) return
        val library = runCatching { api.saveToLibrary(track.uri) }.getOrDefault(false)
        lock.withLock {
            val id = playlistFor(LIKED_KEY, LIKED_NAME, "Songs you liked while BPMusic was playing.")
            val inPlaylist = id != null && (track.uri in api.playlistUris(id).orEmpty() || api.addToPlaylist(id, listOf(track.uri)))
            SpotifyLog.add(
                "liked ${track.title}: " +
                    (if (library) "in Liked Songs, " else "") +
                    (if (inPlaylist) "in $LIKED_NAME" else "could not save to $LIKED_NAME")
            )
        }
    }

    private suspend fun playlistFor(mode: SessionMode): String? = playlistFor(
        mode.name,
        nameFor(mode),
        "${mode.minMusicBpm.toInt()} to ${mode.maxMusicBpm.toInt()} bpm. " +
            "Picked by BPMusic to match your heart in ${mode.label.lowercase()} mode.",
    )

    private suspend fun playlistFor(key: String, name: String, description: String): String? {
        prefs.getString(key, null)?.let { saved ->
            // Only a definite "gone" makes a new one. A network hiccup must
            // not leave the user with BPMusic · Workout (2), (3), (4).
            if (api.playlistExists(saved) != false) return saved
        }
        val id = api.createPlaylist(name, description) ?: return null
        prefs.edit().putString(key, id).apply()
        SpotifyLog.add("made the $name playlist")
        return id
    }
}
