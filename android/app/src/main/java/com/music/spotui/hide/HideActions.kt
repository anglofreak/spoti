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
import android.net.Uri
import com.music.spotui.data.api.AlbumPageCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.ui.screens.isPersonalPlaylist
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind

/** What the rows, the marks and the sheet of hidden songs do, with the messages that offer to take a choice back. */
internal object HideActions {
    /** A name longer than this does not fit beside the button of a message. */
    private const val ROOM_BESIDE_UNDO = 26

    /**
     * Hides [song] in [list], which is called [name]. A list made for the listener opens the sheet
     * that also offers not to suggest the song elsewhere; it needs an account to tell.
     */
    fun hide(context: Context, list: String, song: SongsModel, name: String) {
        val app = context.applicationContext
        HiddenSongs.set(app, list, song.spotifyTrackId, hidden = true)
        if (isPersonalPlaylist(list.removePrefix(HiddenSongs.PLAYLIST)) && list.startsWith(HiddenSongs.PLAYLIST) && Choices.hasAccount(app)) {
            HiddenSongSheet.open(list, song)
            return
        }
        val named = if (name.isBlank()) "" else Lang.format("Hidden in {}", name)
        val plain = Lang.t(if (list.startsWith(HiddenSongs.ALBUM)) "Hidden in this album" else "Hidden in this playlist")
        undoable(if (named.isNotEmpty() && named.length <= ROOM_BESIDE_UNDO) named else plain) { show(app, list, song) }
    }

    /** Shows [song] in [list] again; the list itself says so. */
    fun show(context: Context, list: String, song: SongsModel) = HiddenSongs.set(context, list, song.spotifyTrackId, hidden = false)

    /** Asks not to suggest [song] anywhere for 30 days. The song stays hidden in [list] when that is taken back. */
    fun snooze(context: Context, list: String, song: SongsModel) {
        val app = context.applicationContext
        Choices.snooze(app, song.spotifyTrackId, list, snoozed = true)
        undoable(Lang.t("Not suggested for 30 days")) { Choices.snooze(app, song.spotifyTrackId, list, snoozed = false) }
    }

    /** Says that the recommendation [address] is not wanted; its card leaves Home. */
    fun notInterested(context: Context, address: String) {
        val app = context.applicationContext
        Choices.notInterested(app, address, chosen = true)
        undoable(Lang.t("We'll recommend less of this")) { Choices.notInterested(app, address, chosen = false) }
    }

    /** Leaves the song or playlist [address] out of the taste profile, or takes it in again. Its effect shows nowhere, so a message says it. */
    fun exclude(context: Context, address: String, excluded: Boolean) {
        TasteProfile.set(context.applicationContext, address, excluded)
        AppNotice.success(Lang.t(if (excluded) "Excluded from your taste profile" else "Included in your taste profile"))
    }

    /**
     * The list that [song], which plays now, can be hidden in, or "". Songs that were added by hand or by
     * Autoplay do not come from the list, and in a playlist of their own listeners remove songs instead.
     */
    fun listOfPlaying(state: CurrentSongState?, song: SongsModel?): String {
        if (state == null || song == null || !HiddenSongs.canHide(song)) return ""
        val list = when (val from = HiddenSongs.listOf(state)) {
            "" -> ""
            HiddenSongs.ANY_ALBUM -> albumOf(state.phoneList?.route.orEmpty(), song)
            else -> from.takeIf { PlaylistEdit.knownRole(it.removePrefix(HiddenSongs.PLAYLIST))?.canEdit != true }.orEmpty()
        }
        return if (list.isEmpty() || state.isRecommended(song.id) || PlaybackQueue.playsAdded(state)) "" else list
    }

    /** The album whose page is [route], from which [song] plays; "" while its id is not known. */
    private fun albumOf(route: String, song: SongsModel): String {
        val page = Uri.parse("app://$route")
        HiddenSongs.album(page.getQueryParameter("id").orEmpty()).ifEmpty { null }?.let { return it }
        val name = page.lastPathSegment.orEmpty()
        val kept = AlbumPageCache.get(name, page.getQueryParameter("artist").orEmpty(), AlbumPageCache.ofSong(song.spotifyTrackId))
        return HiddenSongs.album(kept?.details?.id.orEmpty())
    }

    private fun undoable(text: String, undo: Runnable) =
        AppNotice.show(text, AppNoticeKind.SUCCESS, AppNotice.LONG_MS, Lang.t("Undo"), undo)
}
