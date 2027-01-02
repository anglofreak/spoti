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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.modes.AppModes
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.podcast.ShowOptions
import com.music.spotui.podcast.rememberDownloadedEpisodes
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.OutlinedPill
import com.music.spotui.ui.artist.keepsTaps
import com.music.spotui.ui.artist.pressed
import com.music.spotui.ui.artist.readFirst
import com.music.spotui.ui.artist.rememberPress
import com.music.spotui.ui.components.BarTitle
import com.music.spotui.ui.components.FAR
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.PAGE_HEAD
import com.music.spotui.ui.components.height
import com.music.spotui.ui.components.passed
import com.music.spotui.ui.components.scrolled
import com.music.spotui.ui.navigation.audiobookRoute
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.podcastChartsRoute
import com.music.spotui.ui.navigation.showSettingsRoute
import com.music.spotui.ui.podcast.EpisodeChoiceLine
import com.music.spotui.ui.podcast.EpisodeFilter
import com.music.spotui.ui.podcast.EpisodeOrderSheet
import com.music.spotui.ui.podcast.EpisodeReelCard
import com.music.spotui.ui.podcast.EpisodeRow
import com.music.spotui.ui.podcast.EpisodeRowActions
import com.music.spotui.ui.podcast.EpisodeSort
import com.music.spotui.ui.podcast.PodcastChartPages
import com.music.spotui.ui.podcast.ShadedMark
import com.music.spotui.ui.podcast.ShowAbout
import com.music.spotui.ui.podcast.ShowHead
import com.music.spotui.ui.podcast.ShowHeadActions
import com.music.spotui.ui.podcast.ShowHeadState
import com.music.spotui.ui.podcast.ShowMenuSheet
import com.music.spotui.ui.podcast.ShowTab
import com.music.spotui.ui.podcast.ShowTabs
import com.music.spotui.ui.podcast.SimilarShowRow
import com.music.spotui.ui.podcast.TrailerCard
import com.music.spotui.ui.podcast.episodeRows
import com.music.spotui.ui.podcast.episodeToPlay
import com.music.spotui.ui.podcast.playEpisode
import com.music.spotui.ui.podcast.rememberBell
import com.music.spotui.ui.podcast.rememberEpisodeMenu
import com.music.spotui.ui.podcast.shareShow
import com.music.spotui.ui.podcast.songsFrom
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.ShowViewModel
import com.music.spotui.ui.window.LocalPageEdges
import com.music.spotui.ui.window.drawToEdge
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.AppNotice
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The height of the bar below the status bar, and of the field "Find in this show" with its margin. */
private val BAR = 52.dp
private val FIND = 48.dp

private const val HEAD = PAGE_HEAD
private const val TABS = "tabs"

/**
 * Podcast show page in the layout of the official app: cover, name and buttons on a backdrop in
 * the cover's colour, and below them the episodes, what the show is about, and shows like it.
 * The names of these parts stay under the bar while the page is scrolled, and pulling the page
 * down opens a field that finds episodes. Episodes are read page by page as the list scrolls.
 *
 * Tapping an episode opens its page ([EpisodeScreen]). Its play button queues it and the episodes
 * listed after it and starts playback, which resumes where the listener stopped (see
 * [PodcastProgress]). Episodes released since the previous visit to the show are marked New (see
 * [PodcastExtras]).
 */
