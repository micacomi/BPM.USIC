package com.bpmusic.mobile.data

import android.content.Context
import com.bpmusic.core.UserProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Profile and heart rate baseline live in the app's private storage and never
 * leave the device. Resting HR and a health questionnaire are special-category
 * personal data under GDPR and the Serbian ZZPL; keeping them local is the
 * single biggest compliance shortcut available to you.
 */
class ProfileStore(context: Context) {

    private val file = File(context.filesDir, "profile.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private val _profile = MutableStateFlow(load())
    val profile: StateFlow<UserProfile> = _profile

    private fun load(): UserProfile = runCatching {
        if (file.exists()) json.decodeFromString<UserProfile>(file.readText())
        else UserProfile()
    }.getOrDefault(UserProfile())

    suspend fun update(transform: (UserProfile) -> UserProfile) = withContext(Dispatchers.IO) {
        val updated = transform(_profile.value)
        _profile.value = updated
        runCatching { file.writeText(json.encodeToString(UserProfile.serializer(), updated)) }
        Unit
    }

    /** Right to erasure, one button. */
    suspend fun wipe() = withContext(Dispatchers.IO) {
        file.delete()
        _profile.value = UserProfile()
    }
}
