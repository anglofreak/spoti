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

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.music.spotui.R
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.home.following.NothingToShow
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.CoverPicture
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.pagePadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SIDE = 16.dp
private val GAP = 16.dp
private val TILE = 110.dp
private val TILE_SHAPE = RoundedCornerShape(12.dp)

/**
 * "Choose podcasts", in the layout of the official app: a grid with the popular shows of each subject, where a tap
 * picks a show and the tile at the end of a subject brings more of them. "Done" follows what was picked.
 */
@Composable
internal fun ChoosePodcastsScreen(navController: NavController) {
    val context = LocalContext.current
    val vm = viewModel { ChoosePodcasts(TopicSource.Catalog(context.applicationContext)) }
    val followedShows by Podcasts.followed.collectAsState()
    val followed = remember(followedShows) { followedShows.orEmpty().mapTo(HashSet()) { it.id } }
    var searching by rememberSaveable { mutableStateOf(false) }
    val grid = rememberLazyGridState()
    LaunchedEffect(Unit) {
        vm.read()
        Podcasts.refreshFollowed(context)
    }
    if (searching) {
        BackHandler { searching = false }
        ShowSearch(
            isOn = { vm.isOn(it, followed) },
            onPick = {
                vm.add(it, followed)
                searching = false
                grid.requestScrollToItem(0)
            },
            onBack = { searching = false },
        )
        return
    }
    val density = LocalDensity.current
    val below = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
    val above = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    BoxWithConstraints(Modifier.fillMaxSize().background(AppBackground)) {
        val page = pagePadding(top = above + 30.dp, bottom = below + 104.dp, side = SIDE)
        val direction = LocalLayoutDirection.current
        val columns = columnsIn(maxWidth - page.calculateStartPadding(direction) - page.calculateEndPadding(direction))
        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(), grid, contentPadding = page) {
            item(key = "title", span = { GridItemSpan(maxLineSpan) }) { Title() }
            item(key = "search", span = { GridItemSpan(maxLineSpan) }) { SearchButton { searching = true } }
            items(vm.found, key = { "found-" + it.id }, contentType = { "show" }) { show ->
                ShowTile(show, vm.isOn(show, followed), { vm.turn(show, followed) }, Modifier.animateItem())
            }
            // The subjects begin in a row of their own.
            if (vm.found.isNotEmpty()) item(key = "end", span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier) }
            val rows = vm.rows
            if (rows == null) item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
                NothingToShow(!vm.failed, vm.failed, "No podcasts to show right now", "", vm::read)
            }
            rows?.forEach { row -> topic(vm, row, columns, followed) }
        }
        Done(
            Modifier.align(Alignment.BottomCenter),
            below,
        ) {
            ChoosePodcasts.apply(context, vm.changes())
            navController.navigateUp()
        }
    }
}

/** How many tiles stand beside each other in [width]: three on a phone, more on a wider page. */
internal fun columnsIn(width: Dp): Int = ((width / (TILE + GAP)).toInt()).coerceIn(3, 8)

/**
 * How many shows a subject has that has [shown] ones now, when [rows] more rows are wanted: together with the
 * tile "More in" they fill whole rows.
 */
internal fun fullRows(shown: Int, columns: Int, rows: Int = 0): Int = ((shown + columns) / columns + rows) * columns - 1

/** The tiles of one subject. Its shows are asked for when its last tile comes into sight. */
private fun LazyGridScope.topic(vm: ChoosePodcasts, row: TopicRow, columns: Int, followed: Set<String>) {
    if (row.complete && row.shown.isEmpty()) return
    val uri = row.topic.uri
    if (row.shown.isEmpty()) {
        items(columns - 1, key = { "$uri-$it" }, contentType = { "empty" }) { EmptyTile() }
    } else {
        items(row.shown, key = { uri + it.id }, contentType = { "show" }) { show ->
            ShowTile(show, vm.isOn(show, followed), { vm.turn(show, followed) }, Modifier.animateItem())
        }
    }
    if (row.complete && row.waiting.isEmpty()) {
        // Without the last tile the row may end early, and the next subject begins in a row of its own.
        if (row.shown.size % columns != 0) item(key = "$uri-end", span = { GridItemSpan(maxCurrentLineSpan) }) { Spacer(Modifier) }
        return
    }
    item(key = "$uri-more", contentType = "more") {
        val scope = rememberCoroutineScope()
        // The first shows, and those that a wider page has room for.
        LaunchedEffect(row, columns) { vm.fill(row, fullRows(row.shown.size, columns)) }
        MoreTile(row, Modifier.animateItem()) { scope.launch { vm.fill(row, fullRows(row.shown.size, columns, rows = 2)) } }
    }
}

@Composable
private fun Title() = Text(
    Lang.t("Choose podcasts"),
    color = ZiroTextPrimary,
    fontSize = 32.sp,
    lineHeight = 38.sp,
    fontWeight = FontWeight.ExtraBold,
    modifier = Modifier.padding(top = 14.dp, bottom = 18.dp).semantics { heading() },
)

