package com.bpmusic.mobile.analysis

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import com.bpmusic.core.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Finds local audio files via MediaStore. No network, no uploads, ever. */
class LibraryScanner(private val context: Context) {

    suspend fun scan(): List<Track> = withContext(Dispatchers.IO) {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND " +
            "${MediaStore.Audio.Media.DURATION} > ?"
        val args = arrayOf(MIN_DURATION_MS.toString())

        val results = mutableListOf<Track>()
        context.contentResolver.query(
            collection, projection, selection, args,
            "${MediaStore.Audio.Media.TITLE} ASC",
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(collection, id)
                results += Track(
                    id = id.toString(),
                    uri = uri.toString(),
                    title = cursor.getString(titleCol) ?: "Unknown",
                    artist = cursor.getString(artistCol) ?: "Unknown",
                    durationMs = cursor.getLong(durationCol),
                    genres = emptyList(),
                )
            }
        }
        results
    }

    private companion object {
        const val MIN_DURATION_MS = 45_000L
    }
}
