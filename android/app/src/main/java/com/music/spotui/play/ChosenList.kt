/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.spotui.play

import android.content.Context
import android.util.Log
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.hide.ChoiceStore
import com.music.spotui.hide.HiddenSongs
import com.music.spotui.library.BlockedArtists
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.local.LocalSong
import com.music.spotui.ui.repository.AppRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Something the listener chose to be played later, by the alarm or when a device connects: a playlist,
 * a smart playlist, an album, an artist, Liked Songs, the downloads, music files or a radio station.
 *
 * [id] is the address of a station and the id of a playlist or artist, [name] and [cover] are what is
 * shown, and [artist] is that of an album. For a folder of files [id] is its path.
 */
data class ChosenList(val kind: Kind, val id: String = "", val name: String = "", val artist: String = "", val cover: String = "") {
    enum class Kind { LIKED, DOWNLOADED, PLAYLIST, ALBUM, ARTIST, RADIO, FILES, FILES_ALBUM, FILES_ARTIST, FILES_FOLDER }

    /** An album plays in its order, everything else is mixed. */
    val inOrder: Boolean get() = kind == Kind.ALBUM || kind == Kind.FILES_ALBUM

    fun toJson(): String = JSONObject().put("kind", kind.name).put("id", id).put("name", name).put("artist", artist).put("cover", cover).toString()

    companion object {
        val LIKED = ChosenList(Kind.LIKED)

        /** The list in [text], or null when it holds none. */
        fun of(text: String?): ChosenList? = runCatching {
            val json = JSONObject(text!!)
            ChosenList(Kind.valueOf(json.getString("kind")), json.optString("id"), json.optString("name"), json.optString("artist"), json.optString("cover"))
        }.getOrNull()
    }
}

/** Finds the songs of a [ChosenList] without a page that shows them. */
object ChosenSongs {
    private const val TAG = "SpotishitChosen"

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface Songs {
        fun repository(): AppRepository
    }

    /**
     * The songs of [list] in its own order, without those the listener hid and without blocked artists.
     * A copy kept on the phone is enough. Empty when nothing was found within [patience] milliseconds.
     */
    suspend fun of(context: Context, list: ChosenList, patience: Long): List<SongsModel> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        try {
            if (list.kind == ChosenList.Kind.RADIO) return@withContext listOf(station(list))
            if (list.kind == ChosenList.Kind.DOWNLOADED) return@withContext getDownloadedEntries(app).map { it.first }
            if (list.isFiles) return@withContext files(LocalLibraryStore.songsForOnce(app), list).map(LocalSong::toSongsModel)
            val songs = withTimeoutOrNull(patience) {
                val answer = source(EntryPointAccessors.fromApplication(app, Songs::class.java).repository(), list)
                    .firstOrNull { it is Response.Success && it.data.isNotEmpty() }
                (answer as? Response.Success)?.data
            }.orEmpty()
            ChoiceStore.open(app)
            val shown = HiddenSongs.without(hiddenList(list), songs)
            if (list.kind == ChosenList.Kind.ARTIST) shown else shown.filterNot { BlockedArtists.keepsOut(app, it, null) }.ifEmpty { shown }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "${list.kind} not loaded", error)
            emptyList()
        }
    }

    private val ChosenList.isFiles get() = kind.name.startsWith(ChosenList.Kind.FILES.name)

    /** The music files among [songs] that [list] stands for. */
    internal fun files(songs: List<LocalSong>, list: ChosenList): List<LocalSong> = when (list.kind) {
        ChosenList.Kind.FILES -> songs
        ChosenList.Kind.FILES_ARTIST -> songs.filter { it.artist == list.name }
        ChosenList.Kind.FILES_FOLDER -> songs.filter { it.folderPath.ifBlank { it.folderName } == list.id }
        ChosenList.Kind.FILES_ALBUM -> {
            // Android can give an album another number, so its name and artist count.
            val albums = songs.filter { it.album == list.name }.groupBy { it.albumId }.values
            LocalLibraryStore.inAlbumOrder((albums.firstOrNull { album -> album.any { it.artist == list.artist } } ?: albums.firstOrNull()).orEmpty())
        }
        else -> emptyList()
    }

    /** [list] as the one entry of a queue that a radio station is. */
    fun station(list: ChosenList): SongsModel = SongsModel(
        id = list.id.hashCode() and 0x7fffffff,
        title = list.name.ifBlank { "Radio" },
        album = "Live radio",
        singer = list.artist,
        coverUri = list.cover,
        url = list.id,
    )

    private fun hiddenList(list: ChosenList): String = when (list.kind) {
        ChosenList.Kind.PLAYLIST -> HiddenSongs.playlist(list.id)
        ChosenList.Kind.ALBUM -> HiddenSongs.ANY_ALBUM
        else -> ""
    }

    private suspend fun source(repository: AppRepository, list: ChosenList): Flow<Response<List<SongsModel>>> = when (list.kind) {
        ChosenList.Kind.LIKED -> repository.provideJoinedLikedSongs()
        ChosenList.Kind.PLAYLIST -> repository.provideJoinedPlaylistSongs(list.id)
        ChosenList.Kind.ALBUM -> repository.provideAlbumSongs(list.name, list.artist)
        else -> repository.provideArtistSongs(list.name)
    }
}
