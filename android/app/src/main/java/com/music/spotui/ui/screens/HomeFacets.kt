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
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyHomeChip
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.music.spotui.audiobook.BookRef
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.cache.FeedSnapshotCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ROW_PICTURE
import com.music.spotui.podcast.WIDE_PICTURE
import com.music.spotui.podcast.pictureOf
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.CardText
import com.music.spotui.ui.components.tallestText
import com.music.spotui.ui.podcast.FeedEpisode
import com.music.spotui.ui.podcast.FeedHeading
import com.music.spotui.ui.podcast.episodeMeta
import com.music.spotui.ui.podcast.facts
import com.music.spotui.ui.podcast.playEpisode
import com.music.spotui.ui.podcast.podcastCards
import com.music.spotui.ui.podcast.rememberEpisodeMenu
import com.music.spotui.ui.podcast.rememberFeedStage
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.outline
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.audiobookRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.home.following.FollowingFeed
import com.music.spotui.home.homeCard
import com.music.spotui.ui.window.columnsOnPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * The filter chips above the home feed. [WRAPPED] shows only in the year-end weeks or while the
 * account's home feed has a Wrapped chip (see [com.music.spotui.wrapped.WrappedSeason]).
 */
enum class HomeFacet(val label: String) {
    ALL("All"),
    MUSIC("Music"),
    PODCASTS("Podcasts"),
    AUDIOBOOKS("Audiobooks"),
    WRAPPED("Wrapped"),
}

/**
 * One titled row of a filtered home feed. With [card] it holds one episode, which stands on a card of its
 * own below the title, as the service lists it.
 */
data class FacetSection(val title: String, val items: List<FacetItem>, val card: Boolean = false) {
    /** Whether the row holds episodes alone, which are listed one below the other. */
    val episodesOnly: Boolean get() = items.all { it is FacetItem.Episode }
}

/** One entry of a filtered home feed section. */
sealed class FacetItem {
    abstract val name: String
    abstract val image: String

    /** A podcast show, or an audiobook when [audiobook] is true. */
    data class Show(
        val id: String,
        override val name: String,
        val publisher: String,
        override val image: String,
        val audiobook: Boolean,
        /** What the show is about, which some rows say above its name. */
        val topics: String = "",
    ) : FacetItem()

    /** A podcast episode with the queue entry that plays it. */
    data class Episode(
        val id: String,
        override val name: String,
        val showName: String,
        override val image: String,
        val durationMs: Long,
        val releaseDate: String,
        val playable: Boolean,
        val song: SongsModel,
        val description: String = "",
        val showId: String = "",
        val showImage: String = "",
        /** Whether it can be watched, and its picture in the shape of a video. */
        val video: Boolean = false,
        val wide: String = "",
        val thumb: String = "",
    ) : FacetItem()

    data class Playlist(val id: String, override val name: String, val subtitle: String, override val image: String) : FacetItem()
    data class Album(override val name: String, val artists: String, override val image: String, val id: String = "") : FacetItem()
    data class Artist(val id: String, override val name: String, override val image: String) : FacetItem()
}

/**
 * Content for the Music, Podcasts and Audiobooks chips of the home feed.
 *
 * When the account's home feed offers a matching chip, the feed is requested again with that
 * chip as its facet, which returns the same rows the official clients show for the filter. When
 * it does not (the chips depend on the account and region), Podcasts is built from the followed
 * shows, their newest episodes and catalog rows per topic, and Audiobooks from catalog rows per
 * genre. Audiobooks always start with the free rows of [FreeAudiobooks] (public-domain books
 * with free recordings), and Continue listening is drawn above them.
 *
 * The sections of Music, Podcasts and Audiobooks, and the account's chips, are also stored in the
 * account's offline catalog ([FeedSnapshotCache.extra]) and restored at start with the rest of
 * the catalog ([readStored], [restoreStored]), so a chip opens on its last rows at once. Rows
 * older than [FRESH_MS] are shown while they are loaded again, and replaced only when the new
 * rows differ.
 */
object HomeFacets {
    private const val TAG = "SpotishitHomeFacets"
    private const val FRESH_MS = 5 * 60 * 1000L

    /** Name of the stored chips in the account's offline catalog. */
    private const val CHIPS_PART = "home-chips"

    /** The chips whose sections are stored. Wrapped draws its own page (see WrappedFeed). */
    private val STORED = listOf(HomeFacet.MUSIC, HomeFacet.PODCASTS, HomeFacet.AUDIOBOOKS)

