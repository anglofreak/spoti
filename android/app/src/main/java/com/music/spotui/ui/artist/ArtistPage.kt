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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistPlaylist
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.library.BlockedArtists
import com.music.spotui.play.RadioSeed
import com.music.spotui.play.ShuffleModeState
import com.music.spotui.preview.ArtistFeed
import com.music.spotui.preview.ArtistPreviewCard
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.CardText
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIds
import com.music.spotui.ui.components.tallestText
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistAboutRoute
import com.music.spotui.ui.navigation.artistEventsRoute
import com.music.spotui.ui.navigation.artistReleasesRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.viewmodel.ArtistViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.ReadingWidth
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.offWindowEdge
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.ui.window.toWindowEdge
import com.music.spotui.ui.window.widePageWidth
import com.music.spotui.update.CatalogUnavailable
import com.music.spotui.update.RefreshCatalogOnConnectionChange
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The page of an artist, laid out like that of the official app. */
@Composable
fun ArtistScreen(navController: NavController, artistName: String, artistId: String = "") {
    val model: ArtistViewModel = hiltViewModel()
    val overview by model.overview.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(artistName, artistId) {
        model.loadArtistOverview(artistName, artistId)
        // The answer about previews is on its way while the page loads, so their card is there with it.
        if (artistId.isNotBlank()) ArtistFeed.prepare(context, artistId)
    }
    val artist = (overview as? Response.Success)?.data
    val known = remember { artist != null }
    Box(Modifier.fillMaxSize().themedBackground(AppBackground)) {
        if (artist == null) {
            PageUnknown(overview, artistName, artistId, model) { navController.navigateUp() }
        } else {
            val shown = remember { Animatable(if (known) 1f else 0f) }
            LaunchedEffect(Unit) { shown.animateTo(1f, tween(100, easing = LinearEasing)) }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }) {
                ArtistPage(navController, model, artist, artistName)
            }
        }
    }
}

/** An artist's page without its content: still loading, or not to be had. */
@Composable
private fun PageUnknown(overview: Response<ArtistOverviewModel>, name: String, id: String, model: ArtistViewModel, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        if (overview is Response.Error) {
            val reload = { model.reloadArtistOverview(name, id) }
            RefreshCatalogOnConnectionChange(reload)
            CatalogUnavailable("Couldn't load this artist", Modifier.fillMaxSize(), reload)
        } else {
            val late by produceState(false) { delay(RING_AFTER_MS); value = true }
            if (late) CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), color = ZiroRed, strokeWidth = 3.dp)
        }
        val status = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
        MarkButton(ArtistGlyphs.Back, "Back", onBack, Modifier.padding(start = 12.dp, top = status + 3.5.dp), tint = ZiroTextPrimary)
    }
}

private const val RING_AFTER_MS = 50L

/** What an artist's page does when something on it is tapped. */
private class ArtistActions(
    private val context: Context,
    private val navController: NavController,
    private val model: ArtistViewModel,
    private val player: PlayerViewModel,
) {
    lateinit var artist: ArtistOverviewModel
    var songs: List<SongsModel> = emptyList()

    /** Plays the artist from the start, or pauses and continues while one of the page's songs is the current one. */
    fun play() {
        if (songs.isEmpty()) return
        val current = songs.any { PlaybackTransitionGuard.isCurrent(it, model.currentSongId.value) }
        if (current) {
            model.continueQueue(songs)
            model.setPlaying(!model.currentSongPlayingState.value)
            return
        }
        model.updateQueue(songs)
        val start = PlaybackTransitionGuard.startIndex(songs, PlaybackTransitionGuard.refresh(context)).coerceAtLeast(0)
        val first = songs[start]
        model.updateSongState(first.coverUri, first.title, first.singer, true, first.id, start)
        SongPlayer.playChosen(first.url, context)
        NativePrefetch.row(first)
    }

    /** Plays the song at [index] and then the ones after it. */
    fun playRow(index: Int) {
        val target = PlaybackTransitionGuard.tapIndex(songs, index, PlaybackTransitionGuard.refresh(context)) ?: return
        val picked = songs[target]
        com.music.spotui.ui.components.SongTapAsk.handle(picked) {
            model.updateQueue(songs)
            model.updateSongState(picked.coverUri, picked.title, picked.singer, true, picked.id, target)
            SongPlayer.playPicked(picked.url, context)
            NativePrefetch.row(picked)
        }
    }

    fun queue(song: SongsModel) = player.addToQueue(song)

    fun radio() = player.goToRadio(RadioSeed.artist(artist.id, artist.name)) { navController.navigate(it) }

    fun openRelease(release: AlbumsModel) =
        navController.navigate(albumRoute(release.name, release.artists.ifBlank { artist.name }, release.time.take(4), release.spotifyId))

    /** Opens a release of others, on which the artist is only heard. */
    fun openOther(release: AlbumsModel) = navController.navigate(albumRoute(release.name, release.artists, id = release.spotifyId))

    fun openArtist(other: ArtistsModel) = navController.navigate(artistRoute(other.name, other.id))

    fun openPlaylist(playlist: ArtistPlaylist) = navController.navigate(playlistRoute(playlist.id, playlist.name))

    fun openDiscography(songs: Boolean) = navController.navigate(artistReleasesRoute(artist.name, artist.id, songs))

    fun openAbout() = navController.navigate(artistAboutRoute(artist.name, artist.id))

    fun openEvents() = navController.navigate(artistEventsRoute(artist.name, artist.id))
}

