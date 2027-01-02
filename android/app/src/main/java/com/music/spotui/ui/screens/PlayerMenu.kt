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

package com.music.spotui.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.navigation.NavController
import com.music.spotui.R
import com.music.spotui.data.preferences.LikeToggle
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.hide.HideActions
import com.music.spotui.hide.HideRow
import com.music.spotui.hide.TasteRow
import com.music.spotui.play.RadioSeed
import com.music.spotui.preview.PlaylistPreviews
import com.music.spotui.share.ShareSheet
import com.music.spotui.share.ShareTarget
import com.music.spotui.stream.Lang
import com.music.spotui.stream.NowLayout
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.ui.artist.ArtistsSheet
import com.music.spotui.ui.artist.SongCreditsSheet
import com.music.spotui.ui.components.EpisodeDownloadRow
import com.music.spotui.ui.components.EpisodePageRows
import com.music.spotui.ui.components.EpisodePlayedRows
import com.music.spotui.ui.components.EpisodePlaylistRow
import com.music.spotui.ui.components.EpisodeSaveRow
import com.music.spotui.ui.components.EpisodeSubtitlesRow
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.podcast.EpisodeSpeedSheet
import com.music.spotui.ui.podcast.EpisodeTimerSheet
import com.music.spotui.ui.podcast.PodcastGlyphs
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.viewmodel.PlayerViewModel

