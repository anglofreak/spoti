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

package com.music.spotui.ui.podcast

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.npv.Chapter
import com.music.spotui.podcast.npv.chapterAt
import com.music.spotui.podcast.npv.rememberEpisodeClock
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.EpisodeSaveRow
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOptionRow
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.episodeRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.screens.QueueSheetState
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.EpisodeViewModel
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding

/** The place in [chapters] of the one that plays, or -1. It is followed only while their episode is the current one. */
@Composable
internal fun rememberChapterNow(chapters: List<Chapter>, isCurrent: Boolean, playing: Boolean): Int {
    if (!isCurrent || chapters.isEmpty()) return -1
    val clock = rememberEpisodeClock(playing, 1_000L)
    val now by remember(chapters, clock) { derivedStateOf { chapterAt(chapters, clock.value)?.let { chapters.indexOf(it) } ?: -1 } }
    return now
}

/**
 * A chapter of an episode: its picture, name and length. The [current] one is in the accent. With [onMenu] it has
 * the three dots, and a long press opens the same menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChapterRow(chapter: Chapter, songId: Int, current: Boolean, playing: Boolean, onMenu: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button, onLongClick = onMenu, onClick = onClick)
            .padding(start = 16.dp, end = if (onMenu != null) 2.dp else 16.dp, top = 8.dp, bottom = 8.dp)
            .heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (chapter.image.isNotBlank()) {
            ResilientArtworkImage(
                url = chapter.image,
                modifier = Modifier.padding(end = 12.dp).size(48.dp, 27.dp).clip(LookUi.round(2f)),
                highRes = false,
                compact = true,
                contentDescription = "",
            )
        }
        Column(Modifier.weight(1f)) {
            BeatReactiveTrackTitle(
                text = chapter.title,
                songId = songId,
                subtitle = null,
                isCurrent = current,
                isPlaying = playing,
                color = ZiroTextPrimary,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
            )
            if (chapter.endMs > chapter.startMs) {
                Text(episodeMinutes(chapter.endMs - chapter.startMs), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1)
            }
        }
        if (onMenu != null) MarkButton(ArtistGlyphs.Dots, "More options", onMenu, tint = ZiroTextSecondary)
    }
}

/** The episode whose chapters are listed, as far as their menu names it. */
internal class ChapterOwner(val id: String, val title: String, val cover: String, val showId: String, val showName: String) {
    constructor(episode: EpisodeInfo) : this(episode.id, episode.title, episode.cover, episode.showId, episode.showName)
}

/**
 * What can be done with a [chapter] of [episode]. The way to the episode's page is offered where it is not open
 * already ([leadsToEpisode]). [onLeave] runs before another page opens.
 */
@Composable
internal fun ChapterMenu(
    chapter: Chapter,
    episode: ChapterOwner,
    navController: NavController,
    leadsToEpisode: Boolean = false,
    onLeave: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    fun leave(route: String) {
        onDismiss()
        onLeave()
        navController.navigate(route)
    }
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = { MenuSheetHeader(cover = chapter.image.ifBlank { episode.cover }, title = chapter.title, subtitle = Lang.name(episode.showName)) },
    ) {
        MenuOptionRow(MenuGlyphs.Share, "Share") {
            shareEpisode(episode.id, episode.title, episode.showName, chapter.image.ifBlank { episode.cover }, chapter.startMs)
            onDismiss()
        }
        EpisodeSaveRow(episode.id, onDismiss)
        if (episode.showId.isNotBlank()) MenuOptionRow(PodcastGlyphs.Podcast, "Go to podcast") { leave(showRoute(episode.showId, episode.showName)) }
        if (leadsToEpisode) MenuOptionRow(PodcastGlyphs.Podcast, "Go to episode") { leave(episodeRoute(episode.id, episode.title)) }
        MenuOptionRow(MenuGlyphs.Queue, "Go to Queue") {
            onDismiss()
            QueueSheetState.open()
        }
    }
}

/** The line that says where the chapters come from. */
@Composable
internal fun ChapterSource(fromDescription: Boolean, modifier: Modifier = Modifier) = Text(
    Lang.t(if (fromDescription) "Taken from the times in the episode description." else "These chapters are auto-generated."),
    color = ZiroTextSecondary,
    fontSize = 13.sp,
    lineHeight = 18.sp,
    modifier = modifier,
)

/** Every one of the [chapters], of which the one at [current] plays. */
@Composable
internal fun ChapterList(
    chapters: List<Chapter>,
    current: Int,
    songId: Int,
    playing: Boolean,
    fromDescription: Boolean,
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(bottom = 16.dp),
    onMenu: (Chapter) -> Unit,
    onPlay: (Chapter) -> Unit,
) = LazyColumn(state = rememberLazyListState((current - 2).coerceAtLeast(0)), contentPadding = padding, modifier = modifier) {
    item(key = "source") { ChapterSource(fromDescription, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
    itemsIndexed(chapters, key = { index, _ -> index }) { index, chapter ->
        ChapterRow(chapter, songId, index == current, playing, onMenu = { onMenu(chapter) }) { onPlay(chapter) }
    }
}

/** The page with every chapter of an episode, opened from the episode's own page, whose state it uses. */
@Composable
internal fun ChaptersScreen(navController: NavController, entry: NavBackStackEntry, episodeId: String) {
    val vm = episodePageModel(navController, entry)
    val context = LocalContext.current
    LaunchedEffect(episodeId) { vm.load(context, episodeId) }
    val episode by vm.episode.collectAsState()
    val extras by vm.extras.collectAsState()
    var menuOf by remember { mutableStateOf<Chapter?>(null) }
    val isCurrent = episode?.song?.id == vm.currentSongId.value
    val playing = isCurrent && vm.currentSongPlayingState.value
    val chapters = extras?.chapters.orEmpty()
    val now = rememberChapterNow(chapters, isCurrent, playing)
    Column(Modifier.fillMaxSize().background(AppBackground).statusBarsPadding()) {
        CentredBar(Lang.t("Chapters")) { navController.navigateUp() }
        if (chapters.isEmpty()) {
            if (extras?.loaded != true) Loader()
        } else {
            ChapterList(
                chapters, now, episode?.song?.id ?: 0, playing, extras?.chaptersFromDescription == true,
                Modifier.fillMaxSize(), pagePadding(bottom = bottomChromeInset() + 24.dp), onMenu = { menuOf = it },
            ) { vm.play(context, it.startMs) }
        }
    }
    val shown = episode
    menuOf?.let { chapter -> if (shown != null) ChapterMenu(chapter, ChapterOwner(shown), navController) { menuOf = null } }
}

/** The state of the episode's page below [entry], or a new one when another page is there. */
@Composable
internal fun episodePageModel(navController: NavController, entry: NavBackStackEntry): EpisodeViewModel {
    val below = remember(entry) { navController.previousBackStackEntry?.takeIf { it.destination.route.orEmpty().startsWith(Routes.Episode.route + "/") } }
    return hiltViewModel(below ?: entry)
}

/** The bar of a page that belongs to a podcast: the way back and the page's [title] in the middle. */
@Composable
internal fun CentredBar(title: String, onBack: () -> Unit) = Row(
    Modifier.fillMaxWidth().insidePage().height(56.dp).padding(horizontal = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    MarkButton(ArtistGlyphs.Back, "Back", onBack, tint = ZiroTextPrimary)
    Text(
        title,
        color = ZiroTextPrimary,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f).semantics { heading() },
    )
    Spacer(Modifier.size(48.dp))
}