    private fun partName(kind: HomeFacet) = "home-facet-" + kind.name.lowercase()

    /** Home follows this: "Following" appears with the answer that names it. */
    private var chips by mutableStateOf<List<SpotifyHomeChip>>(emptyList())
    private val cache = ConcurrentHashMap<HomeFacet, Pair<Long, List<FacetSection>>>()

    /**
     * Remembers the chips of the latest home feed response. An empty list keeps the old ones.
     * Called inside the guarded publication of the home feed ([HomeCache.publish]), so the
     * chips of an account that is no longer signed in are never stored.
     */
    fun rememberChips(list: List<SpotifyHomeChip>) {
        if (list.isNotEmpty()) chips = list
    }

    /**
     * Forgets the chips and every loaded section. Called only by
     * [HomeCache.retireAccount], under the account data lock, whenever the account data is
     * retired, because the sections hold the account's own shows, episodes and mixes.
     */
    internal fun clear() {
        chips = emptyList()
        cache.clear()
        FollowingFeed.clear()
        com.music.spotui.wrapped.WrappedPlaylists.clear()
    }

    /** Drops cached facet section lists under memory pressure while keeping chip metadata. */
    @JvmStatic
    fun trim() {
        cache.clear()
    }

    /** Loads the sections for a chip from the network; tests replace it. */
    @Volatile
    internal var sectionSource: suspend (Context, HomeFacet) -> List<FacetSection>? = { context, kind -> fetchSections(context, kind) }

    /** Whether the account's home feed has its own chip for [kind]. */
    fun hasChip(kind: HomeFacet): Boolean = chipFor(kind) != null

    /** The last loaded sections for [kind], or null when none were loaded yet. */
    fun cached(kind: HomeFacet): List<FacetSection>? = cache[kind]?.second

    /** Whether the cached sections for [kind] are recent enough to show without reloading. */
    fun fresh(kind: HomeFacet): Boolean =
        cache[kind]?.let { System.currentTimeMillis() - it.first < FRESH_MS && it.second.isNotEmpty() } == true

    /** What [readStored] found in the offline catalog for one account. */
    internal class Stored(val chips: List<SpotifyHomeChip>, val sections: Map<HomeFacet, Pair<Long, List<FacetSection>>>)

    /** Reads the chips and sections stored for the account [key]. Reads from disk. */
    internal fun readStored(cache: FeedSnapshotCache, key: String): Stored {
        if (key.isBlank()) return Stored(emptyList(), emptyMap())
        val chips = runCatching { cache.extra(key, CHIPS_PART)?.let(FacetJson::decodeChips) }.getOrNull().orEmpty()
        val sections = STORED.mapNotNull { kind ->
            runCatching { cache.extra(key, partName(kind))?.let(FacetJson::decode) }.getOrNull()?.let { kind to it }
        }.toMap()
        return Stored(chips, sections)
    }

    /**
     * Places [stored] in memory where memory holds nothing yet. Called inside
     * [HomeCache.publish], so values of an account that is no longer signed in are never placed.
     */
    internal fun restoreStored(stored: Stored) {
        if (chips.isEmpty() && stored.chips.isNotEmpty()) chips = stored.chips
        stored.sections.forEach { (kind, value) -> cache.putIfAbsent(kind, value) }
    }

    /** Stores the chips of the latest home feed for the account [key]. Writes to disk. */
    internal fun saveChips(cache: FeedSnapshotCache, key: String, list: List<SpotifyHomeChip>) {
        if (key.isBlank() || list.isEmpty()) return
        runCatching { cache.saveExtra(key, CHIPS_PART, FacetJson.encodeChips(list)) }
            .onFailure { Log.w(TAG, "Home chips were not stored", it) }
    }

    /**
     * The sections for [kind] from memory, or from the offline catalog when memory holds none
     * (after [trim]). Reads from disk off the main thread.
     */
    suspend fun restore(context: Context, kind: HomeFacet): List<FacetSection>? = withContext(Dispatchers.IO) {
        cached(kind)?.let { return@withContext it }
        if (kind !in STORED) return@withContext null
        val app = context.applicationContext
        val scope = HomeCache.scope(app)
        if (scope.key.isBlank()) return@withContext null
        val stored = runCatching {
            HomeCache.persistent(app).extra(scope.key, partName(kind))?.let(FacetJson::decode)
        }.getOrNull() ?: return@withContext null
        HomeCache.publish(app, scope.key, scope.generation) { cache.putIfAbsent(kind, stored) }
        cached(kind)
    }

