package com.bpmusic.mobile.spotify

import com.bpmusic.core.Track
import org.json.JSONObject
import java.net.URLEncoder

data class SpotifyArtist(
    val id: String,
    val name: String,
    val genres: List<String>,
)

data class SpotifyPlaylist(
    val id: String,
    val name: String,
    val trackCount: Int,
    /**
     * Playlists Spotify makes itself: Daily Mix, Discover Weekly, Release Radar,
     * On Repeat and the editorial lists. Since November 2024 these return
     * nothing to newly registered applications, so they are shown but cannot
     * be imported.
     */
    val ownedBySpotify: Boolean,
    /** Made by this account. Other people's playlists may refuse to list their tracks. */
    val mine: Boolean,
)

/**
 * The thin slice of Spotify's catalogue this app needs.
 *
 * Deliberately not a full client, and written defensively, because Spotify
 * has been closing this API to small applications in steps:
 *
 *  - November 2024: audio-features (where tempo came from), recommendations
 *    (which took a target tempo) and Spotify's own playlists.
 *  - February 2026: the batch endpoints, artist top tracks, search pages
 *    larger than ten, and the old playlist tracks path.
 *
 * So each call that has a newer and an older form tries the newer one and
 * falls back, remembers which answered, and logs a refusal instead of
 * returning an empty list that looks like "you have no music".
 */
class SpotifyWebApi(private val http: SpotifyHttp) {

    @Volatile private var myId: String? = null
    @Volatile private var itemsPathWorks = true
    @Volatile private var batchArtistsWork = true
    @Volatile private var topTracksWork = true
    @Volatile private var meCreateWorks = true

    private suspend fun me(): String? {
        myId?.let { return it }
        val id = http.get("/me").json()?.optString("id")?.takeIf { it.isNotEmpty() }
        myId = id
        return id
    }

