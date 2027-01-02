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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Palette
import com.music.spotui.di.PhoneList
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.smart.SmartPlaylist
import com.music.spotui.smart.SmartResults
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackPlaylistTop
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MosaicArtwork
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.rememberDownloadedTrackIds
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIdsState
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.drive.rememberDriveList
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.smartRoute
import com.music.spotui.ui.screens.AddToPlaylistSheet
import com.music.spotui.ui.screens.AlbumHeader
import com.music.spotui.ui.screens.FollowShuffle
import com.music.spotui.ui.screens.ListFastScroller
import com.music.spotui.ui.screens.ListedSongs
import com.music.spotui.ui.screens.PLAYLIST_BAR_CLEARANCE
import com.music.spotui.ui.screens.PinnedToolChips
import com.music.spotui.ui.screens.PlaylistControlRow
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.screens.PlaylistOptionsSheet
import com.music.spotui.ui.screens.PlaylistSelectionBar
import com.music.spotui.ui.screens.PlaylistSort
import com.music.spotui.ui.screens.PlaylistSortSheet
import com.music.spotui.ui.screens.PlaylistSortStore
import com.music.spotui.ui.screens.PlaylistTool
import com.music.spotui.ui.screens.PlaylistToolChips
import com.music.spotui.ui.screens.PlaylistTopBar
import com.music.spotui.ui.screens.PrefetchPlaylistRows
import com.music.spotui.ui.screens.PreloadTrackRowArtwork
import com.music.spotui.ui.screens.TrackListRow
import com.music.spotui.ui.screens.collapseTools
import com.music.spotui.ui.screens.noMatches
import com.music.spotui.ui.screens.playCollectionFrom
import com.music.spotui.ui.screens.playOrToggleCollection
import com.music.spotui.ui.screens.playlistFindBarItem
import com.music.spotui.ui.screens.rememberFilteredRows
import com.music.spotui.ui.screens.rememberFindBarReveal
import com.music.spotui.ui.screens.rememberPlaylistCollapse
import com.music.spotui.ui.screens.rememberSongSelection
import com.music.spotui.ui.screens.rememberSorted
import com.music.spotui.ui.screens.songCount
import com.music.spotui.ui.screens.sortSheetStays
import com.music.spotui.ui.screens.spotifyDurationText
import com.music.spotui.ui.screens.trackRowMotion
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.ui.window.toWindowEdge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** The songs that the page of a smart playlist shows. They last as long as the page is in the back stack. */
internal class SmartPlaylistModel : ViewModel() {
    /** Null until the songs were found out for the first time. */
    var songs by mutableStateOf<List<SongsModel>?>(null)
        private set

    /**
     * Shows the last result of [list] at once and finds out the songs of today. A different result
     * takes its place when [calm] returns, so that no row moves under a finger.
     */
    suspend fun load(context: Context, list: SmartPlaylist, calm: suspend () -> Unit) {
        if (songs == null) withContext(Dispatchers.IO) { SmartResults.kept(context, list) }?.let { songs = it }
        val found = SmartResults.find(context, list)
        if (found == songs) return
        if (!songs.isNullOrEmpty()) calm()
        songs = found
    }
}

/**
 * The page of the smart playlist [id], laid out like the other lists: the collapsing top bar, the
 * find bar, the control row and the songs. The songs are found out each time the page is opened. It
 * closes when the playlist was deleted.
 */
@Composable
fun SmartPlaylistScreen(navController: NavController, id: String) {
    val list = rememberSmartPlaylists().firstOrNull { it.id == id }
    // The page keeps what it showed while it goes away.
    var shown by remember { mutableStateOf(list) }
    if (list != null && list != shown) shown = list
    if (list == null) LaunchedEffect(Unit) { navController.navigateUp() }
    Box(Modifier.fillMaxSize().themedBackground(AppBackground)) {
        shown?.let { SmartPlaylistPage(navController, it) }
    }
}

/** The number of [songs] and their length. Songs of the listening history have no length; with one of them only the number is given. */
internal fun factsOf(songs: List<SongsModel>): String {
    val length = if (songs.all { it.durationMs > 0 }) spotifyDurationText(songs) else ""
    return listOf(songCount(songs.size), length).filter { it.isNotBlank() }.joinToString(" \u2022 ")
}