@Composable
private fun ArtistPage(navController: NavController, model: ArtistViewModel, overview: ArtistOverviewModel, asked: String) {
    val context = LocalContext.current
    val player: PlayerViewModel = hiltViewModel()
    val artist = remember(overview) { if (overview.name.isBlank()) overview.copy(name = asked) else overview }
    val songs = remember(artist.topTracks) { artist.topTracks.map { it.song } }
    val actions = remember { ArtistActions(context, navController, model, player) }
    actions.artist = artist
    actions.songs = songs
    // The first of the popular songs are made ready, so a tap plays at once.
    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) SongPlayer.prefetchSongs(songs, context, contextId = "artist:${artist.name}")
    }

    var menuOpen by remember { mutableStateOf(false) }
    if (menuOpen) {
        ArtistMenuSheet(ArtistsModel(artist.name, artist.avatarImage, artist.id), onRadio = actions::radio) { menuOpen = false }
    }
    var badgeOpen by remember { mutableStateOf(false) }
    if (badgeOpen) BadgeSheet { badgeOpen = false }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { song -> SongOptionsSheet(song = song, navController = navController, context = context, onDismiss = { menuSong = null }) }

    val list = rememberLazyListState()
    val pageWidth = rememberPageWidth()
    val column = min(pageWidth, ReadingWidth)
    val places = rememberHeaderPlaces(list, pageWidth)
    val color = remember(artist.avatarColor, artist.avatarImage) { headerColor(artist.avatarColor.takeIf { artist.avatarImage.isNotBlank() }) }
    // A page that is wider than tall takes the wide picture, a phone the square one.
    val photo = if (widePageWidth() > 0.dp) artist.headerImage else artist.avatarImage.ifBlank { artist.headerImage }

    var tab by rememberSaveable { mutableStateOf(PageTab.MUSIC) }
    val tabs = if (artist.events.isEmpty()) emptyList() else PageTab.entries
    val open = if (tabs.isEmpty()) PageTab.MUSIC else tab
    val scope = rememberCoroutineScope()

    Box(Modifier.toWindowEdge().clipToBounds().offWindowEdge().fillMaxSize()) {
        ArtistBackdrop(photo, color, places, Modifier.toWindowEdge())
        ArtistList(list, artist, songs, places, column, open, tabs.isNotEmpty(), model, actions, navController, onBadge = { badgeOpen = true }) { menuSong = it }
        if (tabs.isNotEmpty()) {
            ArtistTabs(tabs.map { Lang.t(it.label) }, tabs.indexOf(open), places) { index ->
                // Under a header that is gone, the other tab begins right below the bar.
                if (places.scroll > places.way) scope.launch { list.scrollToItem(0, places.way) }
                tab = tabs[index]
            }
        }
        ArtistBar(
            artist.name,
            color,
            places,
            onBack = { navController.navigateUp() },
            // An artist found by the name alone has no address, and with it nothing that a menu could offer.
            onMenu = if (artist.id.isBlank()) null else ({ menuOpen = true }),
        )
    }
}

/** The tabs of an artist's page. */
private enum class PageTab(val label: String) { MUSIC("Music"), EVENTS("Events") }

/** The width of the page in dp, also beside a navigation rail. */
@Composable
internal fun rememberPageWidth(): Dp {
    val wide = widePageWidth()
    if (wide > 0.dp) return wide
    val window = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) { window.toDp() }
}

