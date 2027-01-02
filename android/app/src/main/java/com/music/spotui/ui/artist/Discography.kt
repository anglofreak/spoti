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

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.api.ArtistSong
import com.music.spotui.data.api.ArtistSongList
import com.music.spotui.data.api.ArtistSongLists
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.BarTitle
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.TITLE_FROM
import com.music.spotui.ui.components.TITLE_TO
import com.music.spotui.ui.components.passed
import com.music.spotui.ui.components.scrolledHeading
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIds
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.screens.AddToPlaylistSheet
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.viewmodel.ArtistViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.LocalPageEdges
import com.music.spotui.ui.window.backgroundToEdge
import com.music.spotui.ui.window.drawToEdge
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.CatalogUnavailable
import com.music.spotui.update.RefreshCatalogOnConnectionChange
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlin.math.max

/** The orders of an artist's releases and songs. A second tap on one turns it around. */
internal enum class PageOrder(val label: String) {
    DEFAULT("Default"),
    ALPHABETICAL("Alphabetical"),
    NEWEST("Newest"),
    OLDEST("Oldest"),
    POPULARITY("Popularity"),
}

/** [releases] in the [order], the other way round when [turned]. [leading] are the most popular ones, in their order. */
internal fun ordered(releases: List<AlbumsModel>, leading: List<AlbumsModel>, order: PageOrder, turned: Boolean): List<AlbumsModel> {
    val rows = when (order) {
        PageOrder.DEFAULT -> releases
        PageOrder.ALPHABETICAL -> releases.sortedWith(compareBy(Collator.getInstance()) { it.name })
        PageOrder.NEWEST -> releases.sortedByDescending { it.time }
        PageOrder.OLDEST -> releases.sortedBy { it.time }
        PageOrder.POPULARITY -> {
            val places = leading.withIndex().associate { (place, release) -> release.spotifyId to place }
            releases.sortedBy { places[it.spotifyId] ?: Int.MAX_VALUE }
        }
    }
    return if (turned && order != PageOrder.DEFAULT) rows.reversed() else rows
}

/** The [popular] songs of an artist in their own order, and after them the [others], the most played first. */
internal fun popularFirst(popular: List<ArtistSong>, others: List<ArtistSong>): List<ArtistSong> {
    val same = others.groupBy(ArtistSongLists::recording)
    val first = popular.distinctBy(ArtistSongLists::recording).map { one -> one.copy(released = same[ArtistSongLists.recording(one)]?.first()?.released.orEmpty()) }
    val taken = first.mapTo(HashSet(), ArtistSongLists::recording)
    // A recording can have another length in the two lists, but a song stands in the list only once.
    return (first + others.filter { ArtistSongLists.recording(it) !in taken }).distinctBy { it.song.id }
}

/** [songs], which come in the order of their popularity, in the [order]. Those without a date stand behind the others. */
internal fun orderedSongs(songs: List<ArtistSong>, order: PageOrder, turned: Boolean): List<ArtistSong> {
    val rows = when (order) {
        PageOrder.DEFAULT, PageOrder.POPULARITY -> songs
        PageOrder.ALPHABETICAL -> songs.sortedWith(compareBy(Collator.getInstance()) { it.song.title })
        PageOrder.NEWEST -> songs.sortedByDescending { it.released }
        PageOrder.OLDEST -> songs.sortedBy { it.released.ifEmpty { "9999" } }
    }
    return if (turned && order != PageOrder.DEFAULT) rows.reversed() else rows
}

