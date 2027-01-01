package com.music.spotui.play

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Playlist results from the phone's search source, for screens outside this package. */
object PlaylistSearch {
    data class Found(val id: String, val name: String, val owner: String, val image: String)

    suspend fun find(query: String): List<Found> = try {
        runInterruptible(Dispatchers.IO) {
            SearchApi.full(query, 20).playlists
                .map { Found(it.id, it.title, it.detail, it.image) }
                .filter { it.id.isNotBlank() }
                .distinctBy { it.id }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("PlaylistSearch", "search failed: $e")
        emptyList()
    }
}
