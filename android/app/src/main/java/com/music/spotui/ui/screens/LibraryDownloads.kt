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

package com.music.spotui.ui.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.data.api.AccountRequest
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.preferences.getIndexedDownloadEntries
import com.music.spotui.data.preferences.recognitionRevision
import com.music.spotui.downloads.DownloadedAlbums
import com.music.spotui.downloads.KeptDownloads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Which playlists and albums of the Library are downloaded, for their mark and for the filter "Downloaded". */
internal object LibraryDownloads {
    /** The ids of those entries, Liked Songs among them. */
    var ids by mutableStateOf<Set<String>>(emptySet())
        private set
    private var read = false

    fun holds(item: LibraryUiItem): Boolean = item is LibraryUiItem.Entry && item.value.spotifyId in ids

    /** Keeps [ids] up to date while a page of the Library is shown. */
    @Composable
    fun Follow() {
        val context = LocalContext.current.applicationContext
        val kept by KeptDownloads.changes.collectAsState()
        val files by recognitionRevision().collectAsState()
        LaunchedEffect(kept, files) {
            // While many songs arrive one after the other, the lists are looked at once.
            if (read) delay(400)
            ids = withContext(Dispatchers.IO) { downloaded(context) }
            read = true
        }
    }

    private fun downloaded(context: Context): Set<String> {
        val kept = KeptDownloads.all(context).map { if (it.kind == KeptDownloads.LIKED) HomeCache.LIKED_SONGS_ID else it.id }
        val account = AccountRequest(context)
        // A playlist that was downloaded once without being kept up to date.
        val once = KeptDownloads.declinedIds(context, KeptDownloads.PLAYLIST).associateWith { id ->
            HomeCache.storedPlaylistSongs(context, account.key, account.generation, id).orEmpty().map { it.spotifyTrackId }
        }
        val saved = getIndexedDownloadEntries(context).mapTo(HashSet()) { (song, _) -> song.spotifyTrackId }
        return kept.toSet() + wholeLists(once + DownloadedAlbums.noted(context), saved)
    }
}

/** The ids of those [lists] whose songs are all among the [saved] ones. */
internal fun wholeLists(lists: Map<String, List<String>>, saved: Set<String>): Set<String> =
    lists.filterValues { songs -> songs.isNotEmpty() && songs.all { it in saved } }.keys