@Composable
private fun SmartPlaylistPage(navController: NavController, playlist: SmartPlaylist) {
    val context = LocalContext.current
    val id = playlist.id
    val model: SmartPlaylistModel = viewModel(key = id) { SmartPlaylistModel() }
    val player: PlayerViewModel = hiltViewModel()
    //noinspection RememberReturnType
    remember { MosaicArtwork.install(context) }

    val listState = PlaybackPlaylistTop.rememberListState(id)
    val selection = rememberSongSelection(id)
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    var touched by remember { mutableStateOf(false) }
    LaunchedEffect(playlist.rules, playlist.shuffles) {
        model.load(context, playlist) {
            snapshotFlow { touched || listState.isScrollInProgress || selection.on || menuSong != null }.first { busy -> !busy }
        }
    }

    var sort by remember(id) { mutableStateOf(PlaylistSortStore.load(context, id)) }
    var sortOpen by rememberSaveable { mutableStateOf(false) }
    val found = model.songs ?: return Loader()
    val songs = rememberSorted(found, sort) ?: return Loader()
    if (sortOpen) {
        PlaylistSortSheet(
            current = sort,
            songs = found,
            onSelect = {
                sortOpen = sortSheetStays(sort, it)
                sort = it
                PlaylistSortStore.save(context, id, it)
            },
            onDismiss = { sortOpen = false },
        )
    }

    val query = rememberSaveable { mutableStateOf("") }
    val list = rememberFilteredRows(songs, sort.key(), query.value)
    val savedIds = rememberDownloadedTrackIds(songs)
    val offlineUnavailable = rememberOfflineUnavailableTrackIdsState(songs, savedIds)
    val downloaded = remember(songs, savedIds) { songs.isNotEmpty() && songs.all { savedIds?.contains(it.id) == true } }

    val cover = remember(found) { SmartResults.coverOf(found) }
    val plainCover = PlaylistEditLogic.serviceCover(cover)
    val palette = remember(id) { mutableStateOf(Palette.openingColors(plainCover)) }
    LaunchedEffect(plainCover) {
        if (plainCover.isNotEmpty()) Palette().extractCoverPalette(context, plainCover) { palette.value = it }
    }

    val shuffleMode = remember {
        mutableStateOf(SpotifyWebPlayer.spotifyShuffleMode.takeUnless { it == SpotifyShuffleMode.UNKNOWN } ?: SpotifyShuffleMode.OFF)
    }
    FollowShuffle(player, shuffleMode)
    val currentId = player.currentSongId.value
    val playing = player.currentSongPlayingState.value && songs.any { PlaybackTransitionGuard.isCurrent(it, currentId) }
    val source = PhoneList(playlist.name, smartRoute(id))
    val play: () -> Unit = { playOrToggleCollection(player, songs, source, context) }
    val facts = remember(songs) { factsOf(songs) }

    val findReveal = rememberFindBarReveal(listState, query)
    val collapse = rememberPlaylistCollapse(listState, "playlist-header")
    val toolScroll = rememberScrollState()
    val random = remember(playlist.rules) { playlist.criteria()?.isRandom == true }
    val tools = buildList {
        add(PlaylistTool(Lang.t("Edit rules"), MenuGlyphs.Sliders) { SmartFlow.step = SmartFlow.Step.Edit(playlist) })
        if (random) add(PlaylistTool(Lang.t("Refresh"), SmartGlyphs.Refresh) { SmartFlow.change(context, id) { it.copy(shuffles = it.shuffles + 1) } })
        if (songs.isNotEmpty()) {
            add(PlaylistTool(sort.label(), PlaylistGlyphs.Sort) { sortOpen = true })
            add(PlaylistTool(Lang.t("Select"), PlaylistGlyphs.Check, on = selection.on) { selection.switch() })
        }
    }
    PrefetchPlaylistRows(listState, list.songs, headerRows = 2)
    PreloadTrackRowArtwork(listState, list.songs, headerRows = 2)
    var optionsOpen by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<List<SongsModel>?>(null) }

    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) touched = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
            }
        },
    ) {
        LazyColumn(
            modifier = Modifier.toWindowEdge().fillMaxSize().nestedScroll(findReveal.connection),
            state = listState,
            contentPadding = pagePadding(bottom = bottomChromeInset() + 40.dp, toEdge = true),
        ) {
            PlaybackPlaylistUi.enter(query, palette.value)
            playlistFindBarItem(reveal = findReveal, queryState = query, paletteState = palette)
            item(key = "playlist-header") {
                AlbumHeader(
                    title = playlist.name,
                    coverUri = cover,
                    artists = emptyList(),
                    facts = facts,
                    palette = palette.value,
                    collapse = collapse,
                    onArtists = {},
                ) {
                    PlaylistControlRow(
                        songs = songs,
                        downloaded = downloaded,
                        playing = playing,
                        shuffleMode = shuffleMode.value,
                        onShuffleModeChange = { mode ->
                            SpotifyWebPlayer.setSpotifyShuffleMode(mode)
                            shuffleMode.value = mode
                        },
                        onDownload = { DownloadPanel.show(context, songs, savedIds, title = playlist.name) },
                        onShare = {},
                        onPlay = play,
                        collapse = collapse,
                        showShare = false,
                        drive = rememberDriveList(songs, playlist.name, plainCover),
                    )
                    PlaylistToolChips(tools, Modifier.padding(top = 14.dp, bottom = 10.dp).collapseTools(collapse), scroll = toolScroll)
                }
            }
            if (list.songs.isEmpty()) {
                if (query.value.isNotBlank()) {
                    noMatches(query.value, key = "no-results")
                } else {
                    item(key = "no-songs") {
                        Text(
                            Lang.t("No songs yet"),
                            Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
                            color = ZiroTextSecondary,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
            items(count = list.songs.size, key = { list.keys[it] }) { index ->
                val song = list.songs[index]
                Box(trackRowMotion(list.glide).then(selection.card(list.songs, index))) {
                    TrackListRow(
                        index = index,
                        song = song,
                        isCurrent = PlaybackTransitionGuard.isCurrent(song, currentId),
                        playing = player.currentSongPlayingState.value,
                        showSavedIn = true,
                        isDownloaded = savedIds?.contains(song.id) == true,
                        offlineUnavailable = song.id in offlineUnavailable.value,
                        onPlay = { playCollectionFrom(player, list.songs, index, source, context) },
                        onQueue = { player.addToQueue(song) },
                        onMenu = { menuSong = song },
                        selected = selection.mark(song),
                        selectReveal = selection::reveal,
                        onSelect = { selection.toggle(song) },
                    )
                }
            }
        }
        PinnedToolChips(collapse, tools, toolScroll)
        PlaylistTopBar(
            collapse = collapse,
            title = playlist.name,
            palette = palette.value,
            playing = playing,
            onBack = { navController.navigateUp() },
            onPlay = play,
            onMore = { optionsOpen = true },
        )
        ListFastScroller(
            listState = listState,
            rows = list.songs.size,
            leadItems = 2,
            top = PLAYLIST_BAR_CLEARANCE,
            bottom = bottomChromeInset(),
            listed = ListedSongs(list.songs, player.currentSongId),
        )
        PlaylistSelectionBar(
            visible = selection.hasSongs,
            canRemove = false,
            onClose = { selection.end() },
            onAddToPlaylist = { adding = selection.chosen(songs).filter { it.spotifyTrackId.isNotBlank() } },
            onAddToQueue = {
                player.addAllToQueue(selection.chosen(songs))
                selection.end()
            },
            onRemove = {},
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomChromeInset()),
        )
    }

    menuSong?.let { song -> SongOptionsSheet(song = song, navController = navController, context = context, onDismiss = { menuSong = null }) }
    adding?.let { chosen ->
        AddToPlaylistSheet(
            songs = chosen,
            fromId = null,
            fromRows = emptyList(),
            onDismiss = {
                adding = null
                selection.end()
            },
        )
    }
    if (optionsOpen) {
        val options = smartOptions(playlist)
        PlaylistOptionsSheet(
            cover = plainCover,
            title = playlist.name,
            subtitle = Lang.t("Smart playlist"),
            options = buildList {
                if (songs.isNotEmpty()) add(MenuOption(PlaylistGlyphs.Queue, Lang.t("Add to Queue")) { player.addAllToQueue(songs) })
                addAll(options)
            },
            extensionUri = "",
            onDismiss = { optionsOpen = false },
            kind = "local",
        )
    }
}
