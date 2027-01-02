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

package com.music.spotui.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.data.preferences.recognitionRevision
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.podcast.EpisodeDownloads
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.YourEpisodes
import com.music.spotui.podcast.rememberEpisodeSaved
import com.music.spotui.podcast.watch.EpisodeWatching
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.podcast.PodcastGlyphs
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.viewmodel.PlayerViewModel

/*
 * The rows that the menus of a podcast episode have in place of those of a song. A menu places them
 * in the order of the official app: saving, playlists, the download, how far it was heard, and after
 * the queue the podcast and the page of the episode.
 */

/** Saves a podcast episode in the account's "Your Episodes" or takes it out. */
@Composable
internal fun EpisodeSaveRow(episodeId: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val saved = rememberEpisodeSaved(episodeId)
    MenuOptionRow(MenuGlyphs.EpisodesTile, if (saved) "Remove from Your Episodes" else "Add to Your Episodes") {
        YourEpisodes.change(context, episodeId, !saved)
        onDismiss()
    }
}

/** Opens the sheet that adds the episode [song] to playlists of the account. */
@Composable
internal fun EpisodePlaylistRow(song: SongsModel, onDismiss: () -> Unit) = MenuOptionRow(MenuGlyphs.PlusCircle, "Add to playlist") {
    onDismiss()
    SaveSheet.open(song)
}

/** Shows or hides what is said over the picture of the episode that plays. */
@Composable
internal fun EpisodeSubtitlesRow(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val on = EpisodeWatching.subtitles(context)
    MenuOptionRow(if (on) PodcastGlyphs.SubtitlesOn else PodcastGlyphs.Subtitles, if (on) "Turn off subtitles" else "Turn on subtitles") {
        EpisodeWatching.setSubtitles(context, !on)
        onDismiss()
    }
}

/** Saves the episode [song] on the phone, calls that off while it runs or waits, or removes the file. */
@Composable
internal fun EpisodeDownloadRow(song: SongsModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val revision by recognitionRevision().collectAsState()
    val downloaded = remember(song.url, revision) { isDownloaded(context, song) }
    fun running() = SongPlayer.isDownloading(song.url) || EpisodeDownloads.isPending(song.url)
    var underWay by remember(song.url) { mutableStateOf(running()) }
    LaunchedEffect(song.url) {
        while (true) {
            underWay = running()
            visibleDelay(300)
        }
    }
    val here = downloaded || underWay
    MenuOptionRow(if (here) MenuGlyphs.Downloaded else MenuGlyphs.Download, if (here) "Remove download" else "Download", tint = if (here) ZiroRed else null) {
        when {
            downloaded -> DownloadDeletion.remove(context, song) { }
            underWay -> EpisodeDownloads.cancel(song.url)
            else -> SongPlayer.downloadSong(song, context) { }
        }
        onDismiss()
    }
}

/** Marks an episode as finished, or as not started, whichever it is not yet; one that was begun can become both. */
@Composable
internal fun EpisodePlayedRows(episodeId: String, durationMs: Long, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val revision by PodcastProgress.revision.collectAsState()
    val heard = remember(episodeId, revision) { PodcastProgress.entry(context, episodeId) }
    fun mark(finished: Boolean) {
        PodcastProgress.setPlayed(context, episodeId, finished, durationMs)
        onDismiss()
    }
    if (heard?.played != true) MenuOptionRow(PlaylistGlyphs.Check, "Mark as finished") { mark(true) }
    if (heard != null && (heard.played || heard.positionMs > 0L)) MenuOptionRow(MenuGlyphs.Cross, "Mark as not started") { mark(false) }
}

/** Leads to the podcast of the episode [song] and to its own page, each left out on that page itself. */
@Composable
internal fun EpisodePageRows(episodeId: String, song: SongsModel, navController: NavController, vm: PlayerViewModel, onDismiss: () -> Unit) {
    val page = navController.currentDestination?.route.orEmpty()
    if (!page.startsWith(Routes.Show.route + "/")) MenuOptionRow(PodcastGlyphs.Podcast, "Go to podcast") {
        vm.goToShow(episodeId) { route -> navController.navigate(route) }
        onDismiss()
    }
    if (!page.startsWith(Routes.Episode.route + "/")) MenuOptionRow(PodcastGlyphs.Podcast, "Go to episode") {
        EpisodePages.open(navController, song)
        onDismiss()
    }
}
