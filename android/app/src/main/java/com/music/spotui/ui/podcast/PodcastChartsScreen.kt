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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyPodcastCharts
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.home.following.NothingToShow
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.artist.CoverPicture
import com.music.spotui.ui.artist.HeadingSpacing
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.components.PAGE_HEAD
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.height
import com.music.spotui.ui.components.scrolled
import com.music.spotui.ui.navigation.podcastChartsRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.columnsOnPage
import kotlinx.coroutines.launch

/** The addresses of the podcast charts. */
internal object PodcastChartPages {
    /** The charts of the listener's country, of which only the service knows which it is. */
    const val HOME = "spotify:podcastcharts"

    /** The podcasts heard most in the listener's country. */
    const val TOP = "$HOME:chart:top"

    /** The page [uri] from [read]; that of [TOP] is found through the page of the listener's country. */
    suspend fun page(uri: String, read: suspend (String) -> Result<SpotifyPodcastCharts>): Result<SpotifyPodcastCharts> {
        if (uri != TOP) return read(uri)
        val home = read(HOME).getOrElse { return Result.failure(it) }
        val chart = home.rows.firstOrNull { it.uri.startsWith("$TOP:") } ?: return Result.success(home)
        return read(chart.uri)
    }
}

/** One page of the podcast charts, read when it is first opened. */
internal class PodcastChartsModel(private val uri: String, private val read: suspend (String) -> Result<SpotifyPodcastCharts>) : ViewModel() {
    var page by mutableStateOf<SpotifyPodcastCharts?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var reading = false

    fun load() {
        if (reading || page != null) return
        reading = true
        failed = false
        viewModelScope.launch {
            PodcastChartPages.page(uri, read).onSuccess { page = it }.onFailure { failed = true }
            reading = false
        }
    }
}

private val UP = Color(0xFF1ED760)
private val DOWN = Color(0xFFE91429)
private val NEW = Color(0xFF4CB3FF)

/**
 * A page of the podcast charts, in the layout of the official app: a chart with the place of each show and whether it
 * went up or down, or the charts, subjects and countries there are.
 */
@Composable
internal fun PodcastChartsScreen(navController: NavController, uri: String) {
    val app = LocalContext.current.applicationContext
    val model = viewModel {
        PodcastChartsModel(uri) { if (SpotifyTokenProvider.ensureToken(app)) Spotify.podcastCharts(it) else Result.failure(IllegalStateException("no account")) }
    }
    LaunchedEffect(Unit) { model.load() }
    val page = model.page
    val back = AppBackground
    val color = remember(page, back) { page?.color?.takeIf { it.isNotEmpty() }?.let(::colorOf) ?: back }
    val names = remember(page, Lang.tag()) { page?.let(::ChartNames) }
    val chart = page?.rows?.firstOrNull()?.let { it.place > 0 } == true
    val open: (SpotifyPodcastCharts.Row) -> Unit = { row ->
        navController.navigate(if (row.uri.startsWith("spotify:show:")) showRoute(row.uri.substringAfterLast(':'), row.title) else podcastChartsRoute(row.uri))
    }
    val list = rememberLazyListState()
    ColouredPage(names?.title.orEmpty(), if (chart) color else lerp(color, back, 0.3f), list, { navController.navigateUp() }) {
        when {
            page == null || names == null -> item(key = "none") { NothingToShow(!model.failed, model.failed, "Couldn't load the list.", "No podcasts to show right now", model::load) }
            chart -> {
                item(key = PAGE_HEAD) { ChartHead(page, names) }
                itemsIndexed(page.rows, key = { index, row -> "$index ${row.uri}" }, contentType = { _, _ -> "show" }) { _, row -> ShowRow(row) { open(row) } }
            }
            else -> {
                item(key = PAGE_HEAD) { ListHead(names, list) }
                lists(page.rows, names, open)
            }
        }
    }
}

/** The picture of a chart, its country and name beside it, and what is listed. */
@Composable
private fun ChartHead(page: SpotifyPodcastCharts, names: ChartNames) = Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 4.dp, bottom = 22.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CoverPicture(page.picture, 104.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Region(names.region)
            ChartTitle(names.title, 30)
        }
    }
    if (names.about.isNotBlank()) {
        Text(Lang.name(names.about), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 16.dp))
    }
}