@Composable
fun ShowScreen(navController: NavController, showId: String, showName: String = "") {
    val vm: ShowViewModel = hiltViewModel()
    val context = LocalContext.current
    LaunchedEffect(showId) { vm.loadShow(context, showId) }

    val show by vm.show.collectAsState()
    // Audiobooks have their own page, which looks for a free recording of the book.
    LaunchedEffect(show?.audiobook) {
        val book = show?.takeIf { it.audiobook } ?: return@LaunchedEffect
        navController.popBackStack()
        navController.navigate(audiobookRoute(book.id, book.name, book.authors.firstOrNull() ?: book.publisher, book.cover))
    }
    val episodes by vm.episodes.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val moreFailed by vm.moreFailed.collectAsState()
    val oldestFirst by vm.oldestFirst.collectAsState()
    val following by vm.following.collectAsState()
    val similar by vm.similar.collectAsState()
    val progressRevision by PodcastProgress.revision.collectAsState()
    val downloaded = rememberDownloadedEpisodes()

    var tab by rememberSaveable { mutableStateOf(ShowTab.EPISODES) }
    var filter by rememberSaveable { mutableStateOf(EpisodeFilter.ALL) }
    var unplayedFirst by remember { mutableStateOf(PodcastExtras.unplayedFirst(context)) }
    val sort = if (oldestFirst) EpisodeSort.OLDEST else if (unplayedFirst) EpisodeSort.UNPLAYED_FIRST else EpisodeSort.NEWEST
    val query = rememberSaveable { mutableStateOf("") }
    var ordering by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }

    // Progress of every listed episode, read again whenever any progress changes.
    val progress = remember(episodes, progressRevision) { episodes.associate { it.id to PodcastProgress.entry(context, it.id) } }
    val shown = remember(episodes, progress, downloaded, filter, sort, query.value) { episodeRows(episodes, progress, downloaded, filter, sort, query.value) }
    val visit = rememberVisit(showId)
    val newIds = remember(episodes, progress, visit) { visit.newOf(episodes, progress) }

    val player: PlayerViewModel = hiltViewModel()
    val menu = rememberEpisodeMenu(navController)
    val optionsRevision by ShowOptions.revision.collectAsState()
    val tells = remember(showId, optionsRevision, following) { following && ShowOptions.tells(context, showId) }

    /** The episodes that play after one another: [list], without the finished ones when the listener passes them over. */
    fun row(list: List<EpisodeInfo>, first: EpisodeInfo) =
        if (ShowOptions.replays(context, showId)) list else list.filter { it.id == first.id || progress[it.id]?.played != true }
    val rowActions = EpisodeRowActions(
        open = { episode ->
            val known = if (episode.showId.isBlank()) episode.copy(showId = showId) else episode
            EpisodePages.open(navController, known, songsFrom(row(shown, episode), episode))
        },
        play = { episode -> playEpisode(row(shown, episode), episode, player, navController) },
        queue = { player.addToQueue(it.song) },
        menu = menu,
    )
    fun follow() = vm.toggleFollow(context) { _, ok -> if (!ok) AppNotice.error(Lang.t("Couldn't update your library")) }
    val bell = rememberBell(showId, tells) { if (!following) follow() }

    // Only the play button reads it, so the page itself does not run again when playback starts or pauses.
    val playing = remember(episodes) { derivedStateOf { episodes.any { it.song.id == vm.currentSongId.value } && vm.currentSongPlayingState.value } }
    val cover = show?.cover?.ifBlank { null } ?: episodes.firstOrNull()?.cover.orEmpty()
    val backdrop = rememberShowBackdrop(cover)
    val listState = rememberEpisodeListState(vm, episodes, following = tab == ShowTab.EPISODES)
    val reveal = rememberFindBarReveal(listState, query)
    val finding by remember { derivedStateOf { reveal.held() } }
    val scope = rememberCoroutineScope()

    val status = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
    val top = status + BAR
    val edges = LocalPageEdges.current
    val pinned by remember { derivedStateOf { !finding && listState.passed(TABS) } }
    val filled = remember(finding) { { if (finding) 1f else passed(listState.scrolled(), listState.height(HEAD), 0.06f, 0.24f) } }

    fun openTab(next: ShowTab) {
        if (next == tab) return
        val stay = pinned
        tab = next
        if (next == ShowTab.MORE) vm.loadSimilar(context)
        // The bar with the parts' names keeps its place; the part opened starts below it.
        if (stay) scope.launch { listState.scrollToItem(TABS_AT) }
    }
    LaunchedEffect(tab) { if (tab == ShowTab.MORE) vm.loadSimilar(context) }

    @Composable
    fun Parts() = Column(Modifier.fillMaxWidth()) {
        ShowTabs(tab, ::openTab)
        if (tab == ShowTab.EPISODES) EpisodeChoiceLine(filter, sort) { ordering = true }
    }

    Box(
        Modifier.fillMaxSize().background(AppBackground).drawBehind {
            // The colour ends where the page is black in the official app, and goes up with the page.
            val gone = listState.scrolled().takeIf { it != FAR } ?: return@drawBehind
            val fade = 330.dp.toPx() + top.toPx()
            drawToEdge(edges, Brush.verticalGradient(0f to lerp(backdrop.value, Color.Black, 0.52f), 1f to AppBackground, startY = -gone, endY = fade - gone))
        },
    ) {
        LazyColumn(
            state = listState,
            contentPadding = pagePadding(top = top, bottom = bottomChromeInset() + 24.dp),
            modifier = Modifier.fillMaxSize().nestedScroll(reveal.connection),
        ) {
            item(key = "find") { FindRow(reveal, query, "Find in this show") }
            if (!finding) {
                item(key = HEAD) {
                    ShowHead(
                        show,
                        showName,
                        cover,
                        ShowHeadState(AppModes.spotifyEnabled(context), following, tells, playing.takeIf { episodes.isNotEmpty() }),
                        ShowHeadActions(
                            follow = ::follow,
                            bell = bell,
                            settings = { navController.navigate(showSettingsRoute(showId)) },
                            chart = { navController.navigate(podcastChartsRoute(PodcastChartPages.TOP)) },
                            play = {
                                val index = episodeToPlay(episodes, progress)
                                if (playing.value) SongPlayer.togglePlayback() else episodes.getOrNull(index)?.let { playEpisode(row(episodes, it), it, player, navController) }
                            },
                        ),
                        previews = { EpisodeReelCard(SpotifyWatchFeed.SHOW, showId, navController) },
                    )
                }
                // The row is there without a trailer too, so the parts' names keep their number.
                item(key = "trailer") {
                    show?.trailer?.let { trailer ->
                        val plays = trailer.song.id == vm.currentSongId.value && vm.currentSongPlayingState.value
                        TrailerCard(trailer, cover, plays, onPlay = { playEpisode(listOf(trailer), trailer, player, navController) }, onMenu = { menu(trailer) }) { rowActions.open(trailer) }
                    }
                }
                item(key = TABS) { Parts() }
            }
            when {
                finding || tab == ShowTab.EPISODES -> episodeItems(
                    shown = shown,
                    known = episodes.isNotEmpty(),
                    loading = loading,
                    failed = error && episodes.isEmpty(),
                    moreFailed = moreFailed,
                    onRetry = { vm.retry(context) },
                    onMore = { vm.loadMore(context) },
                ) { episode ->
                    EpisodeRow(
                        episode = episode,
                        entry = progress[episode.id],
                        isDownloaded = episode.song.url in downloaded,
                        isNew = episode.id in newIds,
                        isCurrent = episode.song.id == vm.currentSongId.value,
                        isPlaying = vm.currentSongPlayingState.value,
                        actions = rowActions,
                    )
                }
                tab == ShowTab.ABOUT -> item(key = "about") { show?.let { ShowAbout(it) } ?: Loader() }
                else -> similarItems(similar, navController)
            }
        }
        if (pinned) {
            Box(Modifier.padding(top = top).fillMaxWidth().drawBehind { drawToEdge(edges, SolidColor(AppBackground)) }.insidePage()) { Parts() }
        }
        val far by remember { derivedStateOf { pinned && listState.lastScrolledBackward && listState.firstVisibleItemIndex >= TABS_AT + 4 } }
        ToTopPill(far && tab == ShowTab.EPISODES, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomChromeInset() + 12.dp)) {
            scope.launch { listState.animateScrollToItem(TABS_AT) }
        }
        val title = Lang.name(show?.name ?: showName)
        Box(
            Modifier
                .readFirst()
                .keepsTaps { filled() > 0.5f }
                .fillMaxWidth()
                .height(top)
                .drawBehind { drawToEdge(edges, SolidColor(lerp(backdrop.value, Color.Black, 0.62f)), alpha = filled()) }
                .insidePage()
                .padding(top = status),
        ) {
            ShadedMark(ArtistGlyphs.Back, "Back", { navController.navigateUp() }, Modifier.align(Alignment.CenterStart).padding(start = 10.dp)) { 1f - filled() }
            BarTitle(title, Modifier.align(Alignment.Center).padding(horizontal = 64.dp)) { if (finding) 1f else passed(listState.scrolled(), listState.height(HEAD), 0.22f, 0.36f) }
            if (show != null) {
                ShadedMark(ArtistGlyphs.Dots, "More options", { menuOpen = true }, Modifier.align(Alignment.CenterEnd).padding(end = 10.dp)) { 1f - filled() }
            }
        }
    }

    if (ordering) {
        EpisodeOrderSheet(
            filter,
            sort,
            onFilter = { filter = it },
            onSort = { chosen ->
                unplayedFirst = chosen == EpisodeSort.UNPLAYED_FIRST
                PodcastExtras.setUnplayedFirst(context, unplayedFirst)
                vm.setOldestFirst(context, chosen == EpisodeSort.OLDEST)
            },
            onDismiss = { ordering = false },
        )
    }
    show?.takeIf { menuOpen }?.let {
        ShowMenuSheet(it, AppModes.spotifyEnabled(context), following, onShare = { shareShow(it) }, onFollow = ::follow) { menuOpen = false }
    }
}

