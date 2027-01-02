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
package com.music.spotui.ui.smart

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.metrolist.spotify.SpotifyFolders
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.library.FolderTree
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.smart.SmartPlaylist
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.stream.Lang

/**
 * The smart playlists for a page that lists them, read again after each change and for another
 * account, which has other pictures. Without one there is no file to read.
 */
@Composable
internal fun rememberSmartPlaylists(): List<SmartPlaylist> {
    val context = LocalContext.current
    val revision by SmartPlaylists.revision.collectAsState()
    var accounts by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val changed = Runnable { accounts++ }
        HomeCache.addRetireListener(changed)
        onDispose { HomeCache.removeRetireListener(changed) }
    }
    return remember(revision, accounts) { SmartPlaylists.all(context) }
}

/** The smart playlist as a row of Your Library. */
internal fun SmartPlaylist.entry(): LibraryEntry =
    LibraryEntry(id, name, Lang.t("Smart playlist"), PlaylistEditLogic.serviceCover(cover), isPlaylist = true)

/** [entries] of the Library with the smart playlists behind the app's own entries. */
internal fun withSmart(entries: List<LibraryEntry>, smart: List<SmartPlaylist>): List<LibraryEntry> {
    if (smart.isEmpty()) return entries
    val at = entries.indexOfLast { it.spotifyId in OWN } + 1
    return entries.subList(0, at) + smart.map { it.entry() } + entries.subList(at, entries.size)
}

/** The Library for a list outside of the app's pages, such as the car's: the smart playlists follow the others. Blocking. */
internal fun withSmart(context: Context, entries: List<LibraryEntry>): List<LibraryEntry> =
    entries + SmartPlaylists.all(context).map { it.entry() }

/**
 * The folders with the smart playlists in them. Those lie on this phone only, so they are added to
 * what is shown and never to the list that the account has. One whose folder is gone is in none.
 */
internal fun FolderTree.with(smart: List<SmartPlaylist>): FolderTree {
    val inside = smart.filter { folder(it.folder.ifEmpty { null }) != null }.groupBy { it.folder }
    if (inside.isEmpty()) return this
    return FolderTree.build(uris.flatMap { uri -> listOf(uri) + inside[SpotifyFolders.startId(uri)].orEmpty().map { "spotify:playlist:${it.id}" } })
}

private val OWN = setOf(HomeCache.LIKED_SONGS_ID, HomeCache.DOWNLOADS_ID, HomeCache.CACHED_ID, HomeCache.DRIVE_ID)