// The menu of Now Playing.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerOptionsSheet(
    navController: NavController,
    playerViewModel: PlayerViewModel,
    context: Context,
    isLiked: MutableState<Boolean>,
    lyricLineShown: Boolean = false,
    sourceLineShown: Boolean = true,
    onSourceLineChanged: (Boolean) -> Unit = {},
    onUncover: () -> Unit = {},
    onDismiss: () -> Unit
) {

    val title = playerViewModel.currentSongTitle.value
    val singer = playerViewModel.currentSongSinger.value
    val cover = playerViewModel.currentSongCoverUri.value
    val album = playerViewModel.currentSongAlbum.value
    val songId = playerViewModel.currentSongId.value
    // The full track model (spotify id, real album, stream url) — the state above
    // only carries display strings, and `album` is the *context* name (playlist…).
    val currentSong = playerViewModel.queue.value.firstOrNull { it.id == songId }
    var downloaded by remember(songId) { mutableStateOf(com.music.spotui.data.preferences.isDownloaded(context, currentSong)) }
    var downloadingNow by remember(songId) { mutableStateOf(currentSong != null && SongPlayer.isDownloading(currentSong.url)) }
    // Poll the engine only while a download is actively running for this track.
    LaunchedEffect(currentSong?.url, downloadingNow) {
        if (!downloadingNow || currentSong == null) {
            downloaded = com.music.spotui.data.preferences.isDownloaded(context, currentSong)
            return@LaunchedEffect
        }
        while (SongPlayer.isDownloading(currentSong.url)) {
            com.music.spotui.ui.components.visibleDelay(500)
        }
        downloaded = com.music.spotui.data.preferences.isDownloaded(context, currentSong)
        downloadingNow = false
    }
    val menuView = androidx.compose.ui.platform.LocalView.current
    var showCredits by remember { mutableStateOf(false) }
    if (showCredits && currentSong != null) {
        SongCreditsSheet(currentSong.copy(spotifyTrackId = currentSong.resolvedSpotifyTrackId()), navController, onDismiss)
        return
    }
    val reasons = com.music.spotui.ui.components.rememberReasons(currentSong)
    var showWhy by remember { mutableStateOf(false) }
    if (showWhy && currentSong != null) {
        com.music.spotui.ui.components.WhySongSheet(currentSong, reasons, navController, playerViewModel, onDismiss)
        return
    }
    var showTimer by remember { mutableStateOf(false) }
    if (showTimer) {
        if (com.music.spotui.podcast.npv.EpisodeNow.episodeId(currentSong?.url) != null) EpisodeTimerSheet(onDismiss) else SleepTimerSheet(onDismiss)
        return
    }
    var showSpeed by remember { mutableStateOf(false) }
    if (showSpeed) {
        EpisodeSpeedSheet(onDismiss)
        return
    }
    com.music.spotui.ui.components.OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            com.music.spotui.ui.components.MenuSheetHeader(cover = cover, title = title, subtitle = Lang.name(singer))
        },
    ) {
        run {
            // A public-domain audiobook chapter is not a catalog track: the rows for saving,
            // downloading, other sources and catalog pages are left out, and the book page is offered.
            val chapter = com.music.spotui.audiobook.FreeAudiobooks.isChapter(currentSong?.url)
            val book = if (chapter) com.music.spotui.audiobook.FreeAudiobooks.refFor(context, currentSong?.url) else null
            val episodeId = com.music.spotui.podcast.npv.EpisodeNow.episodeId(currentSong?.url)
            if (book != null) PlayerMenuRow(
                icon = ImageVector.vectorResource(R.drawable.ic_library_big),
                label = "Go to book",
            ) {
                onDismiss()
                navController.navigate(com.music.spotui.ui.navigation.audiobookRoute(book.id, book.title, book.author, book.cover))
            }
            PlayerMenuRow(
                icon = MenuGlyphs.Share,
                label = "Share"
            ) {
                val trackLink = currentSong?.spotifyTrackId?.takeIf { it.isNotBlank() }
                    ?.let { "https://open.spotify.com/track/$it" }
                val episodeLink = episodeId?.let { com.music.spotui.podcast.EpisodePages.link(it) }
                val bookLink = book?.takeIf { !it.id.startsWith(com.music.spotui.audiobook.BookRef.LV) }
                    ?.let { "https://open.spotify.com/show/${it.id}" }
                val artUrl = currentSong?.coverUri?.ifBlank { null } ?: cover
                when {
                    episodeLink != null -> ShareSheet.openItem(ShareTarget.KIND_EPISODE, title, singer, artUrl, episodeLink)
                    bookLink != null -> ShareSheet.openItem(ShareTarget.KIND_SHOW, title, singer, artUrl, bookLink)
                    currentSong != null -> ShareSheet.openSong(
                        song = currentSong,
                        link = trackLink,
                        plainText = Lang.format("Listening to {} by {}", title, singer),
                    )
                    else -> ShareSheet.open(
                        ShareTarget(
                            kind = ShareTarget.KIND_SONG,
                            title = title,
                            subtitle = singer,
                            coverUrl = artUrl,
                            link = trackLink,
                            plainText = Lang.format("Listening to {} by {}", title, singer),
                        ),
                    )
                }
                onDismiss()
            }
            val sheetTrackId = currentSong.resolvedSpotifyTrackId()
            val catalogSong = !chapter && sheetTrackId.isNotBlank() && episodeId == null
            if (episodeId != null) {
                if (com.music.spotui.video.MusicVideoMode.active?.let { it.episodeId == episodeId && it.showsPicture } == true) EpisodeSubtitlesRow(onDismiss)
                EpisodeSaveRow(episodeId, onDismiss)
            }
            // The same songs have these two rows here as in the menu of a song in a list.
            val savable = com.music.spotui.ui.components.SaveSheet.canSave(currentSong?.url)
            if (savable) PlayerMenuRow(
                icon = MenuGlyphs.LikedTile,
                label = if (isLiked.value) "Remove from Liked Songs" else "Add to Liked Songs",
                enabled = !com.music.spotui.data.api.SpotifySync.isLikePending(songId.toString()),
            ) {
                val target = LikeToggle.target(isLiked.value)
                if (target) com.music.spotui.ui.components.SaveHaptics.saved(menuView)
                else com.music.spotui.ui.components.SaveHaptics.removed(menuView)
                com.music.spotui.data.api.SpotifySync.setLiked(
                    context, songId, currentSong?.spotifyTrackId.orEmpty(), target, currentSong) { ok ->
                    if (ok) onDismiss()
                }
            }
            if (savable) PlayerMenuRow(
                icon = MenuGlyphs.PlusCircle,
                label = "Add to playlist",
                enabled = currentSong != null,
            ) {
                onDismiss()
                com.music.spotui.ui.components.SaveSheet.open(currentSong)
            }
            val hideIn = remember(currentSong) { HideActions.listOfPlaying(CurrentSongState.shared, currentSong) }
            if (episodeId != null && currentSong != null) {
                EpisodePlaylistRow(currentSong, onDismiss)
                EpisodeDownloadRow(currentSong, onDismiss)
                EpisodePlayedRows(episodeId, currentSong.durationMs.toLong(), onDismiss)
            }
            if (currentSong != null) HideRow(hideIn, currentSong, "", onDismiss)
            if (currentSong != null) PlayerMenuRow(icon = MenuGlyphs.AddToQueue, label = "Add to Queue") {
                playerViewModel.addToQueue(currentSong)
                onDismiss()
            }
            PlayerMenuRow(icon = MenuGlyphs.Queue, label = "Go to Queue") {
                onDismiss()
                QueueSheetState.open()
            }
            if (episodeId != null && currentSong != null) EpisodePageRows(episodeId, currentSong, navController, playerViewModel, onDismiss)
            // A file of the phone, or the listener's own copy of a playlist's local file, is there without a download.
            if (!chapter && episodeId == null && !com.music.spotui.ui.navigation.SongPages.isPhoneFile(currentSong?.url) && com.music.spotui.local.PlaylistFiles.find(context, currentSong?.url) == null) PlayerMenuRow(
                icon = if (downloaded) MenuGlyphs.Downloaded else MenuGlyphs.Download,
                iconTint = if (downloaded) ZiroRed else null,
                label = when {
                    downloaded -> "Downloaded — remove"
                    downloadingNow -> "Downloading…"
                    else -> "Download"
                },
                enabled = currentSong != null && !downloadingNow,
            ) {
                val song = currentSong ?: return@PlayerMenuRow
                if (downloaded) {
                    com.music.spotui.downloads.DownloadDeletion.remove(context, song) { downloaded = false }
                } else {
                    downloadingNow = true
                    SongPlayer.downloadSong(song, context) { ok ->
                        downloadingNow = false
                        downloaded = ok
                    }
                }
            }
            val inDrive = if (chapter || episodeId != null) null else com.music.spotui.ui.drive.rememberDriveRow(currentSong)
            if (inDrive != null) PlayerMenuRow(
                icon = com.music.spotui.ui.drive.DriveMenuGlyph,
                iconTint = if (inDrive.held) ZiroRed else null,
                label = inDrive.label,
                enabled = inDrive.enabled,
                onClick = inDrive.onClick,
            )
            // Use the track's REAL album (currentSongAlbum is the playing
            // context — a playlist name would resolve to garbage).
            val realAlbum = currentSong?.album?.ifBlank { null } ?: album
            val albumPage = remember(currentSong, realAlbum, sheetTrackId) {
                com.music.spotui.ui.navigation.SongPages.album(currentSong?.url, realAlbum, singer, sheetTrackId)
            }
            if (!chapter && episodeId == null) PlayerMenuRow(
                icon = MenuGlyphs.Album,
                label = "Go to album",
                enabled = albumPage != null || catalogSong,
            ) {
                onDismiss()
                if (albumPage != null) navController.navigate(albumPage)
                else playerViewModel.goToAlbum(sheetTrackId) { navController.navigate(it) }
            }
            // One artist opens at once; several are offered in a sheet.
            if (catalogSong) PlayerMenuRow(icon = MenuGlyphs.Artist, label = if (singer.contains(", ")) "Go to artists" else "Go to artist") {
                onDismiss()
                ArtistsSheet.open(sheetTrackId, singer) { navController.navigate(it) }
            }
            PlayerMenuRow(icon = MenuGlyphs.Jam, label = "Listen together") {
                onDismiss()
                com.music.spotui.room.RoomUi.show(context)
            }
            PlayerMenuRow(icon = MenuGlyphs.Timer, label = "Sleep timer") { showTimer = true }
            if (episodeId != null) PlayerMenuRow(icon = PodcastGlyphs.Speed, label = "Podcast speed") { showSpeed = true }
            if (catalogSong) TasteRow(sheetTrackId, onDismiss)
            if (reasons.isNotEmpty()) PlayerMenuRow(icon = MenuGlyphs.Info, label = "Why this song?") { showWhy = true }
            // Song radio: Spotify's station playlist seeded by the song, opened as a playlist page.
            if (catalogSong) PlayerMenuRow(
                icon = MenuGlyphs.Radio,
                label = "Go to song radio",
            ) {
                onDismiss()
                playerViewModel.goToRadio(RadioSeed.song(sheetTrackId, title)) { navController.navigate(it) }
            }
            if (catalogSong) PlayerMenuRow(icon = MenuGlyphs.Credits, label = "View song credits") { showCredits = true }
            // The rows of this app that the official one does not have.
            if (catalogSong) PlayerMenuRow(
                icon = MenuGlyphs.Alike,
                label = "More like this",
            ) {
                onDismiss()
                PlaylistPreviews.openLike(navController, sheetTrackId, title, singer)
            }
            // Song and Video: plays the song's music video from YouTube in place of the song.
            val sheetVideo = com.music.spotui.video.MusicVideoMode.active?.takeIf { sheetTrackId.isNotBlank() && it.trackId == sheetTrackId }
            val videoCandidate = !chapter && sheetTrackId.isNotBlank() && episodeId == null && !com.music.spotui.room.RoomUi.sessionActive
            // The video is looked up as the menu opens, so the switch can start at once.
            LaunchedEffect(sheetTrackId, videoCandidate) {
                if (videoCandidate && sheetVideo == null && title.isNotBlank()) {
                    com.music.spotui.video.MusicVideoMode.prefetch(
                        context,
                        com.music.spotui.youtube.YouTubeTrackMatch.Target(sheetTrackId, title, singer, currentSong?.durationMs?.toLong() ?: 0L),
                    )
                }
            }
            val videoAvailability = com.music.spotui.video.MusicVideoMode.availability(sheetTrackId)
            if (videoCandidate) PlayerMenuRow(
                icon = ImageVector.vectorResource(R.drawable.ic_music_video),
                label = when (sheetVideo?.phase) {
                    com.music.spotui.video.MusicVideoMode.Phase.ON, com.music.spotui.video.MusicVideoMode.Phase.FOUND,
                    com.music.spotui.video.MusicVideoMode.Phase.BEHIND,
                    -> "Switch to song"
                    com.music.spotui.video.MusicVideoMode.Phase.FINDING -> "Getting the video ready…"
                    com.music.spotui.video.MusicVideoMode.Phase.STARTING -> "Starting the video…"
                    com.music.spotui.video.MusicVideoMode.Phase.LEAVING -> "Going back to the song…"
                    null -> if (videoAvailability == com.music.spotui.video.MusicVideoMode.Availability.NONE) "No music video found" else "Switch to video"
                },
                enabled = when (sheetVideo?.phase) {
                    com.music.spotui.video.MusicVideoMode.Phase.ON, com.music.spotui.video.MusicVideoMode.Phase.FOUND -> true
                    null -> videoAvailability != com.music.spotui.video.MusicVideoMode.Availability.NONE
                    else -> false
                },
            ) {
                onDismiss()
                val query = SongPlayer.currentRequest
                if (sheetVideo != null) {
                    com.music.spotui.video.MusicVideoMode.switchOff(context, sheetVideo.query)
                } else {
                    val target = com.music.spotui.youtube.YouTubeTrackMatch.Target(
                        sheetTrackId, title, singer, currentSong?.durationMs?.toLong() ?: 0L,
                    )
                    // The lookup outlives the sheet, which closes at once.
                    com.music.spotui.video.MusicVideoMode.launchSwitchOn(context, query, target)
                }
            }
            // Best part: looked up when the menu opens, unless it is already known for the song.
            // Left out while a video of another length plays, since its moments differ from the song's.
            if (catalogSong && (sheetVideo == null || sheetVideo.sameTimeline)) {
                val bestPart by produceState(com.music.spotui.bestpart.BestPartFinder.known(sheetTrackId), sheetTrackId) {
                    if (value != null) return@produceState
                    if (title.isBlank()) {
                        value = Result.success(null)
                        return@produceState
                    }
                    val track = com.music.spotui.bestpart.BestPartFinder.Track(
                        sheetTrackId, title, singer, currentSong?.album.orEmpty(), currentSong?.durationMs?.toLong() ?: 0L,
                    )
                    value = Result.success(com.music.spotui.bestpart.BestPartFinder.startFor(context, track))
                }
                val start = bestPart?.getOrNull()
                PlayerMenuRow(
                    icon = BestPartIcon,
                    label = when {
                        start != null -> "Skip to the best part"
                        bestPart == null -> "Finding the best part…"
                        else -> "No best part found"
                    },
                    enabled = start != null,
                ) {
                    val best = start ?: return@PlayerMenuRow
                    onDismiss()
                    SongPlayer.seekTo(best.startMs)
                }
            }
            if (!chapter && episodeId == null) PlayerMenuRow(
                icon = LyricLineIcon,
                label = if (lyricLineShown) "Hide lyrics under the cover" else "Show lyrics under the cover",
            ) {
                com.music.spotui.vibes.PageStyles.setLyricLine(context, !lyricLineShown)
                onDismiss()
            }
            PlayerMenuRow(
                icon = SourceLineIcon,
                label = if (sourceLineShown) "Hide source and quality" else "Show source and quality",
            ) {
                val on = !sourceLineShown
                com.music.spotui.stream.NowLayout.setSource(context, on)
                onSourceLineChanged(on)
                onDismiss()
            }
            // Podcast episodes: the podcast settings (speed, headset buttons, captions, comments, ads and
            // sponsor segments) open from here, where they matter, instead of from Settings > Playback.
            if (episodeId != null) PlayerMenuRow(
                icon = Icons.Default.Settings,
                label = Lang.t("Podcast settings"),
            ) {
                onDismiss()
                if (!com.music.spotui.stream.SettingsHome.openPodcastSettings()) {
                    com.music.spotui.update.AppNotice.error(Lang.t("Couldn't open podcast settings"))
                }
            }
            PlayerMenuRow(
                icon = MenuGlyphs.Info,
                label = "Stats for nerds",
            ) {
                onDismiss()
                com.music.spotui.nerd.NerdStatsState.visible = true
            }
            val listed = remember(currentSong, album) { episodeId == null && !chapter && PlayerContextLink.listsPlaying(album, currentSong) }
            if (listed) PlayerMenuRow(
                icon = MenuGlyphs.Queue,
                label = "Show in list",
            ) {
                onDismiss()
                PlayerContextLink.showInList(navController, onUncover, album, currentSong)
            }
            if (!chapter) PlayerMenuRow(
                icon = MenuGlyphs.Code,
                label = "Show Spotify Code",
                enabled = episodeId != null || !currentSong?.spotifyTrackId.isNullOrBlank(),
            ) {
                onDismiss()
                com.music.spotui.codes.SpotifyCodeState.show(
                    if (episodeId != null) "spotify:episode:$episodeId" else "spotify:track:" + currentSong?.spotifyTrackId.orEmpty(),
                    title,
                    singer,
                    currentSong?.coverUri?.ifBlank { null } ?: cover,
                )
            }
        }
    }
}

/** One row of the Now Playing menu, in the shared option-row layout ([com.music.spotui.ui.components.MenuOptionRow]). */
@Composable
fun PlayerMenuRow(
    icon: ImageVector,
    label: String,
    iconTint: Color? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    com.music.spotui.ui.components.MenuOptionRow(
        icon = icon,
        label = label,
        tint = iconTint,
        enabled = enabled,
        onClick = onClick,
    )
}
