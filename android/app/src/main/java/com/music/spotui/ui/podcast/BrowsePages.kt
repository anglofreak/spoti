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

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyBrowseCard
import com.metrolist.spotify.models.SpotifyBrowsePage
import com.metrolist.spotify.models.SpotifyBrowseSection
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyHomeFeedSection
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.ui.screens.FacetItem
import com.music.spotui.ui.screens.HomeFacets.toFacetItem
import com.music.spotui.ui.screens.info
import com.music.spotui.ui.screens.isPersonalPlaylist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The addresses of the catalog's "Browse" that the app leads to by itself. */
internal object BrowsePages {
    const val PODCASTS = "spotify:page:0JQ5DArNBzkmxXHCqFLx2J"
    private const val MADE_FOR_YOU = "spotify:page:0JQ5DAt0tbjZptfcdMSKl3"

    /**
     * The pages that the service itself keeps for tiles of Search, by the query of the tile. A search for
     * these words lists playlists of other listeners instead.
     */
    val OF_QUERY = mapOf(
        "Podcast" to PODCASTS,
        "Discover weekly" to MADE_FOR_YOU,
        "New releases" to "spotify:page:0JQ5DAqbMKFGaKcChsSgUO",
        "Top charts" to "spotify:page:0JQ5DAudkNjCgYMM0TZXDw",
    )

    /** Reads the page [uri]. Needs a token for the catalog. */
    suspend fun read(uri: String): Result<SpotifyBrowsePage> = Spotify.browsePage(uri, entries = 20).map { page ->
        if (uri == MADE_FOR_YOU && page.sections.isEmpty() && Spotify.accessToken != null) {
            page.copy(sections = personal(Spotify.home().getOrNull()?.sections.orEmpty()))
        } else {
            page
        }
    }

    /** The personal playlists among the Home feed's [sections], for an account whose page "Made For You" has none. */
    internal fun personal(sections: List<SpotifyHomeFeedSection>): List<SpotifyBrowseSection> = sections.mapNotNull { section ->
        val items = section.items.filter { it is SpotifyHomeFeedItem.Playlist && isPersonalPlaylist(it.id) }
        if (items.isEmpty()) null else SpotifyBrowseSection(section.sectionUri, section.title.orEmpty(), items, total = items.size, read = items.size)
    }

    /** The page's address on the web. */
    fun link(uri: String): String = "https://open.spotify.com/genre/" + uri.substringAfterLast(':')
}

/** A part of a page of "Browse", as it is drawn. */
internal sealed class BrowsePart(val key: String, val title: String) {
    /** Episodes on cards whose video runs in small. */
    class Videos(key: String, title: String, val cards: List<FeedEpisode>) : BrowsePart(key, title)

    /** Covers in a row that is moved sideways. */
    class Shelf(key: String, title: String, val items: List<FacetItem>) : BrowsePart(key, title)

    /** The long list at the end of a page, whose covers stand below each other. More of [section] is read on the way. */
    class Grid(key: String, title: String, val section: SpotifyBrowseSection) : BrowsePart(key, title)

    /** Pages as coloured tiles. */
    class Tiles(key: String, title: String, val pages: List<SpotifyBrowseCard>) : BrowsePart(key, title)

    /** Pages as names below each other. */
    class Names(key: String, title: String, val pages: List<SpotifyBrowseCard>) : BrowsePart(key, title)

    /** The page that belongs to this one, such as the one with all subjects. */
    class Link(key: String, val page: SpotifyBrowseCard) : BrowsePart(key, page.name)
}

/**
 * The parts of [page]. The episodes [videos] can be watched, and [wide] has their pictures. A section of which nearly
 * all are videos has cards that play. [topics] are the subjects of the shows. [charts] is the tile of the podcast charts, which the service leaves out; it
 * has the second place among the tiles, as in the official app.
 */
internal fun browseParts(
    page: SpotifyBrowsePage,
    videos: Set<String>,
    wide: Map<String, String>,
    charts: SpotifyBrowseCard?,
    topics: Map<String, List<String>> = emptyMap(),
): List<BrowsePart> {
    val lists = page.sections.count { it.pages.isNotEmpty() && !it.link }
    return page.sections.mapIndexedNotNull { index, section ->
        val key = "$index ${section.uri}"
        val items = section.items.mapNotNull { it.toFacetItem() }.map { item ->
            when {
                item is FacetItem.Episode && item.id in videos -> item.copy(video = true, wide = wide["spotify:episode:${item.id}"].orEmpty())
                item is FacetItem.Show -> item.copy(topics = topics["spotify:show:${item.id}"].orEmpty().joinToString(" \u2022 "))
                else -> item
            }
        }
        val episodes = items.filterIsInstance<FacetItem.Episode>()
        when {
            section.link -> BrowsePart.Link(key, section.pages.first())
            section.pages.isNotEmpty() && lists > 1 -> BrowsePart.Names(key, section.title, section.pages)
            section.pages.isNotEmpty() -> BrowsePart.Tiles(key, section.title, if (charts == null) section.pages else section.pages.take(1) + charts + section.pages.drop(1))
            items.isEmpty() -> null
            episodes.size == items.size && episodes.count { it.video } * 8 >= episodes.size * 7 ->
                BrowsePart.Videos(key, section.title, episodes.distinctBy { it.id }.map { FeedEpisode("", it.info()) })
            index == page.sections.lastIndex && section.total > section.read && items.all { it is FacetItem.Show } -> BrowsePart.Grid(key, section.title, section)
            else -> BrowsePart.Shelf(key, section.title, items)
        }
    }
}