/** The button that leads back to the first episode, there while a long list is scrolled up again. */
@Composable
private fun ToTopPill(shown: Boolean, modifier: Modifier, onClick: () -> Unit) = AnimatedVisibility(shown, modifier, enter = fadeIn(tween(120)), exit = fadeOut(tween(120))) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Box(
        Modifier
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .padding(8.dp)
            .pressed(press, 0.95f, 0.8f)
            .heightIn(min = 33.dp)
            .background(Color.White, CircleShape)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(Lang.t("Back to the top"), color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
}

/** The place of the row with the parts' names in the list. */
private const val TABS_AT = 3

/** Whether the row [key] has reached the bar or gone below it. */
private fun LazyListState.passed(key: String): Boolean {
    val rows = layoutInfo.visibleItemsInfo
    val row = rows.firstOrNull { it.key == key } ?: return firstVisibleItemIndex > TABS_AT
    return row.offset <= 0 && rows.first().index > 0
}

/** The field that finds episodes. It opens by pulling the page down and stays while it is in use. */
@Composable
internal fun FindRow(reveal: FindBarReveal, query: MutableState<String>, hint: String) {
    val full = with(LocalDensity.current) { FIND.roundToPx() }
    reveal.full = full.toFloat()
    PlaybackPlaylistUi.enter(query, null)
    androidx.compose.runtime.DisposableEffect(reveal) { onDispose { reveal.use.focused = false } }
    Box(
        Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
            val open = reveal.shown.coerceIn(0f, reveal.full).roundToInt()
            val field = measurable.measure(constraints.copy(minHeight = 0, maxHeight = full))
            layout(field.width, open) { field.place(0, open - field.height) }
        },
    ) {
        PlaylistFindBar(
            query = query.value,
            onQueryChange = { query.value = it },
            sort = PlaylistSort(PlaylistSortField.CUSTOM),
            onSortChange = {},
            modifier = Modifier.height(FIND).padding(start = 16.dp, end = 16.dp).graphicsLayer { alpha = ((reveal.shown / full - 0.35f) / 0.65f).coerceIn(0f, 1f) },
            sortChips = false,
            hint = hint,
            onFocusChange = { reveal.use.focused = it },
        )
    }
}

