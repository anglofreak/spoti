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

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.hide.HiddenSongs
import com.music.spotui.hide.HideRow
import com.music.spotui.hide.TasteRow
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.play.LikeBus
import com.music.spotui.play.RadioSeed
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.preview.PlaylistPreviews
import com.music.spotui.radio.RadioDirectory
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SleepTimer
import com.music.spotui.ui.artist.ArtistsSheet
import com.music.spotui.ui.artist.SongCreditsSheet
import com.music.spotui.ui.drive.DriveMenuGlyph
import com.music.spotui.ui.drive.rememberDriveRow
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.navigation.localArtistRoute
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.screens.QueueSheetState
import com.music.spotui.ui.theme.ZiroRed
import kotlinx.coroutines.launch

/**
 * The menu of a song, in the shared option sheet ([OptionsMenuSheet]) and in the order of the
 * official app's: share, Liked Songs, playlists, the queue, downloads, the album, the artists, the
 * radio, the credits, what only this app has, and the Spotify Code. A podcast episode has
 * "Your Episodes", its played mark and its show in place of the rows that only a song has.
 *
 * Queue operations go through [PlayerViewModel], which mutates the shared
 * (singleton) playback queue. The like toggle persists to local prefs.
 * [onRemove] takes the song out of the playlist it is shown in, and [onFind] looks for a song that
 * Spotify no longer plays in the other engines; each row is left out when its action is null.
 * [hideIn] is the list the song can be hidden in, called [listName]; see [com.music.spotui.hide.HiddenSongs].
 * With [artistId], the catalog id of the first artist, "Go to artist" opens that page without a lookup.
 */
