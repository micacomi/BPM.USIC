package com.bpmusic.core

import kotlinx.serialization.Serializable

/** Something the listener did that says what they think of a track. */
enum class TasteEvent(val weight: Double) {
    /** Pressed like. The strongest positive signal there is. */
    LIKE(1.0),

    /** Let it play to the end without touching anything. Mild approval. */
    FINISHED(0.15),

    /** Skipped it within the first half minute: did not want this one. */
    EARLY_SKIP(-0.4),

    /** Skipped it later. Probably about the moment, not the music. */
    LATE_SKIP(-0.1),

    /** "Never again". Strong dislike, and the track itself is banned. */
    BAN(-1.5),
}

/** Everything learned, as it is saved. Kept small and readable on purpose. */
@Serializable
data class TasteData(
    val liked: Set<String> = emptySet(),
    val banned: Set<String> = emptySet(),
    /** Per artist, lower case. Positive means more of this, negative less. */
    val artists: Map<String, Double> = emptyMap(),
    /** Per genre tag, lower case. Same scale, learned at half strength. */
    val genres: Map<String, Double> = emptyMap(),
)

/**
 * What this listener likes, learned from what they do.
 *
 * Every like, skip, ban and song heard to the end nudges a score for the
 * track's artists and genres, so a like teaches the app about more than that
 * one song: another track by the same artist, or in the same genre, now
 * stands a better chance too, and a banned artist is quietly avoided.
 *
 * Taste never outranks tempo. [cost] is small next to the selector's tempo
 * cost and bounded both ways, so it decides between tracks that already fit
 * the heart rate and never makes the app play a liked song at the wrong
 * tempo. Banned tracks are the exception: they are never played at all.
 *
 * Pure Kotlin, no storage: the phone saves [data] and hands it back.
 */
class Taste(data: TasteData = TasteData()) {

    @Volatile var data: TasteData = data
        private set

    fun isLiked(trackId: String) = trackId in data.liked
    fun isBanned(trackId: String) = trackId in data.banned

    @Synchronized
    fun record(event: TasteEvent, track: Track) {
        val artists = data.artists.toMutableMap()
        val genres = data.genres.toMutableMap()
        for (artist in artistsOf(track)) {
            artists[artist] = ((artists[artist] ?: 0.0) + event.weight).coerceIn(-MAX_SCORE, MAX_SCORE)
        }
        for (genre in track.genres.map { it.lowercase() }.distinct()) {
            genres[genre] = ((genres[genre] ?: 0.0) + event.weight * GENRE_SHARE).coerceIn(-MAX_SCORE, MAX_SCORE)
        }
        data = data.copy(
            artists = artists,
            genres = genres,
            liked = if (event == TasteEvent.LIKE) data.liked + track.id else data.liked,
            banned = if (event == TasteEvent.BAN) data.banned + track.id else data.banned,
        )
    }

    /** Forgets everything learned. For erasure. */
    @Synchronized
    fun reset() {
        data = TasteData()
    }

    /** Takes a like back: the track is no longer liked and the nudge is undone. */
    @Synchronized
    fun unlike(track: Track) {
        if (track.id !in data.liked) return
        val artists = data.artists.toMutableMap()
        val genres = data.genres.toMutableMap()
        for (artist in artistsOf(track)) {
            artists[artist] = (artists[artist] ?: 0.0) - TasteEvent.LIKE.weight
        }
        for (genre in track.genres.map { it.lowercase() }.distinct()) {
            genres[genre] = (genres[genre] ?: 0.0) - TasteEvent.LIKE.weight * GENRE_SHARE
        }
        data = data.copy(artists = artists, genres = genres, liked = data.liked - track.id)
    }

    /**
     * How much to favour this track, in the selector's own units: negative is
     * preferred, positive avoided. Bounded so that taste only ever chooses
     * between tracks that already fit the tempo.
     */
    fun cost(track: Track): Double {
        val artistScores = artistsOf(track).mapNotNull { data.artists[it] }
        val genreScores = track.genres.mapNotNull { data.genres[it.lowercase()] }
        val artist = artistScores.maxByOrNull { kotlin.math.abs(it) } ?: 0.0
        val genre = if (genreScores.isEmpty()) 0.0 else genreScores.average()
        var cost = -(artist * ARTIST_WEIGHT + genre * GENRE_WEIGHT)
        if (track.id in data.liked) cost -= LIKED_BONUS
        return cost.coerceIn(-MAX_PREFERENCE, MAX_AVOIDANCE)
    }

    private fun artistsOf(track: Track): List<String> =
        track.artist.split(",", "&", " feat. ", " ft. ")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it != "unknown artist" }
            .distinct()

    companion object {
        /** Genre learning at half the strength of artist learning: tags are fuzzier. */
        const val GENRE_SHARE = 0.5

        /** No single artist or genre can run away with the score. */
        const val MAX_SCORE = 5.0

        const val ARTIST_WEIGHT = 0.02
        const val GENRE_WEIGHT = 0.012
        const val LIKED_BONUS = 0.02

        /**
         * The bounds. The selector's tempo cost for a track 5% off target is
         * about 0.05, so even full approval is worth less than a few percent
         * of tempo, and full disapproval pushes a track down without making
         * it unplayable when nothing else fits.
         */
        const val MAX_PREFERENCE = 0.06
        const val MAX_AVOIDANCE = 0.10
    }
}
