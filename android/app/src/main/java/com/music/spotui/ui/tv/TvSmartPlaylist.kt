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
package com.music.spotui.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.smart.SmartFromPhone
import com.music.spotui.smart.SmartPlaylist
import com.music.spotui.smart.SmartResults
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.readWhole
import com.music.spotui.ui.navigation.smartRoute
import com.music.spotui.ui.screens.songCount
import com.music.spotui.ui.smart.SmartFlow
import com.music.spotui.ui.smart.entry
import com.music.spotui.ui.smart.rememberSmartPlaylists
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The songs of the smart playlist that is open. A covered page is not composed, so they are held here
 * until the page is left: Back then finds the same rows at once.
 */
@Stable
internal class TvSmartSongs {
    private var id = ""
    private var songs by mutableStateOf<List<SongsModel>?>(null)

    fun of(list: String): List<SongsModel>? = songs.takeIf { id == list }

    fun show(list: String, found: List<SongsModel>) {
        id = list
        if (songs != found) songs = found
    }

    fun forget() {
        id = ""
        songs = null
    }
}

/**
 * The page of the smart playlist [id]: the songs that the paired phone found for it, or those that
 * this TV finds when the phone sent none. It is left through [onGone] when the playlist is deleted.
 */
@Composable
internal fun TvSmartPlaylistScreen(id: String, held: TvSmartSongs, chrome: TvDetailChrome, onGone: () -> Unit) {
    val list = rememberSmartPlaylists().firstOrNull { it.id == id }
    // The page keeps what it showed while it goes away.
    var shown by remember { mutableStateOf(list) }
    if (list != null && list != shown) shown = list
    if (list == null) LaunchedEffect(Unit) { onGone() }
    shown?.let { TvSmartPlaylistPage(it, held, chrome) }
}

@Composable
private fun TvSmartPlaylistPage(list: SmartPlaylist, held: TvSmartSongs, chrome: TvDetailChrome) {
    val context = LocalContext.current
    val arrived by SmartFromPhone.revision.collectAsState()
    LaunchedEffect(list.id, list.rules, list.shuffles, arrived) {
        if (held.of(list.id) == null) withContext(Dispatchers.IO) { SmartResults.kept(context, list) }?.let { held.show(list.id, it) }
        held.show(list.id, SmartResults.find(context, list))
    }
    val found = held.of(list.id)
    val songs = remember(found) { PlaybackTransitionGuard.withoutBlankRows(found.orEmpty()) }
    val cover = remember(found) { PlaylistEditLogic.serviceCover(SmartResults.coverOf(found.orEmpty())) }
    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) SongPlayer.prefetchSongs(songs, context, count = 12)
    }
    val canRefresh by produceState(false, list.id, list.rules, arrived) {
        value = withContext(Dispatchers.IO) { SmartFromPhone.canRefresh(context, list) }
    }
    var optionsOpen by remember { mutableStateOf(false) }
    val player = chrome.playerViewModel
    val source = PhoneList(list.name, smartRoute(list.id))
    val play = { player.startOrdered(songs, source)?.let { startTvTrack(context, it, 0, player::updateSongState) } ?: Unit }

    TvCollectionDetailScaffold(
        title = list.name,
        ownerName = Lang.t("Smart playlist"),
        ownerAvatar = "",
        subtitle = if (found == null) "" else songCount(songs.size),
        coverUri = cover.ifEmpty { PlaylistEditLogic.serviceCover(list.cover) },
        isLikedTile = false,
        isCircularArt = false,
        loading = found == null,
        songs = songs,
        chrome = chrome,
        onPlayAll = play,
        onShuffleAll = { player.startShuffled(songs, source)?.let { startTvTrack(context, it, 0, player::updateSongState) } },
        onPlayIndex = { index ->
            songs.getOrNull(index)?.let {
                player.updateQueue(songs)
                player.nameStartedList(source)
                startTvTrack(context, it, index, player::updateSongState)
            }
        },
        emptyText = "No songs yet",
        onOptions = { optionsOpen = true },
    )
    if (optionsOpen) {
        TvSmartOptionsDialog(
            name = list.name,
            onPlay = play.takeIf { songs.isNotEmpty() },
            onRefresh = { SmartFlow.change(context, list.id) { it.copy(shuffles = it.shuffles + 1) } }.takeIf { canRefresh },
            onDelete = { SmartFlow.delete(context, list) },
            onDismiss = { optionsOpen = false },
        )
    }
}

/** What can be done with a smart playlist on the TV. The rules are changed on the phone. */
@Composable
private fun TvSmartOptionsDialog(name: String, onPlay: (() -> Unit)?, onRefresh: (() -> Unit)?, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val rows = listOfNotNull(
        onPlay?.let { "Play" to it },
        onRefresh?.let { "Refresh" to it },
        "Delete playlist" to onDelete,
        "Close" to {},
    )
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        // The page behind the menu keeps its button as the control to return to.
        CompositionLocalProvider(LocalTvPageFocus provides null) {
            Column(
                modifier = Modifier
                    .width(420.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(ZiroSurface)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    Lang.name(name),
                    color = ZiroTextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 4.dp).readWhole(name, now = true),
                )
                rows.forEachIndexed { index, (label, act) ->
                    Box(if (index == 0) Modifier.focusRequester(first) else Modifier) {
                        TvDialogActionRow(label) {
                            onDismiss()
                            act()
                        }
                    }
                }
            }
        }
    }
}

/** The smart playlists as cards of Your Library, with the look of the other playlists. */
internal fun smartCards(lists: List<SmartPlaylist>, open: (id: String, name: String) -> Unit): List<TvLibraryCardItem> = lists.map { list ->
    val entry = list.entry()
    TvLibraryCardItem(
        key = "smart:${list.id}",
        title = entry.name,
        subtitle = entry.subtitle,
        imageUrl = entry.coverUri,
        category = "Playlists",
        onOpen = { open(list.id, list.name) },
    )
}