@Composable
private fun ListHead(names: ChartNames, list: LazyListState) = Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 20.dp)) {
    // It stands right below the button of the bar, and is gone before the page has moved it there.
    Region(names.region, Modifier.graphicsLayer { alpha = 1f - (list.scrolled() / 16.dp.toPx()).coerceIn(0f, 1f) })
    ChartTitle(names.title, 24)
}

@Composable
private fun Region(name: String, modifier: Modifier = Modifier) {
    if (name.isNotBlank()) Text(Lang.name(name), modifier, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun ChartTitle(text: String, size: Int) = Text(
    Lang.name(text),
    color = Color.White,
    fontSize = size.sp,
    lineHeight = (size * 1.18f).sp,
    letterSpacing = HeadingSpacing,
    fontWeight = FontWeight.ExtraBold,
    maxLines = 3,
    overflow = TextOverflow.Ellipsis,
    modifier = Modifier.semantics { heading() },
)

/** A show of a chart: its place, whether it moved since the day before, its cover, name and publisher. */
@Composable
private fun ShowRow(row: SpotifyPodcastCharts.Row, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button, onClick = onClick)
        .padding(end = 16.dp, top = 8.dp, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.width(46.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(row.place.toString(), color = ZiroTextSecondary, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 1)
        Moved(row.move)
    }
    CoverPicture(row.picture, 48.dp)
    Column(Modifier.weight(1f).padding(start = 12.dp)) {
        Text(Lang.name(row.title), color = ZiroTextPrimary, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(Lang.name(row.about), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A small mark below the place: up, down, or a dot for a show that is new in the chart. */
@Composable
private fun Moved(move: SpotifyPodcastCharts.Move) {
    if (move == SpotifyPodcastCharts.Move.NONE) return
    val label = Lang.t(
        when (move) {
            SpotifyPodcastCharts.Move.UP -> "Moved up"
            SpotifyPodcastCharts.Move.DOWN -> "Moved down"
            else -> "New"
        },
    )
    Canvas(Modifier.padding(top = 3.dp).size(10.dp, 6.dp).semantics { contentDescription = label }) {
        if (move == SpotifyPodcastCharts.Move.NEW) return@Canvas drawCircle(NEW, size.height / 2)
        val up = move == SpotifyPodcastCharts.Move.UP
        val flat = if (up) size.height else 0f
        val path = Path().apply {
            moveTo(0f, flat)
            lineTo(size.width, flat)
            lineTo(size.width / 2, size.height - flat)
            close()
        }
        drawPath(path, if (up) UP else DOWN)
    }
}

/** The charts with their pictures beside each other, and after them the links to further lists. */
private fun LazyListScope.lists(rows: List<SpotifyPodcastCharts.Row>, names: ChartNames, open: (SpotifyPodcastCharts.Row) -> Unit) {
    val (cards, links) = rows.partition { it.picture.isNotEmpty() }
    if (cards.isNotEmpty()) item(key = "cards") { Cards(cards, names, open) }
    items(links, key = { it.uri }, contentType = { "link" }) { row ->
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button) { open(row) }
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The two links below the charts have an icon, the names of countries have none.
            if (cards.isNotEmpty()) {
                Icon(if (":regions" in row.uri) PodcastGlyphs.Flag else PodcastGlyphs.Rows, null, tint = ZiroTextSecondary, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(14.dp))
            }
            Text(Lang.name(names.of(row)), color = ZiroTextPrimary, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Cards(cards: List<SpotifyPodcastCharts.Row>, names: ChartNames, open: (SpotifyPodcastCharts.Row) -> Unit) = Column(
    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
    verticalArrangement = Arrangement.spacedBy(20.dp),
) {
    val columns = columnsOnPage(2)
    for (line in cards.chunked(columns)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (card in line) {
                Column(Modifier.weight(1f).clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button) { open(card) }) {
                    ResilientArtworkImage(
                        url = card.picture,
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(LookUi.round(6f)),
                        highRes = false,
                        compact = true,
                        contentDescription = "",
                    )
                    Text(
                        Lang.name(names.of(card)),
                        color = ZiroTextPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