private fun LazyListScope.episodeItems(
    shown: List<EpisodeInfo>,
    known: Boolean,
    loading: Boolean,
    failed: Boolean,
    moreFailed: Boolean,
    onRetry: () -> Unit,
    onMore: () -> Unit,
    row: @Composable (EpisodeInfo) -> Unit,
) {
    if (failed) item(key = "failed") {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(Lang.t("Couldn't load this show"), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            OutlinedPill(Lang.t("Try again"), onRetry)
        }
    }
    items(shown, key = { it.id }, contentType = { "episode" }) { row(it) }
    if (loading) {
        item(key = "loading") { Loader() }
    } else if (shown.isEmpty() && known) {
        item(key = "none") {
            Text(Lang.t("No episodes match the current filters"), color = ZiroTextSecondary, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
        }
    }
    if (moreFailed) item(key = "more-failed") {
        Box(Modifier.fillMaxWidth().padding(18.dp), contentAlignment = Alignment.Center) { OutlinedPill(Lang.t("Try again"), onMore) }
    }
}

/** The shows that the catalog finds similar. */
private fun LazyListScope.similarItems(similar: List<ShowInfo>?, navController: NavController) {
    if (similar == null) {
        item(key = "similar") { Loader() }
    } else if (similar.isEmpty()) {
        item(key = "similar") {
            Text(Lang.t("No podcasts to show right now"), color = ZiroTextSecondary, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
        }
    } else {
        items(similar, key = { "similar " + it.id }, contentType = { "similar" }) { SimilarShowRow(it, navController) }
    }
}

/** This visit to a show, which decides which of its episodes are new. */
private class ShowVisit(private val previous: Long, private val openedAt: Long, private val marksNew: Boolean) {
    /** The ids of the [episodes] released since the previous visit of which nothing was heard. */
    fun newOf(episodes: List<EpisodeInfo>, progress: Map<String, PodcastProgress.Entry?>): Set<String> {
        if (!marksNew) return emptySet()
        return episodes.filter { episode ->
            val entry = progress[episode.id]
            PodcastExtras.isNew(
                PodcastExtras.releaseMs(episode.releaseDate),
                previous,
                openedAt,
                heard = entry != null && (entry.played || entry.positionMs > 0),
            )
        }.mapTo(HashSet()) { it.id }
    }
}

/**
 * The previous visit decides which episodes are new; this visit is recorded for next time.
 * Saved with the screen, so a recreated screen does not record a second visit.
 */
@Composable
private fun rememberVisit(showId: String): ShowVisit {
    val context = LocalContext.current
    val marksNew = remember { PodcastExtras.newMarks(context) }
    val previous = rememberSaveable(showId) { PodcastExtras.visit(context, showId) }
    val openedAt = rememberSaveable(showId) { System.currentTimeMillis() }
    return remember(previous, openedAt) { ShowVisit(previous, openedAt, marksNew) }
}

/** The colour of the show's [cover], to which the page turns once it is known. Only the drawing of the page reads it. */
@Composable
private fun rememberShowBackdrop(cover: String): State<Color> {
    val context = LocalContext.current
    var tint by remember { mutableStateOf(Palette.known(cover) ?: Color(0xFF3A3A3A)) }
    val backdrop = animateColorAsState(tint, label = "show-tint")
    LaunchedEffect(cover) {
        if (cover.isNotBlank()) Palette().extractTintColor(context, cover) { tint = it }
    }
    return backdrop
}

/** The place in the list of [episodes], which are read page by page as it is scrolled and they are shown ([following]). */
@Composable
private fun rememberEpisodeListState(vm: ShowViewModel, episodes: List<EpisodeInfo>, following: Boolean): LazyListState {
    val context: Context = LocalContext.current
    val listState = rememberLazyListState()
    // After the app was ended in the background the episodes are read again, so the place in the
    // list, which the shorter list cannot hold, is taken once they are there.
    val left = remember { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
    LaunchedEffect(episodes.isEmpty()) {
        if (episodes.isNotEmpty() && left.first > listState.firstVisibleItemIndex) listState.scrollToItem(left.first, left.second)
    }
    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearEnd, episodes.size, following) { if (nearEnd && following && episodes.isNotEmpty()) vm.loadMore(context) }
    return listState
}