/** Where the header's parts are: the photo has three quarters of the width, but never more than half of the window. */
@Composable
private fun rememberHeaderPlaces(list: LazyListState, pageWidth: Dp): HeaderPlaces {
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize.height
    val status = WindowInsets.statusBars.getTop(density)
    val measured = rememberSaveable(saver = HeaderPlaces.Measured.Saver) { HeaderPlaces.Measured() }
    return remember(list, pageWidth, density, window, status) {
        with(density) {
            val bar = status + BarHeight.roundToPx()
            // Room for the name below the bar stays also in a low window.
            val photo = min(pageWidth * 0.75f, TallestPhoto).roundToPx().coerceAtMost(window / 2).coerceAtLeast(bar + 96.dp.roundToPx())
            HeaderPlaces(photo, bar, list, measured)
        }
    }
}

private val TallestPhoto = 360.dp

/** Everything on an artist's page that scrolls: the header without its photo, and the sections of the tab [open]. */
@Composable
private fun ArtistList(
    list: LazyListState,
    artist: ArtistOverviewModel,
    songs: List<SongsModel>,
    places: HeaderPlaces,
    column: Dp,
    open: PageTab,
    hasTabs: Boolean,
    model: ArtistViewModel,
    actions: ArtistActions,
    navController: NavController,
    onBadge: () -> Unit,
    onMenu: (SongsModel) -> Unit,
) {
    val unavailable = rememberOfflineUnavailableTrackIds(songs)
    var allSongs by rememberSaveable { mutableStateOf(false) }
    var kind by rememberSaveable { mutableStateOf<ReleaseKind?>(null) }
    val card = cardWidth(column)
    val steps = rememberListSteps(allSongs, kind)
    CompositionLocalProvider(LocalListSteps provides steps) {
        LazyColumn(state = list, contentPadding = pagePadding(bottom = bottomChromeInset()), modifier = Modifier.fillMaxSize()) {
            item(key = "header") {
                Column(Modifier.onSizeChanged { places.height = it.height }) {
                    ArtistHeader(artist, songs, places, column, model, actions, navController, onBadge)
                }
            }
            if (hasTabs) item(key = "tabs") { Spacer(Modifier.height(TabHeight)) }
            if (open == PageTab.EVENTS) {
                item(key = "events") {
                    // The header can be scrolled away also over a short list.
                    val rest = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height - places.bar).toDp() } - TabHeight - EndSpace - bottomChromeInset()
                    Column(Modifier.heightIn(min = rest).padding(top = 24.dp)) {
                        artist.events.take(SHOWN_EVENTS).forEach { EventRow(it, artist.name) }
                        if (artist.eventCount > SHOWN_EVENTS) ListPill("See all events", actions::openEvents)
                    }
                }
            } else {
                popular(artist, songs, unavailable, allSongs, { steps.begin { allSongs = !allSongs } }, model, actions, onMenu)
                releases(artist, kind, { steps.begin { kind = it } }, actions)
                playlists("featuring", artist.featuring, card, named = false, actions) { Lang.format("Featuring {}", artist.name) }
                about(artist, column, actions)
                playlists("own playlists", artist.ownPlaylists, card, named = true, actions) { Lang.t("Artist Playlists") }
                others(artist, card, actions)
            }
            item(key = "end") { Spacer(Modifier.height(EndSpace)) }
        }
    }
}

/** The space below the last part of the page. */
private val EndSpace = 40.dp

