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

package com.music.spotui.ui.artist

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.music.spotui.codes.SpotifyCodeState
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.library.AiArtists
import com.music.spotui.library.BlockedArtists
import com.music.spotui.library.FollowedArtists
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MenuOptionRows
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.extensions.OrpheonMenuEntries
import com.music.spotui.ui.screens.LibraryPins
import com.music.spotui.ui.screens.LibraryUiItem
import com.music.spotui.ui.screens.isPinnedItem
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The options of an artist: the rows of the official app in its order, then pinning and the rows of
 * extensions. An artist can be pinned while they are followed, because only then Your Library has a
 * row for them.
 */
@Composable
internal fun ArtistMenuSheet(artist: ArtistsModel, onRadio: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val row = LibraryUiItem.Artist(artist)
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = artist.coverUri,
                title = artist.name,
                subtitle = "",
                round = true,
                artwork = if (artist.coverUri.isBlank()) ({ ArtistInitial(artist.name) }) else null,
            )
        },
    ) {
        // What the rows depend on is read here, in the sheet's own content: an answer that comes while the
        // sheet is composed for the first time would otherwise not reach it.
        val following by rememberFollowing(artist.id)
        val blocked = rememberBlocked(artist.id, artist.name)
        val options = buildList {
            add(MenuOption(MenuGlyphs.Share, Lang.t("Share")) { shareArtist(context, artist) })
            add(followOption(context, artist, following))
            add(
                MenuOption(MenuGlyphs.MinusCircle, Lang.t(if (blocked) "Allow to play this artist" else "Don't play this artist")) {
                    BlockedArtists.set(context, artist.id, artist.name, !blocked)
                },
            )
            if (rememberKeptOut(artist.id)) {
                add(MenuOption(MenuGlyphs.PlusCircle, Lang.t("Allow this artist")) { AiArtists.allow(context, artist.id, artist.name) })
            }
            add(MenuOption(MenuGlyphs.Radio, Lang.t("Go to artist radio"), onClick = onRadio))
            add(MenuOption(MenuGlyphs.Jam, Lang.t("Listen together")) { com.music.spotui.room.RoomUi.show(context) })
            add(
                MenuOption(MenuGlyphs.Code, Lang.t("Show Spotify Code")) {
                    SpotifyCodeState.show("spotify:artist:${artist.id}", artist.name, "", artist.coverUri)
                },
            )
            if (following) {
                val pinned = isPinnedItem(row)
                add(
                    MenuOption(
                        MenuGlyphs.Pin,
                        Lang.t(if (pinned) "Unpin artist" else "Pin artist"),
                        tint = if (pinned) ZiroRed else null,
                    ) { LibraryPins.togglePin(context, row) },
                )
            }
        }
        MenuOptionRows(options, onDismiss)
        OrpheonMenuEntries(
            kind = "artist",
            uri = "spotify:artist:${artist.id}",
            title = artist.name,
            subtitle = row.subtitle,
            onDone = onDismiss,
        )
    }
}

/** The row that follows [artist], or that ends it: the same change as the Follow button of the page. */
internal fun followOption(context: Context, artist: ArtistsModel, following: Boolean): MenuOption = MenuOption(
    if (following) MenuGlyphs.Cross else MenuGlyphs.PersonPlus,
    Lang.t(if (following) "Stop Following" else "Follow"),
) { FollowedArtists.set(context, artist.id, artist.name, !following) }

/** Opens the share sheet for [artist], or for a [page] below it. */
internal fun shareArtist(context: Context, artist: ArtistsModel, page: String = "") {
    com.music.spotui.share.ShareSheet.openItem(
        kind = com.music.spotui.share.ShareTarget.KIND_ARTIST,
        title = artist.name,
        subtitle = Lang.t("Artist"),
        coverUrl = artist.coverUri,
        link = "https://open.spotify.com/artist/${artist.id}$page",
    )
}

/** Whether the listener has said not to play the artist, now and after every change. */
@Composable
internal fun rememberBlocked(artistId: String, name: String): Boolean {
    BlockedArtists.all.collectAsState().value
    return BlockedArtists.isBlocked(LocalContext.current, artistId, name)
}

/** Whether the artist's songs stay out of what the app chooses, because a community list names them (see [AiArtists]). */
@Composable
private fun rememberKeptOut(artistId: String): Boolean {
    val context = LocalContext.current
    if (!AiArtists.isOn(context)) return false
    val allowed = AiArtists.allowed(context).collectAsState().value
    val named by produceState(false, artistId) { value = withContext(Dispatchers.IO) { AiArtists.names(context, artistId) } }
    return named && "spotify:artist:$artistId" !in allowed.orEmpty()
}

/** The first letter of [name], in place of a picture that the artist does not have. */
@Composable
private fun ArtistInitial(name: String) {
    Box(Modifier.fillMaxSize().background(ZiroTextPrimary.copy(alpha = 0.09f)), contentAlignment = Alignment.Center) {
        Text(Lang.name(initialOf(name)), color = ZiroTextPrimary, fontSize = 32.sp, fontWeight = FontWeight.Bold)
    }
}

/** The first letter or digit of [name], as a whole character of its script. */
internal fun initialOf(name: String): String {
    var at = 0
    while (at < name.length) {
        val point = name.codePointAt(at)
        if (Character.isLetterOrDigit(point)) return String(Character.toChars(Character.toUpperCase(point)))
        at += Character.charCount(point)
    }
    return name.take(1)
}