@Composable
fun SongOptionsSheet(
    song: SongsModel,
    navController: NavController,
    context: Context,
    onDismiss: () -> Unit,
    onRemove: (() -> Unit)? = null,
    onFind: (() -> Unit)? = null,
    artistId: String = "",
    hideIn: String = "",
    listName: String = "",
) {
    val view = androidx.compose.ui.platform.LocalView.current
    val playerViewModel: com.music.spotui.ui.viewmodel.PlayerViewModel =
        androidx.hilt.navigation.compose.hiltViewModel()
    var liked by remember(song.id) {
        val state = mutableStateOf(LikeBus.expect(context, song.id.toString()))
        LikeBus.bind(state)
        state
    }
    val recognitionRev = com.music.spotui.data.preferences.recognitionRevision().collectAsState().value
    var downloaded by remember(song.id, recognitionRev) {
        mutableStateOf(com.music.spotui.data.preferences.isDownloaded(context, song))
    }
    // A file on the phone, also one that a playlist names, is there without a download.
    val phoneFile = song.url.startsWith("content://")
    val ownCopy = phoneFile || remember(song.url, recognitionRev) { com.music.spotui.local.PlaylistFiles.find(context, song.url) != null }
    var downloadingNow by remember { mutableStateOf(com.music.spotui.di.SongPlayer.isDownloading(song.url)) }
    var downloadPct by remember { mutableStateOf(com.music.spotui.di.SongPlayer.downloadProgress(song.url)) }
    var failedReason by remember { mutableStateOf<String?>(null) }
    // Poll the download state while the sheet is open, as the shipped sheet does every 300 ms:
    // the active flag and the progress are read from SongPlayer, and the saved state is read again
    // while no download is active. A download started or finished outside this sheet is therefore
    // shown here, and the menu row shows live "Downloading… NN%" while a download runs. A row whose
    // last request failed shows the short reason until the next request starts.
    androidx.compose.runtime.LaunchedEffect(song.url, recognitionRev) {
        while (true) {
            downloadingNow = com.music.spotui.di.SongPlayer.isDownloading(song.url)
            downloadPct = com.music.spotui.di.SongPlayer.downloadProgress(song.url)
            if (!downloadingNow) {
                downloaded = com.music.spotui.data.preferences.isDownloaded(context, song)
            }
            failedReason = if (downloadingNow || downloaded) null else com.music.spotui.di.SongPlayer.downloadFailure(song.url)
            visibleDelay(300)
        }
    }

    var showSources by remember { mutableStateOf(false) }
    if (showSources) {
        SongSourcesSheet(song = song, context = context, onDismiss = { showSources = false; onDismiss() })
        return
    }

    var showCredits by remember { mutableStateOf(false) }
    if (showCredits) {
        SongCreditsSheet(song, navController, onDismiss = { showCredits = false; onDismiss() })
        return
    }

    var showTags by remember { mutableStateOf(false) }
    if (showTags) {
        com.music.spotui.tags.SongTagsSheet(song, onDismiss = { showTags = false; onDismiss() })
        return
    }

    // The queue sheet opens this menu above itself.
    val fromQueue = remember { QueueSheetState.visible }
    val reasons = if (fromQueue) rememberReasons(song) else emptyList()
    var showWhy by remember { mutableStateOf(false) }
    if (showWhy) {
        WhySongSheet(song, reasons, navController, playerViewModel, onDismiss = { showWhy = false; onDismiss() })
        return
    }

    // A podcast episode, a file on the phone and a song of another engine are not songs of the
    // catalog: they have no album page and no choice of sources.
    val episodeId = com.music.spotui.podcast.npv.EpisodeNow.episodeId(song.url)
    val engine = com.music.spotui.additions.EngineSongs.engineOf(song.url)
    val inCatalog = episodeId == null && !phoneFile && engine == null
    val likePending = com.music.spotui.data.api.SpotifySync.isLikePending(song.id.toString())
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = song.coverUri,
                title = song.title,
                subtitle = Lang.name(song.singer),
                subtitleModifier = Modifier.opensArtistsOf(song),
            )
        },
    ) {
        SongMenuRow(MenuGlyphs.Share, "Share") {
            shareSong(context, song, episodeId, engine)
            onDismiss()
        }
        if (episodeId != null) EpisodeSaveRow(episodeId, onDismiss)
        if (SaveSheet.canSave(song.url)) SongMenuRow(
            icon = MenuGlyphs.LikedTile,
            label = if (liked) "Remove from Liked Songs" else "Add to Liked Songs",
            enabled = !likePending,
        ) {
            // The row follows at once through LikeBus, and goes back if the change is refused.
            val target = com.music.spotui.data.preferences.LikeToggle.target(liked)
            if (SaveSheet.like(context, song, target)) {
                if (target) SaveHaptics.saved(view) else SaveHaptics.removed(view)
            }
        }
        if (episodeId != null) EpisodePlaylistRow(song, onDismiss)
        if (inCatalog) SongMenuRow(MenuGlyphs.PlusCircle, "Add to playlist", enabled = song.spotifyTrackId.isNotBlank()) {
            onDismiss()
            SaveSheet.open(song)
        }
        if (onRemove != null) {
            SongMenuRow(MenuGlyphs.MinusCircle, "Remove from this playlist") {
                SaveHaptics.removed(view)
                onDismiss()
                onRemove()
            }
        }
        HideRow(hideIn, song, listName, onDismiss)
        if (onFind != null) {
            SongMenuRow(Icons.Filled.Search, "Find") {
                onDismiss()
                onFind()
            }
        }
        if (episodeId != null) {
            EpisodeDownloadRow(song, onDismiss)
            EpisodePlayedRows(episodeId, song.durationMs.toLong(), onDismiss)
        }
        SongMenuRow(MenuGlyphs.PlayNext, "Play next") {
            playerViewModel.playNext(song)
            onDismiss()
        }
        SongMenuRow(MenuGlyphs.AddToQueue, "Add to Queue") {
            playerViewModel.addToQueue(song)
            onDismiss()
        }
        if (fromQueue) StopAfterRow(song, onDismiss)
        if (playerViewModel.queue.value.isNotEmpty()) SongMenuRow(MenuGlyphs.Queue, "Go to Queue") {
            onDismiss()
            QueueSheetState.open()
        }
        if (!ownCopy && episodeId == null) SongMenuRow(
            icon = if (downloaded) MenuGlyphs.Downloaded else MenuGlyphs.Download,
            label = when {
                downloaded -> "Downloaded — remove"
                downloadingNow -> if (downloadPct in 1..99) "Downloading… $downloadPct%" else "Downloading…"
                failedReason != null -> failedReason.orEmpty()
                else -> "Download"
            },
            iconTint = if (downloaded) ZiroRed else null,
            enabled = !downloadingNow,
        ) {
            if (downloaded) {
                com.music.spotui.downloads.DownloadDeletion.remove(context, song) { downloaded = false }
            } else {
                downloadingNow = true
                com.music.spotui.di.SongPlayer.downloadSong(song, context) { ok ->
                    downloadingNow = false
                    downloaded = ok
                }
            }
        }
        if (downloaded && !ownCopy && episodeId == null) {
            // Downloads the song again in the usual Downloads order; the saved file stays until the new one replaces it.
            SongMenuRow(
                icon = MenuGlyphs.Download,
                label = "Download again",
                enabled = !downloadingNow,
            ) {
                downloadingNow = true
                com.music.spotui.stream.SongSources.redownload(context, song, null) { ok ->
                    downloadingNow = false
                    downloaded = ok
                    if (!ok) com.music.spotui.update.AppNotice.error(
                        com.music.spotui.di.SongPlayer.lastDownloadError
                            ?: com.music.spotui.stream.Lang.t("The download didn't finish."),
                    )
                }
            }
        }
        val inDrive = if (inCatalog) rememberDriveRow(song) else null
        if (inDrive != null) {
            SongMenuRow(DriveMenuGlyph, inDrive.label, iconTint = if (inDrive.held) ZiroRed else null, enabled = inDrive.enabled, onClick = inDrive.onClick)
        }
        if (downloaded && !ownCopy) {
            SongMenuRow(
                icon = MenuGlyphs.Share,
                label = "Export to Music",
            ) {
                onDismiss()
                // Detached scope + app context so the copy + toast survive the
                // sheet closing (a rememberCoroutineScope would be cancelled).
                val app = context.applicationContext
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    val ok = com.music.spotui.data.preferences.exportDownload(app, song)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        // Lang.toast localises the message like the other app toasts.
                        com.music.spotui.stream.Lang.toast(
                            app,
                            if (ok) "Saved to Music/spotui" else "Export failed",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
        if (episodeId != null) EpisodePageRows(episodeId, song, navController, playerViewModel, onDismiss)
        val album = song.album.isNotBlank()
        if (inCatalog) SongMenuRow(MenuGlyphs.Album, "Go to album", enabled = album || song.spotifyTrackId.length == TRACK_ID_LENGTH) {
            if (album) navController.navigate(albumRoute(song.album, song.singer, id = com.music.spotui.data.api.AlbumPageCache.ofSong(song.spotifyTrackId)))
            else playerViewModel.goToAlbum(song.spotifyTrackId) { route -> navController.navigate(route) }
            onDismiss()
        }
        val artist = song.singer.substringBefore(",").trim()
        val hasArtist = inCatalog || engine == ProviderDefaults.YOUTUBE_ID || com.music.spotui.additions.EngineSongs.catalogOf(song.url) != null
        val several = song.singer.contains(", ") && song.spotifyTrackId.length == TRACK_ID_LENGTH
        if (hasArtist) SongMenuRow(MenuGlyphs.Artist, if (several) "Go to artists" else "Go to artist", enabled = artist.isNotBlank()) {
            onDismiss()
            when {
                several -> ArtistsSheet.open(song.spotifyTrackId, song.singer) { route -> navController.navigate(route) }
                artistId.isNotEmpty() -> navController.navigate(artistRoute(artist, artistId))
                // The artist's id is looked up through the song, so that the name does not lead to another artist.
                else -> playerViewModel.goToArtist(song.spotifyTrackId, song.singer) { route -> navController.navigate(route) }
            }
        }
        // A file on the phone leads to the pages of the phone's own music.
        val localSong = if (phoneFile) remember(song.url) { LocalLibraryStore.find(song.url) } else null
        if (localSong != null) {
            SongMenuRow(MenuGlyphs.Album, "Go to album") {
                navController.navigate(localAlbumRoute(localSong.albumId, localSong.album))
                onDismiss()
            }
            SongMenuRow(MenuGlyphs.Artist, "Go to artist") {
                navController.navigate(localArtistRoute(localSong.artist))
                onDismiss()
            }
        }
        SongMenuRow(MenuGlyphs.Jam, "Listen together") {
            onDismiss()
            com.music.spotui.room.RoomUi.show(context)
        }
        val known = inCatalog && song.spotifyTrackId.isNotBlank()
        if (HiddenSongs.canHide(song) && inCatalog) TasteRow(song.spotifyTrackId, onDismiss)
        if (reasons.isNotEmpty()) SongMenuRow(MenuGlyphs.Info, "Why this song?") { showWhy = true }
        // The station playlist that starts from this song, opened as a playlist page.
        if (known) SongMenuRow(MenuGlyphs.Radio, "Go to song radio") {
            playerViewModel.goToRadio(RadioSeed.song(song.spotifyTrackId, song.title)) { navController.navigate(it) }
            onDismiss()
        }
        if (known) SongMenuRow(MenuGlyphs.Credits, "View song credits") { showCredits = true }
        if (known) SongMenuRow(MenuGlyphs.Alike, "More like this") {
            PlaylistPreviews.openLike(navController, song.spotifyTrackId, song.title, song.singer)
            onDismiss()
        }
        // The song first, then an endless list of all the styles the listener plays.
        if (known && com.music.spotui.modes.AppModes.spotifyEnabled(context)) SongMenuRow(MenuGlyphs.Mix, "Start your mix") {
            playerViewModel.startMix(song, context)
            onDismiss()
        }
        // Asks every source for this song and shows each answer; a source can be chosen here
        // before the song plays, or the song downloaded from one source.
        val describedOnly = com.music.spotui.additions.EngineSongs.isDescribed(song.url)
        if (inCatalog || describedOnly) SongMenuRow(MenuGlyphs.Info, "Sources and quality") {
            showSources = true
        }
        if (com.music.spotui.queue.QueueTools.canBeSaved(song)) SongMenuRow(MenuGlyphs.Tag, "Tags") { showTags = true }
        val overlayState by com.music.spotui.extensions.ExtensionOverlays.state.collectAsState()
        overlayState.songMenuActions.forEach { menuAction ->
            SongMenuRow(MenuGlyphs.PlusCircle, menuAction.label) {
                val uri = song.spotifyTrackId.takeIf { it.isNotBlank() }?.let { "spotify:track:$it" } ?: song.url
                com.music.spotui.extensions.ExtensionOverlays.recordPlay(
                    context = context,
                    extensionId = menuAction.extensionId,
                    uri = uri,
                    title = song.title,
                ) { count ->
                    com.music.spotui.stream.Lang.toast(
                        context.applicationContext,
                        Lang.format("Counted ({})", count),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
                onDismiss()
            }
        }
        com.music.spotui.ui.extensions.OrpheonMenuEntries(
            kind = "track",
            uri = song.spotifyTrackId.takeIf { it.isNotBlank() }?.let { "spotify:track:$it" } ?: song.url,
            title = song.title,
            subtitle = song.singer,
            onDone = onDismiss,
        )
        if (inCatalog) SongMenuRow(
            MenuGlyphs.Code,
            "Show Spotify Code",
            enabled = song.spotifyTrackId.isNotBlank(),
        ) {
            com.music.spotui.codes.SpotifyCodeState.show(
                "spotify:track:" + song.spotifyTrackId,
                song.title,
                song.singer,
                song.coverUri,
            )
            onDismiss()
        }
    }
}

/** How long the id of a song is in the catalog. */
private const val TRACK_ID_LENGTH = 22

/** Opens the share sheet for [song], keeping its exact catalog, episode, or provider link. */
private fun shareSong(context: Context, song: SongsModel, episodeId: String?, engine: String?) {
    val episodeLink = episodeId?.let { com.music.spotui.podcast.EpisodePages.link(it) }
    if (episodeLink != null) {
        com.music.spotui.share.ShareSheet.openItem(
            com.music.spotui.share.ShareTarget.KIND_EPISODE, song.title, song.singer, song.coverUri, episodeLink,
        )
        return
    }
    val link = song.spotifyTrackId.takeIf { it.isNotBlank() }
        ?.let { "https://open.spotify.com/track/$it" }
        ?: song.url.takeIf { engine == ProviderDefaults.YOUTUBE_ID }
    com.music.spotui.share.ShareSheet.openSong(
        song = song,
        link = link,
        plainText = Lang.format("Listening to {} by {}", song.title, song.singer),
    )
}

/**
 * Lets the music stop at the end of [song], the current one or one that waits in the queue. This is
 * the sleep timer's "End of song", so the Timer button of the queue shows it as well. A radio station
 * has no end, so it has no such row.
 */
@Composable
internal fun StopAfterRow(song: SongsModel, onDismiss: () -> Unit) {
    val playback = CurrentSongState.shared ?: return
    if (RadioDirectory.isRadio(song.url) || SleepTimer.rowAhead(playback, song) < 0) return
    val context = androidx.compose.ui.platform.LocalContext.current
    val on = SleepTimer.isAfterSong(playback, song)
    val label = when {
        com.music.spotui.podcast.npv.EpisodeNow.episodeId(song.url) != null -> "Stop after this episode"
        com.music.spotui.audiobook.FreeAudiobooks.isChapter(song.url) -> "Stop after this chapter"
        else -> "Stop after this song"
    }
    MenuOptionRow(
        icon = MenuGlyphs.Timer,
        label = label,
        tint = if (on) ZiroRed else null,
        trailing = if (on) { { Icon(PlaylistGlyphs.Check, Lang.t("Selected"), Modifier.size(22.dp), ZiroRed) } } else null,
    ) {
        if (on) SleepTimer.off(context) else SleepTimer.afterSong(context, playback, song)
        com.music.spotui.ui.screens.SleepTimerChanges.count++
        onDismiss()
    }
}

/** One row of the song menu, in the shared option-row layout. */
@Composable
private fun SongMenuRow(
    icon: ImageVector,
    label: String,
    iconTint: Color? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = MenuOptionRow(icon = icon, label = label, tint = iconTint, enabled = enabled, onClick = onClick)