/** Where a page of "Browse" comes from. Tests give it their own. */
internal interface BrowseSource {
    suspend fun page(uri: String): Result<SpotifyBrowsePage>

    suspend fun more(section: String, offset: Int): Result<SpotifyBrowseSection>

    /** Those of [episodes] that can be watched. */
    suspend fun videos(episodes: List<String>): Set<String>

    /** The pictures of [episodes] in the shape of a video, by their address. */
    suspend fun pictures(episodes: List<String>): Map<String, String>

    /** The names of the subjects of [shows], by their address. */
    suspend fun topics(shows: List<String>): Map<String, List<String>>

    /** The tile of the podcast charts, or null without an account. */
    suspend fun charts(): SpotifyBrowseCard?

    class Catalog(private val context: Context) : BrowseSource {
        override suspend fun page(uri: String) = asked { BrowsePages.read(uri) }

        override suspend fun more(section: String, offset: Int) = asked { Spotify.browseMore(section, offset) }

        override suspend fun videos(episodes: List<String>) = withContext(Dispatchers.IO) { Spotify.episodesWithVideo(episodes).logged("videos").orEmpty() }

        override suspend fun pictures(episodes: List<String>) = withContext(Dispatchers.IO) {
            Spotify.chapterPictures(episodes.map { "spotify:episode:$it" }).logged("pictures").orEmpty()
        }

        // A page does not wait for long for them.
        override suspend fun topics(shows: List<String>) = withContext(Dispatchers.IO) {
            withTimeoutOrNull(1_500) { Spotify.showTopics(shows.map { "spotify:show:$it" }).logged("topics") }.orEmpty()
        }

        override suspend fun charts(): SpotifyBrowseCard? = withContext(Dispatchers.IO) {
            if (!SpotifyTokenProvider.ensureToken(context)) return@withContext null
            val page = Spotify.podcastCharts(PodcastChartPages.HOME).logged("charts") ?: return@withContext null
            SpotifyBrowseCard(PodcastChartPages.HOME, ChartNames(page).title, page.color, page.rows.firstOrNull()?.picture.orEmpty())
        }

        private suspend fun <T> asked(ask: suspend () -> Result<T>): Result<T> = withContext(Dispatchers.IO) {
            SpotifyTokenProvider.ensurePublicCatalogToken(context)
            ask()
        }

        private fun <T> Result<T>.logged(what: String): T? = onFailure { Log.w("Browse", "$what not read: ${it.message}") }.getOrNull()
    }
}

/** The page [uri] of "Browse", read when it is first opened. Main thread. */
internal class BrowseModel(private val uri: String, private val source: BrowseSource) : ViewModel() {
    var page by mutableStateOf<SpotifyBrowsePage?>(null)
        private set
    var parts by mutableStateOf<List<BrowsePart>>(emptyList())
        private set
    var failed by mutableStateOf(false)
        private set

    /** What the list at the end of the page holds so far. */
    val grid = mutableStateListOf<SpotifyHomeFeedItem.Show>()
    private val known = HashSet<String>()
    private var offset = 0
    private var reading = false

    fun load() {
        if (reading || page != null) return
        reading = true
        failed = false
        viewModelScope.launch {
            coroutineScope {
                val charts = async { if (uri == BrowsePages.PODCASTS) source.charts() else null }
                source.page(uri).onSuccess { show(it, charts.await()) }.onFailure {
                    failed = true
                    charts.cancel()
                }
            }
            reading = false
        }
    }

    private suspend fun show(read: SpotifyBrowsePage, charts: SpotifyBrowseCard?) = coroutineScope {
        val lists = read.sections.map { it.items }.filter { items -> items.isNotEmpty() && items.all { it is SpotifyHomeFeedItem.Episode } }
        val episodes = lists.flatten().map { (it as SpotifyHomeFeedItem.Episode).details.id }.distinct()
        val videos = async { if (episodes.isEmpty()) emptySet() else source.videos(episodes) }
        val wide = async { if (episodes.isEmpty()) emptyMap() else source.pictures(episodes) }
        val shows = read.sections.flatMap { it.items }.filterIsInstance<SpotifyHomeFeedItem.Show>().map { it.id }.distinct()
        val topics = async { if (shows.isEmpty()) emptyMap() else source.topics(shows) }
        val made = browseParts(read, videos.await(), wide.await(), charts, topics.await())
        (made.lastOrNull() as? BrowsePart.Grid)?.let { add(it.section) }
        parts = made
        page = read
    }

    private fun add(section: SpotifyBrowseSection) {
        offset += section.read
        section.items.filterIsInstance<SpotifyHomeFeedItem.Show>().filterTo(grid) { known.add(it.id) }
    }

    /** Reads on in the list [part] at the end of the page. After a failed answer the next call asks again. */
    fun more(part: BrowsePart.Grid) {
        if (reading || offset >= part.section.total) return
        reading = true
        viewModelScope.launch {
            source.more(part.section.uri, offset).onSuccess { if (it.read == 0) offset = part.section.total else add(it) }
            reading = false
        }
    }
}
