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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.metrolist.spotify.models.SpotifyBrowseCard
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.music.spotui.home.following.NothingToShow
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.share.ShareApps
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.artist.HeadingSpacing
import com.music.spotui.ui.artist.OutlinedPill
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.PAGE_HEAD
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.TiltedCover
import com.music.spotui.ui.navigation.browseRoute
import com.music.spotui.ui.navigation.podcastChartsRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.screens.FacetCard
import com.music.spotui.ui.screens.facetTextHeight
import com.music.spotui.ui.screens.openFacetItem
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.columnsOnPage

/** A page of the catalog's "Browse", such as "Podcasts" or a subject, in the layout of the official app. */
@Composable
internal fun BrowseScreen(navController: NavController, uri: String, name: String) {
    val context = LocalContext.current
    val model = viewModel { BrowseModel(uri, BrowseSource.Catalog(context.applicationContext)) }
    LaunchedEffect(Unit) { model.load() }
    val page = model.page
    val title = name.ifBlank { page?.title.orEmpty() }
    val back = AppBackground
    val color = remember(page, back) { page?.color?.takeIf { it.isNotEmpty() }?.let(::colorOf) ?: back }
    val list = rememberLazyListState()
    val open: (SpotifyBrowseCard) -> Unit = { card ->
        navController.navigate(if (card.uri == PodcastChartPages.HOME) podcastChartsRoute(card.uri) else browseRoute(card.uri, card.name))
    }
    val menu = rememberEpisodeMenu(navController)
    val picture = page?.picture.orEmpty()
    val columns = columnsOnPage(3)
    ColouredPage(
        title,
        color,
        list,
        { navController.navigateUp() },
        picture = picture.isNotEmpty(),
        actions = {
            // The page has no cover for a card, so its address goes straight to Android's own menu.
            ShadedMark(MenuGlyphs.Share, "Share", { ShareApps.shareText(context, BrowsePages.link(uri), title) }, Modifier.align(Alignment.CenterEnd).padding(end = 4.dp)) { 0f }
        },
    ) {
        item(key = PAGE_HEAD) { if (picture.isEmpty()) PageTitle(title, Modifier.padding(top = 26.dp, bottom = 14.dp)) else PictureHead(title, picture) }
        // Without an account the page "Made For You" has nothing in it.
        if (model.parts.isEmpty()) {
            item(key = "none") { NothingToShow(page == null && !model.failed, model.failed, "Couldn't load the list.", "Nothing here yet", model::load) }
        }
        for (part in model.parts) when (part) {
            is BrowsePart.Videos -> item(key = part.key, contentType = "videos") { Videos(part, list, navController, menu) }
            is BrowsePart.Shelf -> item(key = part.key, contentType = "shelf") { Shelf(part, navController) }
            is BrowsePart.Grid -> grid(part, model, columns, navController)
            is BrowsePart.Tiles -> item(key = part.key, contentType = "tiles") { Tiles(part, open) }
            is BrowsePart.Names -> names(part, open)
            is BrowsePart.Link -> item(key = part.key, contentType = "link") {
                Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) { OutlinedPill(Lang.name(part.title), { open(part.page) }) }
            }
        }
    }
}

@Composable
private fun PageTitle(title: String, modifier: Modifier = Modifier) = Text(
    Lang.name(title),
    color = Color.White,
    fontSize = 30.sp,
    lineHeight = 36.sp,
    letterSpacing = HeadingSpacing,
    fontWeight = FontWeight.ExtraBold,
    maxLines = 3,
    overflow = TextOverflow.Ellipsis,
    modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp).semantics { heading() },
)

/** The head of a page with a picture of its own, which goes up to the edge of the window. */
@Composable
private fun PictureHead(title: String, picture: String) {
    val low = LocalConfiguration.current.screenHeightDp < 480
    Box(Modifier.acrossPage(toEdge = true).fillMaxWidth().height(if (low) 180.dp else 232.dp).padding(bottom = 6.dp), contentAlignment = Alignment.BottomStart) {
        ResilientArtworkImage(
            url = picture,
            modifier = Modifier.fillMaxSize().drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.25f), 0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.6f)))
            },
            highRes = true,
            contentDescription = "",
        )
        PageTitle(title, Modifier.padding(bottom = 12.dp))
    }
}

/** The heading of a part of the page. */
@Composable
private fun PartTitle(title: String, size: TextUnit = 20.sp) {
    if (title.isNotBlank()) {
        Text(
            Lang.name(title),
            color = ZiroTextPrimary,
            fontSize = size,
            lineHeight = size * 1.25f,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp).semantics { heading() },
        )
    }
}