    private val keywords = mapOf(
        HomeFacet.WRAPPED to listOf("wrapped"),
        HomeFacet.MUSIC to listOf("music", "música", "musica", "musik", "musique", "muziek", "muzyka", "müzik", "音楽", "音乐", "음악", "музыка", "музика", "เพลง", "musik"),
        HomeFacet.PODCASTS to listOf("podcast", "pódcast", "podcasty", "ポッドキャスト", "播客", "팟캐스트", "подкаст", "พอดแคสต์"),
        HomeFacet.AUDIOBOOKS to listOf("audiobook", "audiolibro", "hörbüch", "hörbuch", "livres audio", "livre audio", "audiolivro", "audiolibri", "luisterboek", "audiobook", "książk", "sesli kitap", "オーディオブック", "有声书", "有聲書", "오디오북", "аудиокниг", "หนังสือเสียง"),
    )

    private fun chipFor(kind: HomeFacet): SpotifyHomeChip? {
        val words = keywords[kind] ?: return null
        return chips.firstOrNull { chip ->
            val label = chip.label.lowercase()
            chip.parent.isEmpty() && words.any { label.contains(it) }
        }
    }

    /** Whether the account's home feed has a "Following" chip beside its own chip for [kind]. */
    fun hasFollowing(kind: HomeFacet): Boolean {
        val parent = chipFor(kind)?.id ?: return false
        return chips.any { it.parent == parent && it.id.contains("follow", ignoreCase = true) }
    }

    /**
     * Loads the sections for [kind]. Returns null for [HomeFacet.MUSIC] when the account has no
     * Music chip, in which case the regular feed (which holds only music rows) is shown.
     */
    suspend fun load(context: Context, kind: HomeFacet): List<FacetSection>? = withContext(Dispatchers.IO) {
        if (kind == HomeFacet.ALL) return@withContext null
        val app = context.applicationContext
        // The account is read before the request, and the answer is kept (and shown) only while
        // that account is still signed in and its data was not retired meanwhile.
        val scope = HomeCache.scope(app)
        val sections = sectionSource(app, kind) ?: return@withContext null
        val now = System.currentTimeMillis()
        val current = HomeCache.publish(app, scope.key, scope.generation) {
            if (sections.isNotEmpty()) cache[kind] = now to sections
        }
        if (current && sections.isNotEmpty() && kind in STORED && scope.key.isNotBlank()) {
            // The offline catalog refuses a save for any account but the signed-in one.
            runCatching { HomeCache.persistent(app).saveExtra(scope.key, partName(kind), FacetJson.encode(sections, now)) }
                .onFailure { Log.w(TAG, "Sections of ${kind.label} were not stored", it) }
        }
        if (!current) {
            // While nobody is signed in nothing is kept, but the answer is shown as long as
            // nobody signed in meanwhile.
            val signedOutView = scope.key.isBlank() && HomeCache.isUnchanged(app, scope.key, scope.generation)
            return@withContext if (signedOutView) sections else emptyList()
        }
        sections.ifEmpty { cached(kind).orEmpty() }
    }

    /** The network part of [load]; null for [HomeFacet.MUSIC] when the account has no Music chip. */
    private suspend fun fetchSections(app: Context, kind: HomeFacet): List<FacetSection>? = coroutineScope {
        // The free rows come first under Audiobooks: those books can be heard without audiobook
        // access (see FreeAudiobooks).
        val free = if (kind == HomeFacet.AUDIOBOOKS) async { freeSections(FreeAudiobooks.classicRows(app)) } else null
        val fromFeed = chipFor(kind)?.let { chip -> fromHomeFeed(app, chip) }.orEmpty()
        val rows = when {
            fromFeed.isNotEmpty() -> fromFeed
            kind == HomeFacet.MUSIC -> return@coroutineScope null
            // Wrapped has no rows of its own without the account's chip; WrappedFeed builds its
            // page from Replay and the summary playlists.
            kind == HomeFacet.WRAPPED -> emptyList()
            kind == HomeFacet.PODCASTS -> podcastFallback(app)
            else -> audiobookFallback(app)
        }
        free?.await().orEmpty() + rows
    }