/** Everything of an artist: the releases in groups, or all songs. */
@Composable
fun DiscographyScreen(navController: NavController, artistName: String, artistId: String = "", startWithSongs: Boolean = false) {
    val model: ArtistViewModel = hiltViewModel()
    val overview by model.overview.collectAsState()
    LaunchedEffect(artistName, artistId) { model.loadArtistOverview(artistName, artistId) }
    val artist = (overview as? Response.Success)?.data
    var showsSongs by rememberSaveable { mutableStateOf(startWithSongs) }
    var asksForCategory by remember { mutableStateOf(false) }
    if (asksForCategory) {
        fun choose(songs: Boolean) {
            asksForCategory = false
            showsSongs = songs
        }
        ChoiceSheet(
            "Category",
            listOf(
                Choice("Releases", !showsSongs, icon = ArtistGlyphs.Record) { choose(false) },
                Choice("Songs", showsSongs, icon = ArtistGlyphs.Note) { choose(true) },
            ),
        ) { asksForCategory = false }
    }
    val color = remember(artist?.avatarColor, artist?.avatarImage) { headerColor(artist?.avatarColor?.takeIf { artist.avatarImage.isNotBlank() }) }
    val list = rememberLazyListState()
    val status = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
    var header by remember { mutableIntStateOf(0) }
    val page = AppBackground
    val scrolled: () -> Float = list::scrolledHeading
    val bar = with(LocalDensity.current) { (status + BarHeight).toPx() }
    val edges = LocalPageEdges.current
    Box(
        Modifier.fillMaxSize().background(page).drawWithCache {
            val end = max(header.toFloat(), bar + 1f)
            val fall = Brush.verticalGradient(0f to color, bar / end to color.copy(alpha = 0.75f), 1f to color.copy(alpha = 0f), startY = 0f, endY = end)
            onDrawBehind {
                val scroll = scrolled()
                if (artist != null && scroll < end) translate(top = -scroll) { drawToEdge(edges, fall, height = end) }
            }
        },
    ) {
        if (artist != null) {
            val top: @Composable (String, @Composable () -> Unit) -> Unit = { count, chips ->
                DiscographyTop(artist, showsSongs, count, status, { asksForCategory = true }, { header = it }, { 1f - passed(scrolled(), header - bar, 0f, TITLE_TO) }, chips)
            }
            if (showsSongs) SongsOfArtist(navController, model, artist, list, top) else ReleasesOfArtist(navController, artist, list, top)
        } else if (overview is Response.Error) {
            val reload = { model.reloadArtistOverview(artistName, artistId) }
            RefreshCatalogOnConnectionChange(reload)
            CatalogUnavailable("Couldn't load this artist", Modifier.fillMaxSize(), reload)
        } else {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), color = ZiroRed, strokeWidth = 3.dp)
        }
        // The bar takes its colour once the title has gone under it.
        Box(Modifier.fillMaxWidth().height(status + BarHeight).readFirst().keepsTaps { scrolled() > bar * 0.3f }) {
            Spacer(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = (scrolled() / (bar * 0.6f)).coerceIn(0f, 1f) }
                    .backgroundToEdge(barBrush(color)),
            )
            MarkButton(
                ArtistGlyphs.Back,
                "Back",
                { navController.navigateUp() },
                Modifier.padding(start = 4.dp, top = status + 3.5.dp),
                tint = Color.White,
            )
            if (artist != null) BarTitle(if (showsSongs) "Songs" else "Releases", Modifier.padding(top = status).fillMaxWidth().height(BarHeight - 1.dp).padding(horizontal = 60.dp)) { passed(scrolled(), header - bar, TITLE_FROM, TITLE_TO) }
        }
    }
}

// Around a name in a line of another direction, so that the number after it stays with its own words.
private const val ISOLATE = "\u2068"
private const val ISOLATE_END = "\u2069"

/** The title with its arrow and the artist, of which [left], from 0 to 1, is still seen while they go under the bar, and the [chips]. */
@Composable
private fun DiscographyTop(
    artist: ArtistOverviewModel,
    songs: Boolean,
    count: String,
    status: Dp,
    onCategory: () -> Unit,
    onHeight: (Int) -> Unit,
    left: () -> Float,
    chips: @Composable () -> Unit,
) {
    Column(Modifier.onSizeChanged { onHeight(it.height) }.padding(top = status + BarHeight + 12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .graphicsLayer { alpha = left() }
                .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClickLabel = Lang.t("Category"), onClick = onCategory)
                .padding(horizontal = 16.dp),
        ) {
            Text(
                if (songs) "Songs" else "Releases",
                color = Color.White,
                fontSize = 32.sp,
                lineHeight = 36.sp,
                letterSpacing = HeadingSpacing,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            Icon(ArtistGlyphs.DownLarge, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.graphicsLayer { alpha = left() }.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp)) {
            ArtistPicture(artist.avatarImage, 24.dp)
            // On a light page the colour of the header has mostly faded at this height.
            val light = AppBackground.luminance() > 0.4f
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = if (light) ZiroTextPrimary else Color.White, fontWeight = FontWeight.Bold)) { append(ISOLATE + artist.name + ISOLATE_END) }
                    if (count.isNotEmpty()) append(" · $count")
                },
                color = if (light) ZiroTextPrimary.copy(alpha = 0.7f) else PageGrey,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        chips()
        HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.5.dp), color = ZiroTextPrimary.copy(alpha = 0.14f))
    }
}

