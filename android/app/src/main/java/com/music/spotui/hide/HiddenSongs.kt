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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.stream.Lang
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.update.AppNotice

/**
 * Songs the listener hid in one playlist or album. They stay in the list, faded, and are left out
 * when that list plays; everywhere else they play as before.
 *
 * A list is named by its catalog address. The player leaves hidden songs out of its queue
 * ([CurrentSongState.leaveOutHidden]), so shuffle, transitions and every other device that plays
 * the queue never meet them.
 */
object HiddenSongs {
    internal const val TRACK = "spotify:track:"
    internal const val PLAYLIST = "spotify:playlist:"
    internal const val ALBUM = "spotify:album:"

    /** Stands for an album whose id is not known. */
    const val ANY_ALBUM = "spotify:album"

    private val CATALOG_ID = Regex("[A-Za-z0-9]{22}")

    fun playlist(id: String): String = if (CATALOG_ID.matches(id)) PLAYLIST + id else ""

    fun album(id: String): String = if (CATALOG_ID.matches(id)) ALBUM + id else ""

    /** The list that [context] names, or "" when songs cannot be hidden in it. */
    fun of(context: SpotifyPlaybackContext?): String = if (context?.kind == "playlist") playlist(context.id) else ""

    /** The list that [context] or, for an album, [page] names; "" when songs cannot be hidden in it. */
    fun of(context: SpotifyPlaybackContext?, page: PhoneList?): String =
        of(context).ifEmpty { if (page?.route.orEmpty().startsWith("${Routes.Album.route}/")) ANY_ALBUM else "" }

    /** The list the queue of [state] was started from, or "". */
    fun listOf(state: CurrentSongState): String = of(state.startedFrom, state.phoneList)

    /** Whether [song] can be hidden: only songs of the catalog can. */
    fun canHide(song: SongsModel): Boolean = CATALOG_ID.matches(song.spotifyTrackId)

    /** Whether no song is hidden anywhere, as for most listeners. */
    val none: Boolean get() = ChoiceStore.now.value.hidden.isEmpty()

    /** The ids of the songs hidden in [list]. */
    fun hiddenIn(list: String): Set<String> = if (list.isEmpty()) emptySet() else ChoiceStore.now.value.hidden[list].orEmpty()

    fun isHidden(list: String, song: SongsModel): Boolean = song.spotifyTrackId in hiddenIn(list)

    /** [songs] without those hidden in [list]; the same list when there are none. */
    fun without(list: String, songs: List<SongsModel>): List<SongsModel> {
        val hidden = hiddenIn(list)
        return if (hidden.isEmpty() || songs.none { it.spotifyTrackId in hidden }) songs else songs.filterNot { it.spotifyTrackId in hidden }
    }

    /**
     * Whether [songs] has a song that plays from [list]. When all of them are hidden, a message says
     * so, as nothing starts then.
     */
    fun anyPlays(list: String, songs: List<SongsModel>): Boolean {
        val hidden = hiddenIn(list)
        if (hidden.isEmpty() || songs.any { it.spotifyTrackId !in hidden }) return true
        AppNotice.warning(Lang.t("Every song here is hidden"))
        return false
    }

    /** Hides the song [trackId] in [list], or shows it again. The player follows at once. */
    fun set(context: Context, list: String, trackId: String, hidden: Boolean) {
        if (list.isEmpty() || !CATALOG_ID.matches(trackId)) return
        // A song is on one album, so the album in which it is shown again needs no name.
        val named = if (list != ANY_ALBUM) list else {
            ChoiceStore.now.value.hidden.entries.firstOrNull { (key, songs) -> key.startsWith(ALBUM) && trackId in songs }?.key ?: return
        }
        Choices.set(context, SpotifyCollection.HIDDEN, Choice(TRACK + trackId, named), hidden)
        CurrentSongState.shared?.hiddenChanged(named, trackId, hidden)
    }
}