@Composable
private fun Shelf(part: BrowsePart.Shelf, navController: NavController) = Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
    PartTitle(part.title)
    val textHeight = facetTextHeight(part.items)
    LazyRow(Modifier.acrossPage(), contentPadding = PaddingValues(horizontal = 10.dp)) {
        items(part.items, contentType = { "card" }) { item -> FacetCard(item, textHeight = textHeight) { openFacetItem(navController, item) } }
    }
}

/** Episodes whose video runs in small while the row is in view; the first whole card is the one that plays. */
@Composable
private fun Videos(part: BrowsePart.Videos, page: LazyListState, navController: NavController, onMenu: (EpisodeInfo) -> Unit) {
    val row = rememberLazyListState()
    val stage = rememberFeedStage(part.cards, row, barKey = "", shown = rememberInView(page, part.key))
    val queue = remember(part) { part.cards.map { it.episode } }
    val width = (LocalConfiguration.current.screenWidthDp.dp - 62.dp).coerceAtMost(350.dp)
    Column(Modifier.fillMaxWidth()) {
        PartTitle(part.title)
        LazyRow(
            Modifier.acrossPage(),
            row,
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            flingBehavior = rememberSnapFlingBehavior(row),
        ) {
            items(part.cards, key = { FeedStage.rowKey(it.episode.id) }, contentType = { "video" }) { card ->
                FeedCard(card, first = true, stage, navController, queue, onMenu, Modifier.width(width), sideways = true)
            }
        }
    }
}

/** Whether the row [key] of [page] is seen: all of it when the page comes to rest, and from then on at least half. */
@Composable
private fun rememberInView(page: LazyListState, key: String): Boolean {
    val seen by produceState(false, page, key) {
        snapshotFlow {
            val info = page.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.key == key }
            val part = if (item == null || item.size == 0) 0f else {
                val end = info.viewportEndOffset - info.afterContentPadding
                (minOf(item.offset + item.size, end) - maxOf(item.offset, 0)).toFloat() / item.size
            }
            page.isScrollInProgress to part
        }.collect { (moving, part) -> if (part < 0.5f) value = false else if (!moving && part > 0.95f) value = true }
    }
    return seen
}

/** The long list of a page: covers beside each other, and more of them when its end comes into view. */
private fun LazyListScope.grid(part: BrowsePart.Grid, model: BrowseModel, columns: Int, navController: NavController) {
    item(key = part.key, contentType = "title") { PartTitle(part.title, 24.sp) }
    val shows = model.grid
    items((shows.size + columns - 1) / columns, key = { "${part.key} $it" }, contentType = { "row" }) { index ->
        if (index >= shows.size / columns - 4) SideEffect { model.more(part) }
        Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (place in index * columns until (index + 1) * columns) {
                val show = shows.getOrNull(place)
                if (show == null) Spacer(Modifier.weight(1f)) else ShowCell(show, Modifier.weight(1f)) { navController.navigate(showRoute(show.id, show.name)) }
            }
        }
    }
}

@Composable
private fun ShowCell(show: SpotifyHomeFeedItem.Show, modifier: Modifier, onClick: () -> Unit) =
    Column(modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)) {
        ResilientArtworkImage(
            url = show.imageUrl.orEmpty(),
            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(LookUi.round(6f)),
            highRes = false,
            compact = true,
            contentDescription = "",
        )
        Text(
            Lang.name(show.name),
            color = ZiroTextPrimary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(Lang.name(show.publisher), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

@Composable
private fun Tiles(part: BrowsePart.Tiles, open: (SpotifyBrowseCard) -> Unit) = Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
    PartTitle(part.title)
    val columns = columnsOnPage(2, atMost = 4)
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        for (line in part.pages.chunked(columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (card in line) Tile(card, Modifier.weight(1f)) { open(card) }
                repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Tile(card: SpotifyBrowseCard, modifier: Modifier, onClick: () -> Unit) = Box(
    modifier
        .height(100.dp)
        .clip(LookUi.round(4f))
        .background(remember(card.color) { colorOf(card.color) })
        .clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button, onClick = onClick),
) {
    if (card.picture.isNotEmpty()) {
        TiltedCover(card.picture, 72.dp, LookUi.round(4f), 25f, Modifier.align(Alignment.BottomEnd).size(72.dp).offset(x = 12.dp, y = 6.dp))
    }
    Text(
        Lang.name(card.name),
        color = Color.White,
        fontSize = 16.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(8.dp),
    )
}

/** Subjects with those that belong to them, as plain rows below a heading. */
private fun LazyListScope.names(part: BrowsePart.Names, open: (SpotifyBrowseCard) -> Unit) {
    item(key = part.key, contentType = "title") { PartTitle(part.title) }
    items(part.pages, key = { "${part.key} ${it.uri}" }, contentType = { "name" }) { card ->
        Box(
            Modifier
                .fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button) { open(card) }
                .heightIn(min = 54.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(Lang.name(card.name), color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