@Composable
private fun ReleasesOfArtist(
    navController: NavController,
    artist: ArtistOverviewModel,
    list: LazyListState,
    top: @Composable (String, @Composable () -> Unit) -> Unit,
) {
    val all = remember(artist) { artist.discography.ifEmpty { artist.popularReleases } }
    var kind by rememberSaveable { mutableStateOf<ReleaseKind?>(null) }
    var order by rememberSaveable { mutableStateOf(PageOrder.DEFAULT) }
    var turned by rememberSaveable { mutableStateOf(false) }
    var closed by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var filters by remember { mutableStateOf(false) }
    var sorts by remember { mutableStateOf(false) }
    val kinds = remember(all) { ReleaseKind.among(all) }
    val rows = remember(all, kind, order, turned) { ordered(all.filter { kind == null || ReleaseKind.of(it) == kind }, artist.leadingReleases, order, turned) }
    if (filters) {
        val choices = listOf(Choice("All", kind == null, all.size) { kind = null; filters = false }) +
            kinds.map { one -> Choice(one.label, kind == one, all.count { ReleaseKind.of(it) == one }) { kind = one; filters = false } }
        ChoiceSheet("Filter by", choices) { filters = false }
    }
    if (sorts) SortSheet(order, turned, { sorts = false }) { chosen, back -> order = chosen; turned = back; sorts = false }
    val open: (AlbumsModel) -> Unit = { navController.navigate(albumRoute(it.name, it.artists.ifBlank { artist.name }, it.time.take(4), it.spotifyId)) }
    val count = if (artist.discographyPending) "" else if (all.size == 1) Lang.t("1 release") else Lang.format("{} releases", all.size)
    LazyColumn(state = list, contentPadding = pagePadding(bottom = bottomChromeInset()), modifier = Modifier.fillMaxSize()) {
        item(key = "top") {
            top(count) {
                ChipRow(gap = 12.dp) {
                    PageChip(Lang.t(kind?.label ?: "All"), kind != null, { filters = true }, icon = ArtistGlyphs.Filter)
                    PageChip(Lang.t(if (order == PageOrder.DEFAULT) "Sort" else order.label), false, { sorts = true }, icon = ArtistGlyphs.Order)
                }
            }
        }
        if (order == PageOrder.DEFAULT) groups(artist, rows, kind, closed, { closed = if (it in closed) closed - it else closed + it }, open)
        else items(rows, key = { it.spotifyId.ifEmpty { it.name } }) { release -> RowMotion { ReleaseRow(release, latest = false, onClick = { open(release) }, inList = true) } }
        if (artist.discographyPending) item(key = "pending") {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), color = ZiroRed, strokeWidth = 2.dp) }
        }
        item(key = "end") { Spacer(Modifier.height(24.dp)) }
    }
}

/** The releases under headings that close and open them. The latest release has a group of its own. */
private fun LazyListScope.groups(
    artist: ArtistOverviewModel,
    rows: List<AlbumsModel>,
    kind: ReleaseKind?,
    closed: List<String>,
    onGroup: (String) -> Unit,
    onOpen: (AlbumsModel) -> Unit,
) {
    val latest = rows.firstOrNull { it.spotifyId == artist.latestReleaseId }?.takeIf { kind == null }
    val groups = listOfNotNull(latest?.let { "Latest Release" to listOf(it) }) +
        ReleaseKind.among(rows).map { one -> one.group to rows.filter { ReleaseKind.of(it) == one && it !== latest } }.filter { it.second.isNotEmpty() }
    groups.forEach { (title, releases) ->
        val shut = title in closed
        item(key = "group $title") { RowMotion { GroupHeading(title, releases.size, shut) { onGroup(title) } } }
        if (!shut) items(releases, key = { "$title ${it.spotifyId.ifEmpty { it.name }}" }) { release -> RowMotion { ReleaseRow(release, latest = false, onClick = { onOpen(release) }, inList = true) } }
    }
}

@Composable
private fun GroupHeading(title: String, count: Int, closed: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
    ) {
        Text(title, color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = HeadingSpacing, maxLines = 1, modifier = Modifier.weight(1f).semantics { heading() })
        if (closed) Text("$count", color = PageGrey, fontSize = 13.sp, modifier = Modifier.padding(end = 12.dp))
        Icon(if (closed) ArtistGlyphs.Down else ArtistGlyphs.Up, contentDescription = Lang.t(if (closed) "Expand" else "Collapse"), tint = PageGrey, modifier = Modifier.size(16.dp))
    }
}