    suspend fun playlists(): List<SpotifyPlaylist> {
        val mine = me()
        val result = mutableListOf<SpotifyPlaylist>()
        var path: String? = "/me/playlists?limit=50"
        while (path != null) {
            val page = http.get(path).json() ?: break
            val items = page.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val id = item.optString("id")
                if (id.isEmpty()) continue
                val owner = item.optJSONObject("owner")?.optString("id").orEmpty()
                // The count moved from "tracks" to "items" along with the path.
                val total = item.optJSONObject("items")?.optInt("total")
                    ?: item.optJSONObject("tracks")?.optInt("total")
                    ?: 0
                result += SpotifyPlaylist(
                    id = id,
                    name = item.optString("name").ifEmpty { "Untitled playlist" },
                    trackCount = total,
                    ownedBySpotify = owner == SPOTIFY_OWNER,
                    mine = mine != null && owner == mine,
                )
            }
            path = nextPage(page)
        }
        return result
    }

    /** The user's Liked Songs, which is not a playlist and needs its own endpoint. */
    suspend fun savedTracks(limit: Int = MAX_TRACKS): List<Track> =
        pagedTracks("/me/tracks?limit=50", limit)

    suspend fun playlistTracks(playlistId: String, limit: Int = MAX_TRACKS): List<Track> {
        if (itemsPathWorks) {
            val first = http.get("/playlists/$playlistId/items?limit=50")
            if (first.ok) return pagedTracks("/playlists/$playlistId/items?limit=50", limit, first.json())
            // 404 or 400 means this server still speaks the old dialect.
            // 403 means the playlist itself is off limits, on either path.
            if (first.code == 403) return emptyList()
            itemsPathWorks = false
        }
        return pagedTracks("/playlists/$playlistId/tracks?limit=50", limit)
    }

    private suspend fun pagedTracks(first: String, limit: Int, firstPage: JSONObject? = null): List<Track> {
        val result = mutableListOf<Track>()
        // Spotify puts genres on the artist, never on the track, so the artist
        // ids are collected here and resolved afterwards.
        val artistOf = mutableMapOf<String, String>()

        var page: JSONObject? = firstPage ?: http.get(first).json()
        while (page != null && result.size < limit) {
            val items = page.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val entry = items.optJSONObject(i) ?: continue
                // The wrapped object was renamed from "track" to "item".
                val json = entry.optJSONObject("item") ?: entry.optJSONObject("track") ?: continue
                val track = toTrack(json) ?: continue
                result += track
                artistIdOf(json)?.let { artistOf[track.id] = it }
            }
            page = nextPage(page)?.let { http.get(it).json() }
        }

        val genres = artistGenres(artistOf.values)
        return result.map { track ->
            val tags = artistOf[track.id]?.let { genres[it] }.orEmpty()
            if (tags.isEmpty()) track else track.copy(genres = tags)
        }
    }

    /**
     * Genres for a set of artists.
     *
     * The batch endpoint did this fifty at a time. Where it is gone, the
     * artists with the most tracks are asked for one by one, up to a cap,
     * because a thousand single requests would take minutes and trip the rate
     * limit. Tracks that end up without tags get them from the tempo database
     * later, which also knows genres.
     */
    private suspend fun artistGenres(ids: Collection<String>): Map<String, List<String>> {
        if (ids.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, List<String>>()
        val distinct = ids.toSet()

        if (batchArtistsWork) {
            for (chunk in distinct.chunked(50)) {
                val answer = http.get("/artists?ids=${chunk.joinToString(",")}")
                if (!answer.ok) {
                    batchArtistsWork = false
                    break
                }
                val artists = answer.json()?.optJSONArray("artists") ?: continue
                for (i in 0 until artists.length()) {
                    val artist = artists.optJSONObject(i) ?: continue
                    result[artist.optString("id")] = genresOf(artist)
                }
            }
            if (batchArtistsWork) return result
        }

        val byFrequency = ids.groupingBy { it }.eachCount().entries
            .sortedByDescending { it.value }
            .map { it.key }
            .filter { it !in result }
            .take(MAX_SINGLE_ARTISTS)
        for (id in byFrequency) {
            val artist = http.get("/artists/$id").json() ?: break
            result[id] = genresOf(artist)
        }
        return result
    }

    private fun genresOf(artist: JSONObject): List<String> {
        val list = artist.optJSONArray("genres") ?: return emptyList()
        return (0 until list.length()).map { list.optString(it).lowercase() }.filter { it.isNotEmpty() }
    }

    /**
     * The artists this user actually listens to, which is the only
     * personalisation signal left now that recommendations are closed.
     */
    suspend fun topArtists(limit: Int = 50): List<SpotifyArtist> {
        val page = http.get("/me/top/artists?limit=$limit&time_range=medium_term").json()
            ?: return emptyList()
        val items = page.optJSONArray("items") ?: return emptyList()
        val result = mutableListOf<SpotifyArtist>()
        for (index in 0 until items.length()) {
            val artist = items.optJSONObject(index) ?: continue
            val id = artist.optString("id")
            if (id.isEmpty()) continue
            result += SpotifyArtist(id = id, name = artist.optString("name"), genres = genresOf(artist))
        }
        return result
    }

    /** An artist's best known tracks, by the dedicated endpoint or, without it, by search. */
    suspend fun artistTopTracks(artist: SpotifyArtist): List<Track> {
        if (topTracksWork) {
            val answer = http.get("/artists/${artist.id}/top-tracks")
            val items = answer.json()?.optJSONArray("tracks")
            if (items != null) {
                val result = mutableListOf<Track>()
                for (i in 0 until items.length()) {
                    items.optJSONObject(i)?.let(::toTrack)?.let { result += it }
                }
                return result
            }
            topTracksWork = false
        }
        return search("artist:\"${artist.name}\"", offset = 0)
    }

    /** Track search by genre, used to reach beyond what the user already plays. */
    suspend fun searchTracks(genre: String, offset: Int = 0): List<Track> =
        search("genre:\"$genre\"", offset)

    private suspend fun search(query: String, offset: Int): List<Track> {
        val q = URLEncoder.encode(query, "UTF-8")
        val page = http.get("/search?q=$q&type=track&limit=$SEARCH_PAGE&offset=$offset").json()
            ?: return emptyList()
        val items = page.optJSONObject("tracks")?.optJSONArray("items") ?: return emptyList()
        val result = mutableListOf<Track>()
        for (i in 0 until items.length()) {
            items.optJSONObject(i)?.let(::toTrack)?.let { result += it }
        }
        return result
    }

    // ---- writing playlists ---------------------------------------------------

    /**
     * Makes a private playlist in the user's account and returns its id.
     * Tries the current path, `/me/playlists`, and falls back to the older
     * `/users/{id}/playlists` for servers that still only take that one.
     */
    suspend fun createPlaylist(name: String, description: String): String? {
        val body = JSONObject()
            .put("name", name)
            .put("description", description)
            .put("public", false)
            .toString()
        if (meCreateWorks) {
            val answer = http.send("POST", "/me/playlists", body)
            if (answer.ok) return answer.json()?.optString("id")?.takeIf { it.isNotEmpty() }
            // Refused outright: no permission. The other path will not help.
            if (answer.code == 401 || answer.code == 403) return null
            meCreateWorks = false
        }
        val user = me() ?: return null
        return http.send("POST", "/users/$user/playlists", body)
            .json()?.optString("id")?.takeIf { it.isNotEmpty() }
    }

    /** True if it exists, false if Spotify says it does not, null if it could not be asked. */
    suspend fun playlistExists(playlistId: String): Boolean? {
        val answer = http.get("/playlists/$playlistId?fields=id")
        return when {
            answer.ok -> true
            answer.code == 404 -> false
            else -> null
        }
    }

    /**
     * Just the uris already in a playlist, so adding never duplicates. No
     * genre lookups, unlike [playlistTracks], since only the uri is needed.
     */
    suspend fun playlistUris(playlistId: String): Set<String>? {
        val result = mutableSetOf<String>()
        val base = if (itemsPathWorks) "items" else "tracks"
        var path: String? = "/playlists/$playlistId/$base?limit=50"
        var first = true
        while (path != null) {
            val answer = http.get(path)
            if (!answer.ok) {
                if (first && base == "items" && answer.code != 403) {
                    itemsPathWorks = false
                    return playlistUris(playlistId)
                }
                return if (first) null else result
            }
            first = false
            val page = answer.json() ?: break
            val items = page.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val entry = items.optJSONObject(i) ?: continue
                val json = entry.optJSONObject("item") ?: entry.optJSONObject("track") ?: continue
                json.optString("uri").takeIf { it.isNotEmpty() }?.let { result += it }
            }
            path = nextPage(page)
        }
        return result
    }

    /**
     * Puts a track in the user's Liked Songs. Needs the user-library-modify
     * permission, which connections made before it was added do not have:
     * those get a 403 here and the like still lands in the BPMusic · Liked
     * playlist. Tries the 2026 library path, then the older saved-tracks one.
     */
    suspend fun saveToLibrary(uri: String): Boolean {
        val encoded = URLEncoder.encode(uri, "UTF-8")
        val answer = http.send("PUT", "/me/library?uris=$encoded", null)
        if (answer.ok) return true
        if (answer.code == 401 || answer.code == 403) return false
        val id = uri.substringAfterLast(':')
        return http.send("PUT", "/me/tracks?ids=$id", null).ok
    }

    /** Appends tracks to a playlist, a hundred per request, which is Spotify's limit. */
    suspend fun addToPlaylist(playlistId: String, uris: List<String>): Boolean {
        for (chunk in uris.chunked(100)) {
            val body = JSONObject().put("uris", org.json.JSONArray(chunk)).toString()
            var answer = if (itemsPathWorks) http.send("POST", "/playlists/$playlistId/items", body) else null
            if (answer == null || (!answer.ok && answer.code != 403 && answer.code != 401)) {
                if (answer != null) itemsPathWorks = false
                answer = http.send("POST", "/playlists/$playlistId/tracks", body)
            }
            if (!answer.ok) return false
        }
        return true
    }

    private fun artistIdOf(json: JSONObject): String? =
        json.optJSONArray("artists")?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotEmpty() }

    private fun toTrack(json: JSONObject): Track? {
        // Playlists can hold podcast episodes, which have no tempo to match.
        val type = json.optString("type")
        if (type.isNotEmpty() && type != "track") return null
        val id = json.optString("id").takeIf { it.isNotEmpty() && it != "null" } ?: return null
        // Local files added to a Spotify playlist cannot be played through the API.
        if (json.optBoolean("is_local")) return null
        // Marked by Spotify as not playable for this account's country.
        if (json.has("is_playable") && !json.optBoolean("is_playable", true)) return null

        val artists = json.optJSONArray("artists")
        val names = mutableListOf<String>()
        for (i in 0 until (artists?.length() ?: 0)) {
            artists?.optJSONObject(i)?.optString("name")?.takeIf { it.isNotEmpty() }?.let { names += it }
        }

        return Track(
            id = "spotify:$id",
            uri = "spotify:track:$id",
            title = json.optString("name").ifEmpty { "Unknown" },
            artist = names.joinToString(", ").ifEmpty { "Unknown artist" },
            durationMs = json.optLong("duration_ms", 0L),
            // Filled in later by the tempo lookup. Spotify will not tell us.
            bpm = null,
        )
    }

    private fun nextPage(page: JSONObject): String? =
        page.optString("next").takeIf { it.isNotEmpty() && it != "null" }

    companion object {
        /** The most the search endpoint returns per request since 2026. */
        const val SEARCH_PAGE = 10
        private const val MAX_TRACKS = 2000
        private const val MAX_SINGLE_ARTISTS = 40
        private const val SPOTIFY_OWNER = "spotify"
    }
}

/** Spotify tracks are tagged by their uri scheme, so no model change is needed. */
val Track.isSpotify: Boolean get() = uri.startsWith("spotify:")
