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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.di.SongPlayer
import com.music.spotui.home.following.ChoiceLine
import com.music.spotui.home.following.EpisodeChoice
import com.music.spotui.home.following.EpisodeChoiceSheet
import com.music.spotui.home.following.EpisodeOrder
import com.music.spotui.home.following.NothingToShow
import com.music.spotui.home.following.openPart
import com.music.spotui.library.FindText
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.SavedEpisodes
import com.music.spotui.podcast.ShowOptions
import com.music.spotui.podcast.rememberDownloadedEpisodes
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.HeadingSpacing
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.PlayCircle
import com.music.spotui.ui.artist.keepsTaps
import com.music.spotui.ui.artist.readFirst
import com.music.spotui.ui.components.BarTitle
import com.music.spotui.ui.components.FAR
import com.music.spotui.ui.components.PAGE_HEAD
import com.music.spotui.ui.components.height
import com.music.spotui.ui.components.passed
import com.music.spotui.ui.components.scrolled
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.screens.FindRow
import com.music.spotui.ui.screens.rememberFindBarReveal
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.LocalPageEdges
import com.music.spotui.ui.window.drawToEdge
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding

/** The green behind the head of the page, how far down it reaches, and the height of the bar below the status bar. */
private val Backdrop = Color(0xFF1F5D4B)
private val BACKDROP = 211.dp
private val BAR = 52.dp

/**
 * The page of the account's "Your Episodes" in the layout of the official app: the number of episodes and
 * their length, a button for the settings of the list and one that plays it, and the episodes, which can
 * be filtered and sorted. Pulling the page down opens a field that finds episodes, as in a playlist.
 */