/** The sheet with the orders. A tap on the chosen one turns it around. */
@Composable
private fun SortSheet(order: PageOrder, turned: Boolean, onDismiss: () -> Unit, onChoose: (PageOrder, Boolean) -> Unit) {
    val choices = PageOrder.entries.map { one ->
        val chosen = one == order
        Choice(one.label, chosen, end = if (one == PageOrder.DEFAULT) ArtistGlyphs.Check else ArtistGlyphs.ArrowDown, turned = turned) {
            onChoose(one, chosen && one != PageOrder.DEFAULT && !turned)
        }
    }
    ChoiceSheet("Sort by", choices, onDismiss)
}

@Composable
private fun SongsOfArtist(
    navController: NavController,
    model: ArtistViewModel,
    artist: ArtistOverviewModel,
    list: LazyListState,
    top: @Composable (String, @Composable () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val player: PlayerViewModel = hiltViewModel()
    var found by remember(artist.id) { mutableStateOf(ArtistSongList(emptyList(), complete = false)) }
    // The releases come after the first answer about the artist, and the songs are read from them.
    LaunchedEffect(artist.id, artist.discographyPending) {
        if (!artist.discographyPending) ArtistSongLists.of(context, artist).flowOn(Dispatchers.IO).collect { found = it }
    }
    var order by rememberSaveable { mutableStateOf(PageOrder.POPULARITY) }
    var turned by rememberSaveable { mutableStateOf(false) }
    val rows = remember(found, order, turned, artist.topTracks) {
        // The popular songs are known at once and stand there alone until the others are.
        orderedSongs(popularFirst(artist.topTracks.map { ArtistSong(it.song, it.playcount ?: 0, "") }, found.songs), order, turned)
    }
    val songs = remember(rows) { rows.map { it.song } }
    val unavailable = rememberOfflineUnavailableTrackIds(songs)
    var sorts by remember { mutableStateOf(false) }
    if (sorts) SortSheet(order, turned, { sorts = false }) { chosen, back -> order = chosen; turned = back; sorts = false }
    var adding by remember { mutableStateOf<List<SongsModel>?>(null) }
    adding?.let { AddToPlaylistSheet(songs = it, fromId = null, fromRows = emptyList(), onDismiss = { adding = null }) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { song -> SongOptionsSheet(song = song, navController = navController, context = context, onDismiss = { menuSong = null }) }
    fun play(index: Int) {
        val target = PlaybackTransitionGuard.tapIndex(songs, index, PlaybackTransitionGuard.refresh(context)) ?: return
        val picked = songs[target]
        com.music.spotui.ui.components.SongTapAsk.handle(picked) {
            model.updateQueue(songs)
            model.updateSongState(picked.coverUri, picked.title, picked.singer, true, picked.id, target)
            SongPlayer.playPicked(picked.url, context)
            NativePrefetch.row(picked)
        }
    }
    val count = if (!found.complete) "" else if (songs.size == 1) Lang.t("1 song") else Lang.format("{} songs", songs.size)
    LazyColumn(state = list, contentPadding = pagePadding(bottom = bottomChromeInset()), modifier = Modifier.fillMaxSize()) {
        item(key = "top") {
            top(count) {
                // The outlined button is taller to the touch than it looks, and the row with it.
                ChipRow(Modifier.heightIn(min = 48.dp), gap = 12.dp) {
                    PageChip(Lang.t(order.label), false, { sorts = true }, icon = ArtistGlyphs.Order)
                    if (found.complete && songs.isNotEmpty()) MakePlaylist { adding = songs }
                }
            }
        }
        itemsIndexed(rows, key = { _, row -> row.song.id }) { index, row ->
            RowMotion {
                ArtistSongRow(
                    song = row.song,
                    place = null,
                    line = row.song.singer,
                    current = PlaybackTransitionGuard.isCurrent(row.song, model.currentSongId.value),
                    playing = model.currentSongPlayingState.value,
                    unavailable = row.song.id in unavailable,
                    onPlay = { play(index) },
                    onQueue = { player.addToQueue(row.song) },
                    onMenu = { menuSong = row.song },
                    height = 64.4.dp,
                    end = 16.8.dp,
                )
            }
        }
        if (!found.complete) item(key = "pending") {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), color = ZiroRed, strokeWidth = 2.dp) }
        }
        item(key = "end") { Spacer(Modifier.height(24.dp)) }
    }
}

/** The outlined chip that puts all songs of the list into a playlist. */
@Composable
private fun MakePlaylist(onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .heightIn(min = PillHeight)
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .pressed(press, scale = 0.9f, alpha = 0.6f)
            .border(1.dp, PillOutline, CircleShape)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Icon(ArtistGlyphs.Note, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(16.dp))
        Text("Make this a playlist", color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
