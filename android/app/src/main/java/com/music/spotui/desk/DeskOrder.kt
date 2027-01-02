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

package com.music.spotui.desk

import android.content.Context
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.preferences.getLibraryCustomOrder
import com.music.spotui.data.preferences.getLibraryOrderTime
import com.music.spotui.data.preferences.keepLibraryCustomOrder
import com.music.spotui.dj.DeskDj
import com.music.spotui.smart.SmartPlaylists
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The listener's own order of the library, shared with the linked computers as a list of addresses.
 * Whether the library is shown in that order is decided on each device.
 *
 * The phone's list names its rows by [com.music.spotui.ui.screens.LibraryUiItem.stableKey]. An address
 * that has no row here is kept in the list as it is, so it keeps its place and goes back unchanged.
 */
internal object DeskOrder {
    private const val MOST = 10_000
    private const val ENTRY = "entry:"
    private const val PLAYLIST = "spotify:playlist:"
    private const val ALBUM = "spotify:album:"
    private const val ARTIST = "artist:"
    private const val ARTIST_ADDRESS = "spotify:artist:"
    private const val SHOW = "show:"
    private const val SHOW_ADDRESS = "spotify:show:"
    private const val FOLDER = "folder:"
    private const val FOLDER_ADDRESS = "spotify:folder:"
    private const val SMART_ADDRESS = "spotishit:"
    private val CATALOG_ID = Regex("[A-Za-z0-9]{22}")

    /** The rows of the app itself. */
    private val OWN = mapOf(
        ENTRY + HomeCache.LIKED_SONGS_ID to "spotify:collection:tracks",
        ENTRY + HomeCache.DOWNLOADS_ID to "spotishit:downloaded",
        ENTRY + HomeCache.DRIVE_ID to "spotishit:drive",
        ENTRY + HomeCache.CACHED_ID to "spotishit:cached",
        ENTRY + DeskDj.LIBRARY_ID to "spotishit:dj",
    )
    private val OWN_ROWS = OWN.entries.associate { (row, address) -> address to row }

    /** Rises when a computer changed the order, for an open library. */
    val taken = MutableStateFlow(0)

    /** The order with the time of the listener's last change ([System.currentTimeMillis]), 0 without one. Not on the main thread. */
    fun answer(context: Context): JSONObject {
        if (HomeCache.library == null) HomeCache.hydrate(context)
        val albums = albums(context) + HomeCache.library.orEmpty().filter { !it.isPlaylist }.map { it.spotifyId }
        return JSONObject()
            .put("order", JSONArray(getLibraryCustomOrder(context).mapNotNull { address(it, albums) }))
            .put("at", getLibraryOrderTime(context))
    }

    /** Takes a computer's order, and the time it was changed at, when that is later than this phone's. Returns whether it was. */
    fun take(context: Context, body: JSONObject): Boolean {
        val list = body.optJSONArray("order") ?: return false
        val addresses = List(minOf(list.length(), MOST)) { list.optString(it) }.filter { it.length in 1..200 && '\n' !in it }.distinct()
        val changed = body.optLong("at")
        if (changed <= getLibraryOrderTime(context)) return false
        store(context).edit().putStringSet(ALBUMS, addresses.filter { it.startsWith(ALBUM) }.mapTo(HashSet()) { it.removePrefix(ALBUM) }).apply()
        keepLibraryCustomOrder(context, withOwn(addresses.map(::row), getLibraryCustomOrder(context)), changed)
        taken.value++
        return true
    }

    /** The address of the row [key], or null when only this phone has it. [albums] tells albums from playlists. */
    internal fun address(key: String, albums: Set<String>): String? {
        val id = key.substringAfter(':')
        return OWN[key] ?: when {
            key.startsWith("spotify:") || key.startsWith("spotishit:") -> key
            key.startsWith(FOLDER) -> FOLDER_ADDRESS + id
            key.startsWith(ENTRY) && SmartPlaylists.isId(id) -> SMART_ADDRESS + id
            !CATALOG_ID.matches(id) -> null
            key.startsWith(ENTRY) -> (if (id in albums) ALBUM else PLAYLIST) + id
            key.startsWith(ARTIST) -> ARTIST_ADDRESS + id
            key.startsWith(SHOW) -> SHOW_ADDRESS + id
            else -> null
        }
    }

    /** The row at [address], or the address itself. */
    internal fun row(address: String): String = OWN_ROWS[address] ?: when {
        address.startsWith(PLAYLIST) -> ENTRY + address.removePrefix(PLAYLIST)
        address.startsWith(ALBUM) -> ENTRY + address.removePrefix(ALBUM)
        address.startsWith(ARTIST_ADDRESS) -> ARTIST + address.removePrefix(ARTIST_ADDRESS)
        address.startsWith(SHOW_ADDRESS) -> SHOW + address.removePrefix(SHOW_ADDRESS)
        address.startsWith(FOLDER_ADDRESS) -> FOLDER + address.removePrefix(FOLDER_ADDRESS)
        address.startsWith(SMART_ADDRESS) && SmartPlaylists.isId(address.removePrefix(SMART_ADDRESS)) -> ENTRY + address.removePrefix(SMART_ADDRESS)
        else -> address
    }

    /** [rows] with the rows of [before] that have no address, each behind the one it stood behind. */
    internal fun withOwn(rows: List<String>, before: List<String>): List<String> {
        val all = rows.toMutableList()
        before.forEachIndexed { at, key ->
            if (key !in all && address(key, emptySet()) == null) all.add(if (at == 0) 0 else all.indexOf(before[at - 1]) + 1, key)
        }
        return all
    }

    private const val ALBUMS = "albums"

    /** The albums that a computer named, for when the library of the account is not at hand. */
    private fun albums(context: Context): Set<String> = store(context).getStringSet(ALBUMS, null).orEmpty()

    private fun store(context: Context) = context.getSharedPreferences("spotishit_desk_order", Context.MODE_PRIVATE)
}