    /** The free rows as feed sections. */
    fun freeSections(rows: List<Pair<String, List<BookRef>>>): List<FacetSection> = rows.map { (title, books) ->
        FacetSection(Lang.t(title), books.map { FacetItem.Show(it.id, it.title, it.author, it.cover, audiobook = true) })
    }

    private suspend fun fromHomeFeed(context: Context, chip: SpotifyHomeChip): List<FacetSection> {
        if (withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensureToken(context) } != true) return emptyList()
        val feed = Spotify.home(sectionItemsLimit = 16, facet = chip.id)
            .onFailure { Log.w(TAG, "Filtered home feed failed for ${chip.label}", it) }
            .getOrNull() ?: return emptyList()
        return joined(
            feed.sections.map { section ->
                val items = section.items.mapNotNull { it.toFacetItem() }
                FacetSection(section.title.orEmpty(), items, card = section.typename == ONE_ITEM && items.singleOrNull() is FacetItem.Episode)
            },
        )
    }

    /**
     * [sections] without empty ones and repeated items. Lists of episodes with the same heading are
     * one, at the place of the first: the feed sends some headings, such as "Episodes to try", once
     * for each of their episodes. Episodes with a card of their own stay apart.
     */
    internal fun joined(sections: List<FacetSection>): List<FacetSection> {
        val parts = sections.filter { it.items.isNotEmpty() }
        return parts.groupBy { if (it.title.isNotBlank() && it.episodesOnly && !it.card) it.title else it }.values.map { same ->
            FacetSection(same.first().title, same.flatMap { it.items }.distinctBy { it.name + "|" + it.image }, same.first().card)
        }
    }

    /** The kind of a section that the service lists with one item. */
    private const val ONE_ITEM = "HomeFeedBaselineSectionData"

    internal fun SpotifyHomeFeedItem.toFacetItem(): FacetItem? = when (this) {
        is SpotifyHomeFeedItem.Show -> FacetItem.Show(id, name, publisher, imageUrl.orEmpty(), audiobook)
        is SpotifyHomeFeedItem.Episode -> {
            val song = Podcasts.songOf(details)
            FacetItem.Episode(
                id = details.id,
                name = details.name,
                showName = details.showName,
                image = song.coverUri,
                durationMs = details.durationMs,
                releaseDate = details.releaseDate,
                playable = details.playable,
                song = song,
                description = details.description,
                showId = details.showId,
                showImage = pictureOf(details.showImages, ROW_PICTURE),
                video = details.video,
                wide = pictureOf(details.wideImages, WIDE_PICTURE),
                thumb = pictureOf(details.wideImages, ROW_PICTURE),
            )
        }
        is SpotifyHomeFeedItem.Playlist -> FacetItem.Playlist(id, name, about, imageUrl.orEmpty())
        is SpotifyHomeFeedItem.Album -> FacetItem.Album(name, artists.joinToString(", ") { it.name }, imageUrl.orEmpty(), id)
        is SpotifyHomeFeedItem.Artist -> FacetItem.Artist(id, name, imageUrl.orEmpty())
        // Liked Songs stands among the pinned tiles of the regular feed.
        is SpotifyHomeFeedItem.LikedSongs -> null
    }

    private val podcastTopics = listOf("Comedy", "True crime", "News", "Sports", "Society and culture", "Business")
    private val audiobookGenres = listOf("Bestsellers", "Fiction", "Mystery and thrillers", "Fantasy", "Self-help", "Biography")

    private suspend fun podcastFallback(context: Context): List<FacetSection> = coroutineScope {
        runCatching { Podcasts.refreshFollowed(context) }
        val shows = Podcasts.followed.value.orEmpty()
        val newest = shows.take(8).map { show ->
            async {
                Podcasts.episodes(context, show, show.id, 0).getOrNull()?.first.orEmpty()
                    .filter { it.playable }
                    .take(2)
            }
        }
        val topics = podcastTopics.map { topic ->
            async { topic to topicRow(context, topic, audiobooks = false) }
        }
        val out = mutableListOf<FacetSection>()
        val episodes = newest.awaitAll().flatten().sortedByDescending { it.releaseDate }.take(12)
        if (episodes.isNotEmpty()) {
            out += FacetSection(
                Lang.t("New episodes"),
                episodes.map {
                    FacetItem.Episode(
                        it.id, it.title, it.showName, it.cover, it.durationMs, it.releaseDate, it.playable, it.song,
                        it.description, it.showId, it.showCover, it.video, it.wide, it.thumb,
                    )
                },
            )
        }
        if (shows.isNotEmpty()) {
            out += FacetSection(
                Lang.t("Your shows"),
                shows.map { FacetItem.Show(it.id, it.name, it.publisher, it.cover, audiobook = false) },
            )
        }
        topics.awaitAll().forEach { (topic, items) ->
            if (items.isNotEmpty()) out += FacetSection(Lang.t(topic), items)
        }
        out
    }

    private suspend fun audiobookFallback(context: Context): List<FacetSection> = coroutineScope {
        audiobookGenres.map { genre -> async { genre to topicRow(context, genre, audiobooks = true) } }
            .awaitAll()
            .mapNotNull { (genre, items) -> if (items.isEmpty()) null else FacetSection(Lang.t(genre), items) }
    }

    private suspend fun topicRow(context: Context, query: String, audiobooks: Boolean): List<FacetItem> {
        if (!SpotifyTokenProvider.ensurePublicCatalogToken(context)) return emptyList()
        val term = if (audiobooks) query else "$query podcast"
        return Spotify.searchShows(term, audiobooks = audiobooks, limit = 12)
            .onFailure { Log.w(TAG, "Show search failed for $query", it) }
            .getOrNull().orEmpty()
            .filter { it.audiobook == audiobooks || audiobooks }
            .map { FacetItem.Show(it.id, it.name, it.publisher, it.imageUrl.orEmpty(), it.audiobook) }
    }
}

