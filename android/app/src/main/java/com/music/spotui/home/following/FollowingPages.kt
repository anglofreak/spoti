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
package com.music.spotui.home.following

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import com.music.spotui.cache.ThermalGuard
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.hide.ChoiceStore
import com.music.spotui.hide.HideActions
import com.music.spotui.library.BlockedArtists
import com.music.spotui.library.FollowedArtists
import com.music.spotui.play.RadioSeed
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.rememberDownloadedEpisodes
import com.music.spotui.power.PowerMode
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.podcast.EpisodeRow
import com.music.spotui.ui.podcast.EpisodeRowActions
import com.music.spotui.ui.podcast.playEpisode
import com.music.spotui.ui.podcast.songsFrom
import com.music.spotui.ui.screens.AddToPlaylistSheet
import com.music.spotui.ui.screens.AlbumArtistsSheet
import com.music.spotui.ui.screens.AlbumInLibrary
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.screens.PlaylistOption
import com.music.spotui.ui.screens.PlaylistOptionsSheet
import com.music.spotui.ui.screens.ShownAlbum
import com.music.spotui.ui.screens.rememberAlbumInLibrary
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.columnsOnPage
import com.music.spotui.update.RefreshCatalogOnConnectionChange
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter

/** The rows of a page of "Following" in Home's list. */
internal typealias FollowingRows = LazyListScope.() -> Unit

/** What one of the two lists holds while its page is open. */
@Stable
internal class OpenPart<T : Any>(private val part: FollowingFeed.Part<T>) {
    val items: List<T>? get() = part.cached
    var failed by mutableStateOf(false)
    var asked by mutableIntStateOf(0)
        private set

    fun again() {
        asked++
    }
}

/** Opens [part]: the entries at hand first, then new ones when those are older than a few minutes. */
@Composable
internal fun <T : Any> openPart(part: FollowingFeed.Part<T>): OpenPart<T> {
    val context = LocalContext.current
    val open = remember(part) { OpenPart(part) }
    // Another account has other entries.
    val account = FollowingFeed.account
    LaunchedEffect(open, open.asked, account) {
        open.failed = false
        part.restore(context)
        if (part.fresh) return@LaunchedEffect
        val found = part.load(context)
        open.failed = found == null
        // The first answer after somebody was followed can be empty although there are entries.
        if (found?.isEmpty() == true) {
            delay(5_000)
            part.load(context)
        }
    }
    RefreshCatalogOnConnectionChange(open::again)
    return open
}

/**
 * "Following" beside Music: the latest releases of the artists the listener follows. Somebody who follows
 * none yet sees artists of [onHome] and a button; [onBrowse] shows all music.
 */