/** The name, the listeners and the buttons over and under the photo, and the way to a new album. */
@Composable
private fun ArtistHeader(
    artist: ArtistOverviewModel,
    songs: List<SongsModel>,
    places: HeaderPlaces,
    column: Dp,
    model: ArtistViewModel,
    actions: ArtistActions,
    navController: NavController,
    onBadge: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val badge = if (artist.verified) 42.dp else 8.dp
    Box(Modifier.fillMaxWidth().height(with(density) { places.photo.toDp() }), contentAlignment = Alignment.BottomStart) {
        ArtistTitle(
            artist.name,
            artist.verified,
            width = with(density) { (column - 32.dp).roundToPx() },
            room = places.photo - places.bar - with(density) { badge.roundToPx() },
            onBadge = onBadge,
            modifier = Modifier.onSizeChanged { places.nameTop = places.photo - it.height },
        )
    }
    Text(
        listenersText(artist.monthlyListeners),
        color = if (AppBackground.luminance() < 0.4f) lerp(PageGrey, AppBackground, 0.2f) else ZiroTextPrimary.copy(alpha = 0.7f),
        fontSize = 16.sp,
        lineHeight = 22.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
    )
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(TouchHeight).padding(start = 16.dp, end = 18.dp)) {
        if (artist.id.isNotBlank()) {
            ArtistPreviewCard(artist.id, artist.name, songs, navController)
            if (rememberBlocked(artist.id, artist.name)) {
                MarkButton(ArtistGlyphs.Blocked, "Allow to play this artist", { BlockedArtists.set(context, artist.id, artist.name, false) }, tint = ZiroTextPrimary)
            } else {
                FollowPill(artist.id, artist.name)
            }
        }
        Spacer(Modifier.weight(1f))
        if (songs.isNotEmpty()) {
            val shuffle = ShuffleModeState.wire.value != SpotifyShuffleMode.OFF.wireValue
            ShuffleButton(shuffle, { SpotifyWebPlayer.setSpotifyShuffleMode(if (shuffle) SpotifyShuffleMode.OFF else SpotifyShuffleMode.SHUFFLE) })
            Spacer(Modifier.size(2.dp))
            PlayCircle(rememberPlaying(songs, model).value, actions::play)
        }
    }
    val fresh = remember(artist.leadingReleases) { newAlbum(artist.leadingReleases.firstOrNull { it.spotifyId == artist.latestReleaseId }) }
    if (fresh != null) NewAlbumStrip(fresh) { actions.openRelease(fresh) }
}

/** Whether one of [songs] plays now. */
@Composable
private fun rememberPlaying(songs: List<SongsModel>, model: ArtistViewModel): State<Boolean> = remember(songs, model) {
    derivedStateOf { model.currentSongPlayingState.value && songs.any { PlaybackTransitionGuard.isCurrent(it, model.currentSongId.value) } }
}

/** The way to an album that has just come out. */
@Composable
private fun NewAlbumStrip(album: AlbumsModel, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 16.dp)
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(ZiroTextPrimary.copy(alpha = 0.1f))
            .clickable(remember { MutableInteractionSource() }, VeilPress(ZiroTextPrimary), role = Role.Button, onClick = onClick)
            .padding(start = 8.dp, end = 3.dp),
    ) {
        CoverPicture(album.coverUri, 24.dp)
        Text(
            "Listen to the new album",
            color = ZiroTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        Icon(ArtistGlyphs.Forward, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(24.dp))
    }
}

/** How many popular songs a page lists at first, and how many after "See more". */
private const val FEW_SONGS = 5
private const val ALL_SONGS = 10

/** The popular songs: five of them and the top of a sixth, or all ten. */
private fun LazyListScope.popular(
    artist: ArtistOverviewModel,
    songs: List<SongsModel>,
    unavailable: Set<Int>,
    all: Boolean,
    onAll: () -> Unit,
    model: ArtistViewModel,
    actions: ArtistActions,
    onMenu: (SongsModel) -> Unit,
) {
    if (songs.isEmpty()) return
    val more = songs.size > FEW_SONGS
    item(key = "popular") { SectionHeading("Popular", above = 28.dp, onShowAll = if (artist.id.isBlank()) null else ({ actions.openDiscography(songs = true) })) }
    val count = songs.size.coerceAtMost(if (all) ALL_SONGS else FEW_SONGS + 1)
    items(count, key = { "song " + songs[it].id }) { index ->
        val song = songs[index]
        val plays = artist.topTracks.getOrNull(index)?.playcount
        RowMotion {
            Fading(!all && index == FEW_SONGS) {
                ArtistSongRow(
                    song = song,
                    place = index + 1,
                    line = plays?.let(::playsText) ?: song.singer,
                    current = PlaybackTransitionGuard.isCurrent(song, model.currentSongId.value),
                    playing = model.currentSongPlayingState.value,
                    unavailable = song.id in unavailable,
                    onPlay = { actions.playRow(index) },
                    onQueue = { actions.queue(song) },
                    onMenu = { onMenu(song) },
                )
            }
        }
    }
    if (more) item(key = "more songs") { RowMotion { Exchanged(all) { ListPill(if (it) "See less" else "See more", onAll) } } }
}