/** The rows of a page in Home's list. */
private typealias ListRows = LazyListScope.() -> Unit

/**
 * The rows of Home's [list] for one filter chip: a loading indicator, the sections, or a short message when nothing
 * could be loaded. [onUnavailable] is called when the filter falls back to the regular feed (Music without its own chip).
 */
@Composable
internal fun facetRows(navController: NavController, kind: HomeFacet, list: LazyListState, onUnavailable: () -> Unit): ListRows {
    val context = LocalContext.current
    // Under Audiobooks the stored free rows show at once while the rest loads.
    var sections by remember(kind) {
        mutableStateOf(
            HomeFacets.cached(kind) ?: if (kind == HomeFacet.AUDIOBOOKS) {
                FreeAudiobooks.cachedClassics(context)?.let { HomeFacets.freeSections(it) }
            } else {
                null
            },
        )
    }
    // The spinner shows only while there is nothing to show; stored rows stay while new ones load.
    var loading by remember(kind) { mutableStateOf(sections.isNullOrEmpty()) }
    LaunchedEffect(kind) {
        if (sections.isNullOrEmpty()) {
            HomeFacets.restore(context, kind)?.takeIf { it.isNotEmpty() }?.let { sections = it }
        }
        if (HomeFacets.fresh(kind)) {
            loading = false
            return@LaunchedEffect
        }
        loading = sections.isNullOrEmpty()
        val loaded = HomeFacets.load(context, kind)
        loading = false
        when {
            // Stored rows stay when the chip cannot be loaded now (for example before the feed's chips arrive).
            loaded == null -> if (sections.isNullOrEmpty()) onUnavailable()
            // Rows that did not change are left as they are, so nothing on screen moves.
            loaded == sections -> Unit
            loaded.isNotEmpty() || sections.isNullOrEmpty() -> sections = loaded
        }
    }
    val rows = remember(sections) { feedRows(sections.orEmpty()) }
    val cards = remember(rows) { rows.flatMap { it.cards } }
    val stage = rememberFeedStage(cards, list, FILTERS_KEY)
    val menu = rememberEpisodeMenu(navController)
    val columns = columnsOnPage(1, atMost = 2)
    val queue = remember(cards) { cards.map { it.episode } }
    return {
        if (kind == HomeFacet.AUDIOBOOKS) item(key = "facet-continue", contentType = "facet-continue") { ContinueListening(navController) }
        rows.forEachIndexed { index, row ->
            if (row.section == null) {
                podcastCards(row.cards, columns, stage, navController, queue, menu)
            } else {
                item(key = "facet-$index-${row.section.title}", contentType = "facet-row") {
                    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) { FacetSectionView(navController, row.section) }
                }
            }
        }
        if (rows.isEmpty()) {
            item(key = "facet-none", contentType = "facet-none") {
                if (loading) {
                    Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
                    }
                } else {
                    Text(
                        text = Lang.t(if (kind == HomeFacet.AUDIOBOOKS) "No audiobooks to show right now" else "No podcasts to show right now"),
                        color = ZiroTextSecondary,
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(24.dp, 80.dp),
                    )
                }
            }
        }
    }
}

