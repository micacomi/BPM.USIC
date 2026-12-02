package com.bpmusic.mobile.hr

import kotlinx.coroutines.flow.Flow

data class HeartRateSample(
    val bpm: Double,
    val epochMillis: Long,
    /** 0 unknown, 1 low, 2 medium, 3 high. Mirrors Health Services accuracy. */
    val accuracy: Int = 0,
)

enum class SourceStatus { DISCONNECTED, CONNECTING, STREAMING, UNAVAILABLE }

/**
 * One interface, many watches. This is the most important abstraction in the
 * app: Wear OS, Huawei and a cheap BLE chest strap all look identical to the
 * rest of the codebase, and the mock lets you develop with no hardware at all.
 */
interface HeartRateSource {
    val id: String
    val displayName: String
    fun samples(): Flow<HeartRateSample>
    fun status(): Flow<SourceStatus>
    suspend fun isAvailable(): Boolean
}
