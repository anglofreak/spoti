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

package com.music.spotui.library

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.data.api.AlbumPageCache
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.play.PrivateSession
import com.music.spotui.ui.navigation.Routes

/**
 * When each playlist, album and artist of the Library was last played, for the order "Recents".
 *
 * The service orders its answers by what it knows, and songs that this app plays are not part of
 * that. The times of plays on this phone are therefore kept here. What the service newly puts at the
 * front of a list, because it was added or was played on another device, gets the current time, so it
 * stays in front as well. Private sessions are left out, as they are of the listening history.
 */
object LibraryRecents {
    private const val PREFS = "spotishit_desk"

    /** The widgets read the times under this name too (`WidgetState.saveLibrary`). */
    private const val TIME = "library_open_"
    private const val ORDER = "library_order_"

    private var read = false
    private var saved by mutableStateOf<Map<String, Long>>(emptyMap())

    /** The saved albums as last loaded, for lists that name an album without its id. */
    @Volatile
    private var albums: List<LibraryEntry> = emptyList()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The last play of each item, by its id. A composition that reads it follows the changes. */
    @Synchronized
    fun times(context: Context): Map<String, Long> {
        if (!read) {
            read = true
            saved = prefs(context).all.mapNotNull { (key, value) ->
                if (key.startsWith(TIME) && value is Long) key.removePrefix(TIME) to value else null
            }.toMap()
        }
        return saved
    }

    /** A song of [from] or [list] has started. */
    fun played(context: Context, from: SpotifyPlaybackContext?, list: PhoneList?) {
        val id = idOf(from, list) ?: return
        if (PrivateSession.active(context)) return
        val times = times(context)
        if (times[id] != null && times[id] == times.values.max()) return
        mark(context, listOf(id))
    }

    /** The Library's [entries] were loaded, in the order of the service. */
    fun loaded(context: Context, entries: List<LibraryEntry>) {
        val (playlists, albums) = entries.filter { it.spotifyId.length == ID_LENGTH }.partition { it.isPlaylist }
        this.albums = albums
        front(context, "playlists", playlists.map { it.spotifyId })
        front(context, "albums", albums.map { it.spotifyId })
    }

    /** The followed [artists] were loaded, in the order of the service. */
    fun loadedArtists(context: Context, artists: List<ArtistsModel>) = front(context, "artists", artists.map { it.id })

    /** Gives the current time to those of [ids] that moved forward since the [kind] was loaded last. */
    private fun front(context: Context, kind: String, ids: List<String>) {
        if (ids.isEmpty()) return
        val before = prefs(context).getString(ORDER + kind, null).orEmpty().split(' ')
        if (before == ids) return
        prefs(context).edit().putString(ORDER + kind, ids.joinToString(" ")).apply()
        movedForward(before, ids).takeIf { it.isNotEmpty() }?.let { mark(context, it) }
    }

    /**
     * The items of [now] that are new or stand further in front than in [before]. Lists that the account has
     * pinned stay first in both, so the first item alone does not tell. New items behind all known ones
     * are only more of the list.
     */
    internal fun movedForward(before: List<String>, now: List<String>): List<String> {
        val known = before.toHashSet()
        val shown = now.toHashSet()
        val rest = ArrayDeque(before.filter { it in shown })
        val moved = LinkedHashSet<String>()
        for (id in now.take(now.indexOfLast { it in known } + 1)) {
            while (rest.firstOrNull() in moved) rest.removeFirst()
            if (rest.firstOrNull() == id) rest.removeFirst() else moved += id
        }
        return moved.toList()
    }

    @Synchronized
    private fun mark(context: Context, ids: List<String>) {
        val now = System.currentTimeMillis()
        saved = times(context) + ids.associateWith { now }
        prefs(context).edit().apply { ids.forEach { putLong(TIME + it, now) } }.apply()
    }

    internal fun idOf(from: SpotifyPlaybackContext?, list: PhoneList?): String? {
        if (from != null) return if (from.kind == "playlist") from.id else HomeCache.LIKED_SONGS_ID
        val route = list?.route ?: return null
        val path = route.substringBefore('?')
        // Values are encoded, so an equals sign only ever follows the name of one.
        val id = Uri.decode(route.substringAfter("id=", "").substringBefore('&'))
        return when (path.substringBefore('/')) {
            Routes.Downloads.route -> HomeCache.DOWNLOADS_ID
            Routes.Smart.route -> path.substringAfter('/')
            Routes.Artist.route -> id.ifEmpty { null }
            Routes.Album.route -> id.takeIf { it.isNotEmpty() && AlbumPageCache.songOf(it) == null }
                ?: albums.singleOrNull { it.name.equals(list.name, ignoreCase = true) }?.spotifyId
            else -> null
        }
    }

    /** The length of the service's ids; the entries that the app adds itself have others. */
    private const val ID_LENGTH = 22

    /** Forgets what is held in memory. For tests. */
    internal fun reset() {
        read = false
        saved = emptyMap()
        albums = emptyList()
    }
}