/** The key of Home's row of chips. */
internal const val FILTERS_KEY = "home-filters"

/** A part of the feed: one [section] with its own row, or [cards] that follow each other. */
internal class FeedRow(val section: FacetSection?, val cards: List<FeedEpisode>)

/** The parts of the feed in their order. An episode that is listed twice has its card at the first place. */
internal fun feedRows(sections: List<FacetSection>): List<FeedRow> {
    val rows = ArrayList<FeedRow>()
    val seen = HashSet<String>()
    val waiting = ArrayList<FeedEpisode>()
    fun put() {
        if (waiting.isNotEmpty()) rows += FeedRow(null, waiting.toList())
        waiting.clear()
    }
    for (section in sections) {
        val episode = section.items.singleOrNull() as? FacetItem.Episode
        if (section.card && episode != null) {
            if (seen.add(episode.id)) waiting += FeedEpisode(section.title, episode.info())
        } else {
            put()
            rows += FeedRow(section, emptyList())
        }
    }
    put()
    return rows
}

@Composable
private fun FacetSectionView(navController: NavController, section: FacetSection) {
    if (section.title.isNotBlank()) {
        FeedHeading(section.title, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp))
    }
    if (section.episodesOnly) {
        EpisodeList(navController, section.items.filterIsInstance<FacetItem.Episode>())
        return
    }
    val textHeight = facetTextHeight(section.items)
    LazyRow(contentPadding = PaddingValues(10.dp, 0.dp)) {
        items(
            count = section.items.size,
            key = { i ->
                val item = section.items[i]
                val itemId = when (item) {
                    is FacetItem.Show -> item.id
                    is FacetItem.Playlist -> item.id
                    is FacetItem.Artist -> item.id
                    is FacetItem.Album -> item.name
                    is FacetItem.Episode -> item.name
                }
                "${i}_${itemId.ifBlank { item.name }}"
            },
            contentType = { i -> if (section.items[i] is FacetItem.Artist) "artist" else "card" },
        ) { i ->
            val item = section.items[i]
            FacetCard(item, textHeight = textHeight) {
                openFacetItem(navController, item)
            }
        }
    }
}

/** Opens the page of [item]. */
internal fun openFacetItem(navController: NavController, item: FacetItem) {
    when (item) {
        is FacetItem.Show -> navController.navigate(
            if (item.audiobook) audiobookRoute(item.id, item.name, item.publisher, item.image) else showRoute(item.id, item.name),
        )
        is FacetItem.Playlist -> navController.navigate(playlistRoute(item.id, item.name))
        is FacetItem.Album -> navController.navigate(albumRoute(item.name, item.artists, id = item.id))
        is FacetItem.Artist -> navController.navigate(artistRoute(item.name, item.id))
        is FacetItem.Episode -> openEpisode(navController, listOf(item), 0)
    }
}

/**
 * The free audiobooks in progress, most recently played first, with how much of each was heard.
 * Hidden when there are none.
 */
@Composable
private fun ContinueListening(navController: NavController) {
    val context = LocalContext.current
    val shelfRevision by FreeAudiobooks.revision.collectAsState()
    val progressRevision by com.music.spotui.podcast.PodcastProgress.revision.collectAsState()
    val shelf = remember(shelfRevision) { FreeAudiobooks.shelf(context) }
    if (shelf.isEmpty()) return
    val progress = remember(shelf, progressRevision) { shelf.associate { it.ref.id to FreeAudiobooks.shelfProgress(context, it) } }
    Text(
        text = Lang.t("Continue listening"),
        color = ZiroTextPrimary,
        fontSize = 21.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp),
    )
    val cards = remember(shelf) { shelf.map { FacetItem.Show(it.ref.id, it.ref.title, it.ref.author, it.ref.cover, audiobook = true) } }
    val textHeight = facetTextHeight(cards)
    LazyRow(contentPadding = PaddingValues(10.dp, 0.dp)) {
        items(
            count = shelf.size,
            key = { i -> "continue-${shelf[i].ref.id}" },
            contentType = { "card" },
        ) { i ->
            val ref = shelf[i].ref
            FacetCard(
                cards[i],
                progress = progress[ref.id] ?: 0f,
                textHeight = textHeight,
            ) { navController.navigate(audiobookRoute(ref.id, ref.title, ref.author, ref.cover)) }
        }
    }
}

