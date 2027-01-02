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
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.home.following.FollowingFeed
import com.music.spotui.home.following.NothingToShow
import com.music.spotui.home.following.openPart
import com.music.spotui.podcast.BegunEpisodes
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.rememberDownloadedEpisodes
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.pagePadding

/**
 * "New Episodes" of the Library, in the layout of the official app: the episodes the listener is in the middle
 * of, and below them the latest ones of the followed podcasts that were not started. A check marks an episode
 * as played, which takes it off the page.
 */
@Composable
internal fun NewEpisodesScreen(navController: NavController) {
    val context = LocalContext.current
    val player: PlayerViewModel = hiltViewModel()
    val open = openPart(FollowingFeed.episodes)
    val latest = open.items.orEmpty()
    val revision by PodcastProgress.revision.collectAsState()
    val fresh = remember(latest, revision) { latest.filter { episode -> PodcastProgress.entry(context, episode.id).let { it == null || !it.played && it.positionMs <= 0L } } }
    val begunIds = remember(revision, open.items) { BegunEpisodes.ids(context) }
    var begun by remember { mutableStateOf<List<EpisodeInfo>?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(begunIds) {
        val found = BegunEpisodes.of(context, begunIds)
        // They come above what is shown already, and a list keeps its place there.
        if (!listState.canScrollBackward) listState.requestScrollToItem(0)
        begun = found
    }
    // An episode marked as played leaves at once, and the next one takes its place, before the list was read again.
    val going = begun.orEmpty().filter { it.id in begunIds }.take(BegunEpisodes.MOST)
    val downloaded = rememberDownloadedEpisodes()
    val menu = rememberEpisodeMenu(navController)
    val played: (EpisodeInfo) -> Unit = { PodcastProgress.setPlayed(context, it.id, true, it.durationMs) }
    val actions = EpisodeRowActions(
        open = { EpisodePages.open(navController, it, songsFrom(fresh, it)) },
        play = { playEpisode(fresh, it, player, navController) },
        queue = { player.addToQueue(it.song) },
        menu = menu,
        played = played,
    )
    Column(Modifier.fillMaxSize().background(AppBackground)) {
        PageBar("New Episodes") { navController.navigateUp() }
        LazyColumn(Modifier.fillMaxSize(), listState, contentPadding = pagePadding(bottom = bottomChromeInset() + 24.dp)) {
            if (going.isNotEmpty()) {
                item(key = "begun") { Section("Continue listening", Modifier.animateItem()) }
                items(going, key = { "begun-" + it.id }, contentType = { "begun" }) { episode ->
                    BegunCard(
                        episode,
                        remember(episode.id, revision) { PodcastProgress.entry(context, episode.id) },
                        onPlay = { playEpisode(listOf(episode), episode, player, navController) },
                        onMenu = { menu(episode) },
                        onPlayed = { played(episode) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            if (fresh.isNotEmpty()) item(key = "fresh") { Section("Not started", Modifier.animateItem()) }
            items(fresh, key = { it.id }, contentType = { "episode" }) { episode ->
                EpisodeRow(
                    episode = episode,
                    entry = null,
                    isDownloaded = episode.song.url in downloaded,
                    isNew = false,
                    isCurrent = episode.song.id == player.currentSongId.value,
                    isPlaying = player.currentSongPlayingState.value,
                    actions = actions,
                    showName = true,
                    modifier = Modifier.animateItem(),
                )
            }
            if (fresh.isEmpty() && going.isEmpty()) item(key = "none") {
                NothingToShow(open.items == null && !open.failed || begun == null, open.failed, "No podcasts to show right now", "You don't have any new episodes yet", open::again)
            }
        }
    }
}

/** The heading of one of the two lists. */
@Composable
private fun Section(title: String, modifier: Modifier) = Text(
    Lang.t(title),
    color = ZiroTextSecondary,
    fontSize = 14.sp,
    lineHeight = 18.sp,
    fontWeight = FontWeight.Bold,
    modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
)

/** An episode the listener is in the middle of: how much of it is left, and a check that marks it as played. A tap plays on. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BegunCard(episode: EpisodeInfo, entry: PodcastProgress.Entry?, onPlay: () -> Unit, onMenu: () -> Unit, onPlayed: () -> Unit, modifier: Modifier) = Row(
    modifier
        .fillMaxWidth()
        .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp)
        .clip(LookUi.round(6f))
        .background(ZiroTextPrimary.copy(alpha = 0.095f))
        .combinedClickable(role = Role.Button, onClickLabel = Lang.t("Play"), onLongClick = onMenu, onClick = onPlay)
        .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    ResilientArtworkImage(
        url = episode.cover,
        modifier = Modifier.size(48.dp).clip(LookUi.round(4f)),
        highRes = false,
        compact = true,
        contentDescription = "",
    )
    Column(Modifier.weight(1f)) {
        Text(Lang.name(episode.title), color = ZiroTextPrimary, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                episodeMeta(episode, entry),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            HeardBar(entry?.fraction ?: 0f, Modifier.width(78.dp))
        }
    }
    MarkButton(ArtistGlyphs.Check, "Mark as played", onPlayed, tint = ZiroTextSecondary)
}
