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

package com.music.spotui.hide

import android.content.Context
import com.metrolist.spotify.SpotifyCollection
import com.music.spotui.di.CurrentSongState

/**
 * Songs and playlists that do not count for what is recommended. The app's own suggestions leave
 * out what plays while the song or its playlist is excluded; the listening record of Replay keeps it.
 */
object TasteProfile {
    fun excludes(address: String): Boolean = address in ChoiceStore.now.value.excluded

    /** Whether the song [trackId] is excluded, or the list it plays from. */
    @JvmStatic
    fun leavesOut(trackId: String?): Boolean {
        val excluded = ChoiceStore.now.value.excluded
        if (excluded.isEmpty()) return false
        if (!trackId.isNullOrEmpty() && HiddenSongs.TRACK + trackId in excluded) return true
        val state = CurrentSongState.shared ?: return false
        if (HiddenSongs.of(state.startedFrom) !in excluded) return false
        // Autoplay's songs after the list are not from it. In a blend the song that begins is not the current one yet.
        val songs = state.queue.value
        val song = if (trackId.isNullOrEmpty()) songs.firstOrNull { it.id == state.songId.value } else songs.firstOrNull { it.spotifyTrackId == trackId }
        return song != null && !state.isRecommended(song.id)
    }

    /** Whether the song [trackId] itself is excluded, wherever it plays. */
    @JvmStatic
    fun songExcluded(trackId: String?): Boolean = !trackId.isNullOrEmpty() && excludes(HiddenSongs.TRACK + trackId)

    fun set(context: Context, address: String, excluded: Boolean) =
        Choices.set(context, SpotifyCollection.TASTE, Choice(address), excluded)
}