private fun FacetItem.subtitle(): String = when (this) {
    is FacetItem.Show -> publisher.ifBlank { Lang.t(if (audiobook) "Audiobook" else "Podcast") }
    is FacetItem.Playlist -> subtitle
    is FacetItem.Album -> artists.ifBlank { Lang.t("Album") }
    is FacetItem.Artist -> Lang.t("Artist")
    is FacetItem.Episode -> showName
}

/** What every [FacetCard] of a shelf with [items] keeps free for its texts. */
@Composable
internal fun facetTextHeight(items: List<FacetItem>): Dp = tallestText(items, homeCard().width - 12.dp) { item ->
    listOfNotNull(
        (item as? FacetItem.Show)?.topics?.takeIf { it.isNotEmpty() }?.let { CardText(Lang.name(it), 11f, 16f, atMost = 1) },
        CardText(Lang.name(item.name), 13f, 18f, weight = FontWeight.SemiBold),
        CardText(item.subtitle(), 11f, 16f),
    )
}

@Composable
internal fun FacetCard(item: FacetItem, progress: Float? = null, textHeight: Dp = 0.dp, onClick: () -> Unit) {
    val context = LocalContext.current
    val free = item is FacetItem.Show && item.audiobook && progress == null &&
        remember(item) { FreeAudiobooks.isKnownFree(context, item.id) }
    val round = item is FacetItem.Artist
    val card = homeCard()
    val side = if (round) Alignment.CenterHorizontally else Alignment.Start
    Column(
        horizontalAlignment = side,
        modifier = Modifier
            .width(card.width)
            .padding(6.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() },
    ) {
        Box {
            com.music.spotui.ui.components.ResilientArtworkImage(
                url = item.image,
                modifier = Modifier
                    .size(card.cover)
                    .clip(if (round) CircleShape else PageStyles.current.homeCovers.outline(8f)),
                highRes = false,
                compact = !card.large,
                contentDescription = "",
            )
            if (free) FreeTag(Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
        if (progress != null) {
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .width(card.cover)
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.18f)),
            ) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0.03f, 1f)).background(Color.White))
            }
        }
        Spacer(Modifier.height(6.dp))
        Column(Modifier.heightIn(min = textHeight), horizontalAlignment = side) {
            if (item is FacetItem.Show && item.topics.isNotEmpty()) {
                Text(Lang.name(item.topics), color = ZiroTextSecondary, fontSize = 11.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                text = Lang.name(item.name),
                color = ZiroTextPrimary,
                fontSize = 13.sp,
                // The page's own 24 sp would set the two lines of a long text far apart.
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (round) TextAlign.Center else TextAlign.Start,
            )
            Text(
                text = item.subtitle(),
                color = ZiroTextSecondary,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (round) TextAlign.Center else TextAlign.Start,
            )
        }
    }
}