@Composable
internal fun YourEpisodesScreen(navController: NavController) {
    val context = LocalContext.current
    val player: PlayerViewModel = hiltViewModel()
    val open = openPart(SavedEpisodes.list)
    LaunchedEffect(SavedEpisodes.added) { if (SavedEpisodes.added > 0) open.again() }
    LaunchedEffect(open.items) { SavedEpisodes.tidyLater(context) }
    val episodes = open.items.orEmpty()
    val revision by PodcastProgress.revision.collectAsState()
    val downloaded = rememberDownloadedEpisodes()
    val progress = remember(episodes, revision) { episodes.associate { it.id to PodcastProgress.entry(context, it.id) } }
    var choice by rememberSaveable(stateSaver = EpisodeChoice.Kept) { mutableStateOf(EpisodeChoice(order = EpisodeOrder.ADDED)) }
    var choosing by remember { mutableStateOf(false) }
    val query = rememberSaveable { mutableStateOf("") }
    val shown = remember(episodes, progress, downloaded, choice, query.value) {
        val find = FindText(query.value)
        choice.of(episodes, progress, downloaded).filter { find.wordsIn(it.title + " " + it.showName + " " + it.description) }
    }
    val menu = rememberEpisodeMenu(navController)
    /** The episodes that play after one another: without the finished ones of a podcast for which the listener passes them over. */
    fun row(first: EpisodeInfo) = shown.filter { it.id == first.id || progress[it.id]?.played != true || ShowOptions.replays(context, it.showId) }
    val actions = EpisodeRowActions(
        open = { EpisodePages.open(navController, it, songsFrom(row(it), it)) },
        play = { playEpisode(row(it), it, player, navController) },
        queue = { player.addToQueue(it.song) },
        menu = menu,
    )
    val playing = remember(episodes) { derivedStateOf { episodes.any { it.song.id == player.currentSongId.value } && player.currentSongPlayingState.value } }

    val listState = rememberLazyListState()
    val reveal = rememberFindBarReveal(listState, query)
    val finding by remember { derivedStateOf { reveal.held() } }
    val status = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
    val top = status + BAR
    val edges = LocalPageEdges.current
    val filled = remember(finding) { { if (finding) 1f else passed(listState.scrolled(), listState.height(PAGE_HEAD), 0.06f, 0.24f) } }
    Box(
        Modifier.fillMaxSize().background(AppBackground).drawBehind {
            val gone = listState.scrolled().takeIf { it != FAR } ?: return@drawBehind
            drawToEdge(edges, Brush.verticalGradient(0f to Backdrop, 1f to AppBackground, startY = -gone, endY = BACKDROP.toPx() - gone))
        },
    ) {
        LazyColumn(
            state = listState,
            contentPadding = pagePadding(top = top, bottom = bottomChromeInset() + 24.dp),
            modifier = Modifier.fillMaxSize().nestedScroll(reveal.connection),
        ) {
            item(key = "find") { FindRow(reveal, query, "Find in playlist") }
            if (!finding) item(key = PAGE_HEAD) {
                Head(
                    open.items,
                    playing.takeIf { shown.isNotEmpty() },
                    onSettings = { navController.navigate(Routes.EpisodesSettings.route) },
                    onPlay = { if (playing.value) SongPlayer.togglePlayback() else shown.getOrNull(episodeToPlay(shown, progress))?.let(actions.play) },
                )
            }
            if (episodes.isEmpty()) {
                item(key = "none") {
                    if (open.items == null) NothingToShow(!open.failed, open.failed, "No podcasts to show right now", "", open::again) else Text(
                        Lang.t("Episodes you've collected live here."),
                        color = ZiroTextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 28.dp),
                    )
                }
                return@LazyColumn
            }
            if (!finding) item(key = "choice") { Box(Modifier.padding(top = 14.dp, bottom = 2.dp)) { ChoiceLine(choice) { choosing = true } } }
            if (shown.isEmpty()) item(key = "nothing") {
                Text(
                    Lang.t("Couldn't find any episodes."),
                    color = ZiroTextSecondary,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 64.dp),
                )
            }
            items(shown, key = { it.id }, contentType = { "episode" }) { episode ->
                EpisodeRow(
                    episode = episode,
                    entry = progress[episode.id],
                    isDownloaded = episode.song.url in downloaded,
                    isNew = false,
                    isCurrent = episode.song.id == player.currentSongId.value,
                    isPlaying = player.currentSongPlayingState.value,
                    actions = actions,
                    showName = true,
                )
            }
        }
        Box(
            Modifier
                .readFirst()
                .keepsTaps { filled() > 0.5f }
                .fillMaxWidth()
                .height(top)
                .drawBehind { drawToEdge(edges, SolidColor(BarGreen), alpha = filled()) }
                .insidePage()
                .padding(top = status),
        ) {
            ShadedMark(ArtistGlyphs.Back, "Back", { navController.navigateUp() }, Modifier.align(Alignment.CenterStart).padding(start = 10.dp)) { 1f - filled() }
            BarTitle(Lang.t("Your Episodes"), Modifier.align(Alignment.Center).padding(horizontal = 64.dp)) {
                if (finding) 1f else passed(listState.scrolled(), listState.height(PAGE_HEAD), 0.12f, 0.26f)
            }
        }
    }
    if (choosing) EpisodeChoiceSheet(choice, EpisodeOrder.entries, onSave = { choice = it }, onDismiss = { choosing = false })
}

/** The bar over the scrolled page: the green of the backdrop, darker. */
private val BarGreen = Color(0xFF133A2F)

/** The name of the list, how many [episodes] it holds and how long they are, and its two buttons. */
@Composable
private fun Head(episodes: List<EpisodeInfo>?, playing: State<Boolean>?, onSettings: () -> Unit, onPlay: () -> Unit) = Column(Modifier.fillMaxWidth()) {
    Text(
        Lang.t("Your Episodes"),
        color = ZiroTextPrimary,
        fontSize = 24.sp,
        lineHeight = 29.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = HeadingSpacing,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).semantics { heading() },
    )
    Text(
        episodes?.let(::amount).orEmpty(),
        color = ZiroTextSecondary,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        maxLines = 1,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).heightIn(min = 18.dp),
    )
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 20.dp, top = 8.dp).height(54.dp), verticalAlignment = Alignment.CenterVertically) {
        MarkButton(PodcastGlyphs.Gear, "Settings", onSettings, tint = ZiroTextSecondary, modifier = Modifier.offset(x = (-12).dp))
        Spacer(Modifier.weight(1f))
        playing?.let { PlayCircle(it.value, onPlay) }
    }
}

/** How many [episodes] there are, and how long they are together. */
internal fun amount(episodes: List<EpisodeInfo>): String = facts(
    if (episodes.size == 1) Lang.t("1 item") else Lang.format("{} items", episodes.size),
    episodes.sumOf { it.durationMs }.takeIf { it > 0L }?.let(::episodeMinutes).orEmpty(),
)