/** The latest and the most popular releases, with chips for their kinds. */
private fun LazyListScope.releases(artist: ArtistOverviewModel, kind: ReleaseKind?, onKind: (ReleaseKind?) -> Unit, actions: ArtistActions) {
    val leading = artist.leadingReleases.ifEmpty { artist.popularReleases }.ifEmpty { artist.discography }.take(SHOWN_RELEASES)
    if (leading.isEmpty()) return
    val all = artist.discography.ifEmpty { artist.popularReleases }
    val kinds = ReleaseKind.among(leading + all)
    val chosen = kind?.takeIf { it in kinds }
    val rows = shownReleases(leading, all, chosen)
    val known = maxOf(all.size, leading.size)
    item(key = "releases") {
        SectionMotion { SectionHeading("Popular releases", above = 36.dp, onShowAll = if (artist.id.isBlank()) null else ({ actions.openDiscography(songs = false) })) }
    }
    if (kinds.size > 1) {
        item(key = "release chips") {
            SectionMotion {
                ChipRow {
                    PageChip(Lang.t("All"), chosen == null, { onKind(null) })
                    kinds.forEach { PageChip(Lang.t(it.label), chosen == it, { onKind(it) }) }
                }
            }
        }
    }
    items(rows, key = { "release " + it.spotifyId.ifEmpty { it.name } }) { release ->
        RowMotion { ReleaseRow(release, latest = chosen == null && release.spotifyId == artist.latestReleaseId, onClick = { actions.openRelease(release) }) }
    }
    if (known > SHOWN_RELEASES && artist.id.isNotBlank()) {
        item(key = "discography") { RowMotion { ListPill("See discography", { actions.openDiscography(songs = false) }) } }
    }
}

/** A row of playlists: those that feature the artist, with what they hold, or the artist's own, with their names. */
private fun LazyListScope.playlists(
    key: String,
    playlists: List<ArtistPlaylist>,
    card: Dp,
    named: Boolean,
    actions: ArtistActions,
    title: @Composable () -> String,
) {
    if (playlists.isEmpty()) return
    item(key = key) {
        SectionMotion {
            SectionHeading(title(), below = AboveCards)
            // Those with a name and an owner have the same lines each.
            val textHeight = if (named) 0.dp else tallestText(playlists, card) {
                listOf(CardText(Lang.name(it.description.ifBlank { it.name }), 13f, 17.5f, atMost = if (it.description.isBlank()) 1 else 2))
            }
            CardRow(playlists, { it.id }) { playlist ->
                PageCard(
                    playlist.coverUri,
                    card,
                    { actions.openPlaylist(playlist) },
                    title = playlist.name.takeIf { named || playlist.description.isBlank() },
                    text = if (named) playlist.owner else playlist.description,
                    textLines = if (named) 1 else 2,
                    spareLine = named,
                    textHeight = textHeight,
                )
            }
        }
    }
}

/** Cards side by side that scroll across the whole page. */
@Composable
private fun <T> CardRow(cards: List<T>, key: (T) -> Any, card: @Composable (T) -> Unit) {
    LazyRow(
        modifier = Modifier.acrossPage(),
        contentPadding = pagePadding(side = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(cards, key = { index, it -> "$index ${key(it)}" }) { _, it -> card(it) }
    }
}

private fun LazyListScope.about(artist: ArtistOverviewModel, column: Dp, actions: ArtistActions) {
    if (artist.monthlyListeners == null && artist.biography.isNullOrBlank()) return
    item(key = "about") {
        SectionMotion {
            SectionHeading("About", below = 8.dp)
            AboutCard(artist, column - 32.dp, actions::openAbout)
        }
    }
}

/** The artists whom the same listeners play, and the releases of others on which this artist is heard. */
private fun LazyListScope.others(artist: ArtistOverviewModel, card: Dp, actions: ArtistActions) {
    if (artist.relatedArtists.isNotEmpty()) {
        item(key = "fans") {
            SectionMotion {
                SectionHeading("Fans also like", below = AboveCards)
                CardRow(artist.relatedArtists, { it.id }) { other ->
                    PageCard(other.coverUri, card, { actions.openArtist(other) }, title = other.name, round = true)
                }
            }
        }
    }
    if (artist.appearsOn.isNotEmpty()) {
        item(key = "appears on") {
            SectionMotion {
                SectionHeading("Appears on", below = AboveCards)
                CardRow(artist.appearsOn, { it.spotifyId }) { release ->
                    PageCard(release.coverUri, card, { actions.openOther(release) }, title = release.name, text = releaseLine(release))
                }
            }
        }
    }
}