@Composable
private fun EpisodeList(navController: NavController, episodes: List<FacetItem.Episode>) {
    val vm: PlayerViewModel = hiltViewModel()
    val columns = columnsOnPage(1, atMost = 2)
    Column(Modifier.fillMaxWidth()) {
        episodes.indices.chunked(columns).forEach { row ->
            Row {
                row.forEach { index ->
                    val episode = episodes[index]
                    com.music.spotui.ui.components.EpisodeListRow(
                        navController,
                        vm,
                        episode.info(),
                        subtitle = facts(Lang.name(episode.showName), episodeMeta(episode.info(), entry = null)),
                        modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 8.dp),
                        onOpen = { openEpisode(navController, episodes, index) },
                    ) { playEpisode(episodes.map { it.info() }, episode.info(), vm, navController) }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Opens the page of the episode at [index]; its play button goes on with those after it. */
private fun openEpisode(navController: NavController, episodes: List<FacetItem.Episode>, index: Int) {
    val queue = episodes.drop(index).filter { it.playable }.map { it.song }
    EpisodePages.open(navController, episodes[index].info(), queue)
}

internal fun FacetItem.Episode.info() = EpisodeInfo(
    id = id,
    title = name,
    description = description,
    durationMs = durationMs,
    releaseDate = releaseDate,
    cover = image,
    showId = showId,
    showName = showName,
    explicit = song.explicit,
    playable = playable,
    song = song,
    video = video,
    wide = wide,
    thumb = thumb,
    showCover = showImage,
)

/**
 * The stored form of the sections of a Home chip and of the account's chips, as JSON. Episodes
 * keep their queue entry in the form the offline catalog uses for songs.
 */
internal object FacetJson {
    private const val VERSION = 1

    fun encode(sections: List<FacetSection>, savedAt: Long): JSONObject {
        val rows = JSONArray()
        for (section in sections) {
            val items = JSONArray()
            section.items.forEach { items.put(item(it)) }
            rows.put(JSONObject().put("title", section.title).put("items", items).apply { if (section.card) put("card", true) })
        }
        return JSONObject().put("version", VERSION).put("savedAt", savedAt).put("sections", rows)
    }

    /** The time the sections were saved and the sections, or null when [json] holds none this build reads. */
    fun decode(json: JSONObject): Pair<Long, List<FacetSection>>? {
        if (json.optInt("version") != VERSION) return null
        val rows = json.optJSONArray("sections") ?: return null
        val sections = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val list = row.optJSONArray("items") ?: return@mapNotNull null
            val items = (0 until list.length()).mapNotNull { at -> list.optJSONObject(at)?.let { runCatching { item(it) }.getOrNull() } }
            if (items.isEmpty()) null else FacetSection(row.optString("title"), items, row.optBoolean("card"))
        }
        return if (sections.isEmpty()) null else json.optLong("savedAt") to sections
    }

    fun encodeChips(chips: List<SpotifyHomeChip>): JSONObject {
        val list = JSONArray()
        chips.forEach { list.put(JSONObject().put("id", it.id).put("label", it.label).apply { if (it.parent.isNotEmpty()) put("parent", it.parent) }) }
        return JSONObject().put("version", VERSION).put("chips", list)
    }

    fun decodeChips(json: JSONObject): List<SpotifyHomeChip> {
        if (json.optInt("version") != VERSION) return emptyList()
        val list = json.optJSONArray("chips") ?: return emptyList()
        return (0 until list.length()).mapNotNull { index ->
            val chip = list.optJSONObject(index) ?: return@mapNotNull null
            val id = chip.optString("id")
            if (id.isBlank()) null else SpotifyHomeChip(id, chip.optString("label"), chip.optString("parent"))
        }
    }

    private fun item(item: FacetItem): JSONObject = when (item) {
        is FacetItem.Show -> JSONObject().put("type", "show").put("id", item.id).put("name", item.name)
            .put("publisher", item.publisher).put("image", item.image).put("audiobook", item.audiobook)
        is FacetItem.Episode -> JSONObject().put("type", "episode").put("id", item.id).put("name", item.name)
            .put("showName", item.showName).put("image", item.image).put("durationMs", item.durationMs)
            .put("releaseDate", item.releaseDate).put("playable", item.playable)
            .put("song", FeedSnapshotCache.songJson(item.song)).put("description", item.description)
            .put("showId", item.showId).put("showImage", item.showImage).put("video", item.video)
            .put("wide", item.wide).put("thumb", item.thumb)
        is FacetItem.Playlist -> JSONObject().put("type", "playlist").put("id", item.id).put("name", item.name)
            .put("subtitle", item.subtitle).put("image", item.image)
        is FacetItem.Album -> JSONObject().put("type", "album").put("name", item.name)
            .put("artists", item.artists).put("image", item.image).put("id", item.id)
        is FacetItem.Artist -> JSONObject().put("type", "artist").put("id", item.id).put("name", item.name)
            .put("image", item.image)
    }

    private fun item(json: JSONObject): FacetItem? = when (json.optString("type")) {
        "show" -> FacetItem.Show(json.getString("id"), json.optString("name"), json.optString("publisher"),
            json.optString("image"), json.optBoolean("audiobook"))
        "episode" -> FacetItem.Episode(json.getString("id"), json.optString("name"), json.optString("showName"),
            json.optString("image"), json.optLong("durationMs"), json.optString("releaseDate"), json.optBoolean("playable"),
            FeedSnapshotCache.songFromJson(json.getJSONObject("song")), json.optString("description"), json.optString("showId"),
            json.optString("showImage"), json.optBoolean("video"), json.optString("wide"), json.optString("thumb"))
        "playlist" -> FacetItem.Playlist(json.getString("id"), json.optString("name"), json.optString("subtitle"), json.optString("image"))
        "album" -> FacetItem.Album(json.optString("name"), json.optString("artists"), json.optString("image"), json.optString("id"))
        "artist" -> FacetItem.Artist(json.getString("id"), json.optString("name"), json.optString("image"))
        else -> null
    }
}
