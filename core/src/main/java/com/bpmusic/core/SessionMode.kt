package com.bpmusic.core

import kotlinx.serialization.Serializable

/**
 * A session mode defines the musical tempo window the controller is allowed to
 * move inside, which genres to draw from, and whether the music FOLLOWS the
 * heart rate or LEADS it.
 */
@Serializable
enum class SessionMode(
    val label: String,
    /** Musical BPM at intensity 0.0 */
    val minMusicBpm: Double,
    /** Musical BPM at intensity 1.0 */
    val maxMusicBpm: Double,
    /** LEAD modes ignore HR rises and drive the user instead (sleep, wind-down). */
    val strategy: Strategy,
    val defaultGenres: List<String>,
) {
    WORKOUT(
        label = "Workout",
        minMusicBpm = 118.0,
        maxMusicBpm = 175.0,
        strategy = Strategy.FOLLOW,
        defaultGenres = listOf("techno", "metal", "rock", "drum and bass", "hardstyle"),
    ),
    FOCUS(
        label = "Focus",
        minMusicBpm = 85.0,
        maxMusicBpm = 115.0,
        strategy = Strategy.FOLLOW,
        defaultGenres = listOf("lo-fi", "ambient", "indie", "downtempo"),
    ),
    RECOVERY(
        label = "Recovery",
        minMusicBpm = 70.0,
        maxMusicBpm = 105.0,
        strategy = Strategy.FOLLOW,
        defaultGenres = listOf("indie pop", "pop", "soul", "lo-fi"),
    ),
    SLEEP(
        label = "Sleep",
        minMusicBpm = 48.0,
        maxMusicBpm = 80.0,
        strategy = Strategy.LEAD,
        defaultGenres = listOf("ambient", "lo-fi", "hi-fi", "neoclassical"),
    ),

    /**
     * High intensity intervals. The music sets the pace: a minute of work at
     * the top of the window, a minute of rest at the bottom, on repeat. Like
     * Sleep it leads rather than follows, but up and down instead of down.
     */
    INTERVAL(
        label = "Intervals",
        minMusicBpm = 100.0,
        maxMusicBpm = 165.0,
        strategy = Strategy.INTERVAL,
        defaultGenres = listOf("drum and bass", "techno", "hip hop", "house"),
    ),

    /**
     * Running to your stride: the music's beat matches your steps per minute,
     * counted by the watch. Runners land around 150 to 185, which is also
     * where most dance music sits.
     */
    RUN(
        label = "Run",
        minMusicBpm = 140.0,
        maxMusicBpm = 190.0,
        strategy = Strategy.CADENCE,
        defaultGenres = listOf("drum and bass", "pop", "hip hop", "rock"),
    );

    enum class Strategy { FOLLOW, LEAD, INTERVAL, CADENCE }
}