/** The field that opens the search, white on a dark page and black on a bright one. */
@Composable
private fun SearchButton(onClick: () -> Unit) = Row(
    Modifier
        .padding(bottom = 24.dp)
        .fillMaxWidth()
        .heightIn(min = 42.dp)
        .clip(RoundedCornerShape(4.dp))
        .background(ZiroTextPrimary)
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    Icon(painterResource(R.drawable.spotishit_tab_search), null, Modifier.size(24.dp), AppBackground)
    Text(Lang.t("Search"), color = AppBackground, fontSize = 15.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun ShowTile(show: ShowInfo, on: Boolean, onClick: () -> Unit, modifier: Modifier) = Tile(
    modifier.semantics { selected = on }.clickable(role = Role.Checkbox, onClick = onClick),
    show.name,
) {
    ResilientArtworkImage(show.cover, Modifier.fillMaxSize().clip(TILE_SHAPE), compact = true)
    AnimatedVisibility(
        on,
        Modifier.align(Alignment.TopEnd),
        enter = scaleIn(tween(200), initialScale = 0.4f) + fadeIn(tween(120)),
        exit = scaleOut(tween(150), targetScale = 0.4f) + fadeOut(tween(150)),
    ) {
        Box(Modifier.offset(2.dp, (-2).dp).size(37.dp).background(AppBackground, CircleShape).padding(3.5.dp).background(ZiroTextPrimary, CircleShape), contentAlignment = Alignment.Center) {
            Icon(ArtistGlyphs.CheckSmall, null, Modifier.size(16.dp), AppBackground)
        }
    }
}

@Composable
private fun EmptyTile() = Tile(Modifier, "") { Box(Modifier.fillMaxSize().background(ZiroTextPrimary.copy(alpha = 0.08f), TILE_SHAPE)) }

/** The last tile of a subject, in its colour: it brings more shows. */
@Composable
private fun MoreTile(row: TopicRow, modifier: Modifier, onClick: () -> Unit) {
    val color = remember(row) { colorOf(row.topic.color) }
    Tile(modifier.clickable(role = Role.Button, onClick = onClick), "") {
        Box(Modifier.fillMaxSize().clip(TILE_SHAPE).background(Brush.verticalGradient(listOf(lerp(color, Color.Black, 0.45f), lerp(color, Color.Black, 0.2f)))), contentAlignment = Alignment.Center) {
            Text(
                Lang.format("More in {}", row.topic.name),
                color = Color.White,
                // A long word has to fit in one line.
                fontSize = if (row.topic.name.split(' ').any { it.length > 11 }) 12.5.sp else 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

/** The colour written as "#rrggbb", or a grey. */
internal fun colorOf(hex: String): Color = hex.removePrefix("#").takeIf { it.length == 6 && it.none { c -> c == '-' || c == '+' } }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) } ?: Color(0xFF535353)

/** One place of the grid: a square with [name] below it. */
@Composable
private fun Tile(modifier: Modifier, name: String, picture: @Composable BoxScope.() -> Unit) = Column(
    modifier.padding(horizontal = GAP / 2, vertical = 8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(TILE_SHAPE), content = picture)
    if (name.isNotEmpty()) Text(
        Lang.name(name),
        color = ZiroTextPrimary,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
    )
}

/** The button over the end of the page, which runs out into the background below it. */
@Composable
private fun Done(modifier: Modifier, below: Dp, onClick: () -> Unit) = Box(
    modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(AppBackground.copy(alpha = 0f), AppBackground))).padding(top = 24.dp, bottom = below + 16.dp),
    contentAlignment = Alignment.Center,
) {
    Box(
        Modifier.heightIn(min = 48.dp).clip(CircleShape).background(ZiroTextPrimary).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(Lang.t("Done"), color = AppBackground, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

/** The search of the page: a field in the bar and the shows that were found. A tap picks one and goes back. */
@Composable
private fun ShowSearch(isOn: (ShowInfo) -> Boolean, onPick: (ShowInfo) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<ShowInfo>?>(null) }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { field.requestFocus() }
    LaunchedEffect(query) {
        val words = query.trim()
        if (words.isEmpty()) {
            results = null
            return@LaunchedEffect
        }
        delay(250)
        withContext(Dispatchers.IO) {
            SpotifyTokenProvider.ensurePublicCatalogToken(context)
            Spotify.searchShows(words, audiobooks = false, limit = 20)
        }.onSuccess { found -> results = found.filterNot { it.audiobook }.map { it.info() } }.onFailure { if (results == null) results = emptyList() }
    }
    Column(Modifier.fillMaxSize().background(AppBackground).imePadding()) {
        Row(
            Modifier.barSurface(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MarkButton(ArtistGlyphs.Back, "Back", onBack, tint = ZiroTextPrimary)
            BasicTextField(
                value = query,
                onValueChange = { if (it.length <= 120) query = it },
                singleLine = true,
                cursorBrush = SolidColor(ZiroTextPrimary),
                textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 16.sp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.weight(1f).focusRequester(field),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(Lang.t("Search"), color = ZiroTextSecondary, fontSize = 16.sp)
                        inner()
                    }
                },
            )
            if (query.isNotEmpty()) MarkButton(MenuGlyphs.Cross, "Clear", { query = "" }, tint = ZiroTextSecondary)
        }
        val shows = results
        if (shows.isNullOrEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    if (shows == null || query.isBlank()) Lang.t("Find podcast shows you like.") else Lang.format("No results found for \"{}\"", Lang.name(query.trim())),
                    color = ZiroTextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                )
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(top = 4.dp, bottom = 24.dp)) {
            items(shows, key = { it.id }) { show ->
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(show) }.padding(horizontal = SIDE, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CoverPicture(show.cover, 48.dp)
                    Text(Lang.name(show.name), color = ZiroTextPrimary, fontSize = 16.sp, lineHeight = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (isOn(show)) Icon(ArtistGlyphs.Check, Lang.t("Following"), Modifier.size(24.dp), ZiroTextPrimary)
                }
            }
        }
    }
}