@Composable
internal fun followingMusic(navController: NavController, onHome: List<HomeItem.Artist>, onBrowse: () -> Unit): FollowingRows {
    val context = LocalContext.current
    val model: FollowingViewModel = hiltViewModel()
    val open = openPart(FollowingFeed.releases)
    val choices by ChoiceStore.now.collectAsState()
    val blocked by remember { BlockedArtists.open(context); BlockedArtists.all }.collectAsState()
    val releases = remember(open.items, choices.unwanted, blocked) { open.items?.let { wanted(it, choices.unwanted, blocked) } }
    val columns = columnsOnPage(1, atMost = 2)
    val preview = rememberReleasePreview(model)
    val menu = remember { mutableStateOf<ReleaseMenu?>(null) }
    menu.value?.let { ReleaseSheet(it.release, it.library, model, navController) { menu.value = null } }
    val rows = remember(releases, columns) { releases.orEmpty().chunked(columns) }
    val anybody by FollowedArtists.anybody.collectAsState(FollowedArtists.followsAnybody())
    val nobody = !anybody && open.items?.isEmpty() == true
    val faces = if (nobody) rememberArtistFaces(remember(onHome, blocked) { onHome.filterNot { BlockedArtists.holds(blocked, it.id, it.name) }.map { it.imageUrl } }) else emptyList()
    return {
        if (nobody) {
            item(key = "following-title", contentType = "following-title") { FollowingTitle("Latest releases", 22.sp) }
            item(key = "following-nobody", contentType = "following-nobody") {
                NobodyFollowed(faces, "You haven't followed any artists yet", "Browse music", round = true, onClick = onBrowse)
            }
        } else if (releases.isNullOrEmpty()) {
            item(key = "following-none", contentType = "following-none") {
                NothingToShow(open.items == null && !open.failed, open.failed, "Couldn't load new releases", "Nothing new yet", open::again)
            }
        } else {
            item(key = "following-title", contentType = "following-title") { FollowingTitle("Latest releases", 22.sp) }
            items(rows, key = { "following-" + it.first().id }, contentType = { "following-release" }) { row ->
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    row.forEach { release -> Box(Modifier.weight(1f)) { Release(release, model, preview, navController) { menu.value = it } } }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** The artists among the rows of Home, each once, for somebody who follows none yet. */
internal fun artistsOf(sections: List<HomeSection>): List<HomeItem.Artist> =
    sections.flatMap { it.items }.filterIsInstance<HomeItem.Artist>().filter { it.id.isNotBlank() && it.name.isNotBlank() }.distinctBy { it.id }

/** [releases] without those the listener does not want to see and those of artists they blocked. */
internal fun wanted(releases: List<FollowedRelease>, unwanted: Set<String>, blocked: Map<String, BlockedArtists.Blocked>): List<FollowedRelease> =
    if (unwanted.isEmpty() && blocked.isEmpty()) releases else releases.filter { release ->
        val lead = release.artists.firstOrNull()
        "spotify:album:${release.id}" !in unwanted && (lead == null || !BlockedArtists.holds(blocked, lead.id, lead.name))
    }

@Composable
private fun Release(release: FollowedRelease, model: FollowingViewModel, preview: ReleasePreview, navController: NavController, onMenu: (ReleaseMenu) -> Unit) {
    val context = LocalContext.current
    val library = rememberAlbumInLibrary(release.id)
    val quiet = rememberQuiet()
    // What is on the release is read once, when its card is first seen, and kept with it.
    if (release.facts == null) LaunchedEffect(release.id) { model.page(context, release) }
    DisposableEffect(release.id) { onDispose { if (preview.playing == release.id) preview.stop() } }
    ReleaseCard(
        release = release,
        saved = library.saved,
        playing = model.isPlaying(release),
        starting = model.starting == release.id,
        previewing = preview.playing == release.id,
        quiet = quiet,
        actions = ReleaseCardActions(
            open = { navController.navigate(albumRoute(release.name, release.artistLine, release.date, release.id)) },
            menu = { onMenu(ReleaseMenu(release, library)) },
            play = {
                preview.stop(goOn = false)
                model.play(context, release)
            },
            save = { library.toggle(context, release.shown(emptyList())) },
            preview = { clip -> preview.toggle(release, clip) },
        ),
    )
}

@Composable
private fun rememberQuiet(): Boolean {
    val context = LocalContext.current
    return remember { PowerMode.heatFloor(context) != ThermalGuard.NONE }
}

/** The preview of the page. It ends when the page or the app is left and when a song starts. */
@Composable
private fun rememberReleasePreview(model: FollowingViewModel): ReleasePreview {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val preview = remember { ReleasePreview(context, scope) }
    DisposableEffect(preview) { onDispose { preview.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { preview.stop() }
    LaunchedEffect(preview) { snapshotFlow { model.musicPlays }.drop(1).filter { it }.collect { preview.stop(goOn = false) } }
    return preview
}

private fun FollowedRelease.shown(songs: List<SongsModel>) =
    ShownAlbum(id = id, name = name, songs = songs, cover = cover, artists = artists, facts = "", details = null)

/** The release whose sheet is open, with the library mark of its card, which follows a change made in the sheet. */
private class ReleaseMenu(val release: FollowedRelease, val library: AlbumInLibrary)

/** The sheet of a release, in the order of the official app. What needs its songs reads them first. */
@Composable
private fun ReleaseSheet(release: FollowedRelease, library: AlbumInLibrary, model: FollowingViewModel, navController: NavController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val player: PlayerViewModel = hiltViewModel()
    var adding by remember { mutableStateOf<List<SongsModel>?>(null) }
    var choosing by remember { mutableStateOf(false) }
    // The sheet that a row opens takes the place of this one, so this one is only hidden then.
    var hidden by remember { mutableStateOf(false) }
    adding?.let { songs ->
        AddToPlaylistSheet(songs = songs, fromId = null, fromRows = emptyList(), onDismiss = onDismiss)
        return
    }
    if (choosing) {
        AlbumArtistsSheet(release.artists, onDismiss = onDismiss) {
            onDismiss()
            navController.navigate(artistRoute(it.name, it.id))
        }
        return
    }
    if (hidden) return
    val options = buildList {
        add(PlaylistOption(PlaylistGlyphs.Share, Lang.t("Share")) { share(context, release) })
        add(
            PlaylistOption(
                if (library.saved) PlaylistGlyphs.Library else PlaylistGlyphs.PlusCircle,
                Lang.t(if (library.saved) "Remove from Your Library" else "Add to Your Library"),
                tint = if (library.saved) ZiroRed else null,
            ) { library.toggle(context, release.shown(emptyList())) },
        )
        add(PlaylistOption(PlaylistGlyphs.Download, Lang.t("Download")) { model.withSongs(context, release) { DownloadPanel.show(context, it, null, title = release.name) } })
        if (release.artists.isNotEmpty()) {
            add(
                PlaylistOption(MenuGlyphs.Artist, Lang.t("Go to artist"), close = false) {
                    if (release.artists.size > 1) {
                        choosing = true
                    } else {
                        onDismiss()
                        release.artists.first().let { navController.navigate(artistRoute(it.name, it.id)) }
                    }
                },
            )
        }
        add(PlaylistOption(PlaylistGlyphs.Queue, Lang.t("Add to Queue")) { model.withSongs(context, release, act = player::addAllToQueue) })
        add(PlaylistOption(MenuGlyphs.Radio, Lang.t("Go to album radio")) { player.goToRadio(RadioSeed.album(release.id, release.name)) { navController.navigate(it) } })
        add(
            PlaylistOption(PlaylistGlyphs.AddToList, Lang.t("Add to playlist"), close = false) {
                hidden = true
                model.withSongs(context, release, failed = onDismiss) { songs -> adding = songs.filter { it.spotifyTrackId.isNotBlank() } }
            },
        )
        add(PlaylistOption(MenuGlyphs.ThumbDown, Lang.t("Not interested")) { HideActions.notInterested(context, "spotify:album:${release.id}") })
    }
    PlaylistOptionsSheet(release.cover, release.name, release.artistLine, options, extensionUri = "spotify:album:${release.id}", onDismiss = onDismiss, kind = "album")
}

private fun share(context: Context, release: FollowedRelease) {
    com.music.spotui.share.ShareSheet.openItem(
        kind = com.music.spotui.share.ShareTarget.KIND_ALBUM,
        title = release.name,
        subtitle = release.artistLine,
        coverUrl = release.cover,
        link = "https://open.spotify.com/album/${release.id}",
    )
}

/** "Following" beside Podcasts: the latest episodes of the shows the listener follows. [onBrowse] shows all podcasts. */
@Composable
internal fun followingPodcasts(navController: NavController, onBrowse: () -> Unit): FollowingRows {
    val context = LocalContext.current
    val model: FollowingViewModel = hiltViewModel()
    val player: PlayerViewModel = hiltViewModel()
    val open = openPart(FollowingFeed.episodes)
    val followed by Podcasts.followed.collectAsState()
    val revision by PodcastProgress.revision.collectAsState()
    val downloaded = rememberDownloadedEpisodes()
    val episodes = open.items.orEmpty()
    val progress = remember(episodes, revision) { episodes.associate { it.id to PodcastProgress.entry(context, it.id) } }
    val shown = remember(episodes, progress, downloaded, model.choice) { model.choice.of(episodes, progress, downloaded) }
    var menu by remember { mutableStateOf<SongsModel?>(null) }
    menu?.let { SongOptionsSheet(song = it, navController = navController, context = context, onDismiss = { menu = null }) }
    var choosing by remember { mutableStateOf(false) }
    if (choosing) EpisodeChoiceSheet(model.choice, listOf(EpisodeOrder.RELEASED, EpisodeOrder.SHOW), onSave = { model.choice = it }, onDismiss = { choosing = false })
    return {
        when {
            episodes.isEmpty() && open.items != null && followed?.none { !it.audiobook } == true -> {
                item(key = "following-title", contentType = "following-title") { FollowingTitle("Latest episodes", 18.sp) }
                item(key = "following-nobody", contentType = "following-nobody") {
                    NobodyFollowed(WellKnownShows, "You haven't followed any podcasts yet", "Browse podcasts", onClick = onBrowse)
                }
            }
            episodes.isEmpty() -> item(key = "following-none", contentType = "following-none") {
                NothingToShow(open.items == null && !open.failed, open.failed, "No podcasts to show right now", "You don't have any new episodes yet", open::again)
            }
            else -> {
                item(key = "following-title", contentType = "following-title") { FollowingTitle("Latest episodes", 18.sp) }
                item(key = "following-choice", contentType = "following-choice") { ChoiceLine(model.choice) { choosing = true } }
                if (shown.isEmpty()) item(key = "following-none", contentType = "following-none") { Message(Lang.t("No episodes match the current filters")) }
                items(shown, key = { "following-" + it.id }, contentType = { "following-episode" }) { episode ->
                    EpisodeRow(
                        episode = episode,
                        entry = progress[episode.id],
                        isDownloaded = episode.song.url in downloaded,
                        isNew = false,
                        isCurrent = episode.song.id == player.currentSongId.value,
                        isPlaying = player.currentSongPlayingState.value,
                        actions = EpisodeRowActions(
                            open = { EpisodePages.open(navController, it, songsFrom(shown, it)) },
                            play = { playEpisode(shown, it, player, navController) },
                            queue = { player.addToQueue(it.song) },
                            menu = { menu = it.song },
                        ),
                        showName = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun FollowingTitle(title: String, size: TextUnit) = Text(
    Lang.t(title),
    color = ZiroTextPrimary,
    fontSize = size,
    fontWeight = FontWeight.ExtraBold,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp).semantics { heading() },
)

/** What stands in place of the list while it is read, when it could not be read, and when there is nothing in it. */
@Composable
internal fun NothingToShow(loading: Boolean, failed: Boolean, failure: String, nothing: String, onRetry: () -> Unit) = when {
    loading -> Waiting()
    failed -> Column(Modifier.fillMaxWidth().padding(top = 80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(Lang.t(failure), color = ZiroTextSecondary, fontSize = 15.sp, textAlign = TextAlign.Center)
        Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onRetry).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            Text(Lang.t("Try again"), color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    }
    else -> Message(Lang.t(nothing))
}

/** The page stays empty for a moment, because most answers are there before a spinner would be noticed. */
@Composable
private fun Waiting() = Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
    var long by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(400)
        long = true
    }
    if (long) CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
}

@Composable
private fun Message(text: String) = Text(
    text,
    color = ZiroTextSecondary,
    fontSize = 15.sp,
    textAlign = TextAlign.Center,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 80.dp),
)
