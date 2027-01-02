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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.NavController
import com.music.spotui.cache.ThermalGuard
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.EpisodeVideos
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.watch.EpisodePreview
import com.music.spotui.podcast.watch.EpisodeWatching
import com.music.spotui.power.PowerMode
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first

/** An episode on a card of its own, below the [title] the feed gives it. */
internal class FeedEpisode(val title: String, val episode: EpisodeInfo)

/** Where a card stands in the list: the edges of its picture, or of the whole card when it has none, in pixels. */
internal data class CardPlace(val id: String, val top: Int, val bottom: Int)

/** The card whose preview runs: the topmost one that is wholly between [from] and [to], or null. */
internal fun cardInView(cards: List<CardPlace>, from: Int, to: Int): String? =
    cards.sortedBy { it.top }.firstOrNull { it.top >= from && it.bottom <= to }?.id

/** Whether at least half of the card is still between [from] and [to], so that its preview goes on during scrolling. */
internal fun CardPlace.halfSeen(from: Int, to: Int): Boolean =
    (minOf(bottom, to) - maxOf(top, from)) * 2 >= bottom - top

/**
 * The cards of a feed and the preview of the one in view. When the list comes to rest, the topmost card that is wholly
 * seen becomes the active one; a moment later its video runs without sound.
 */
@Stable
internal class FeedStage(val preview: EpisodePreview, private val list: LazyListState, private val barKey: String) {
    /** The height above the picture and of the picture in each row, by the key of the row. */
    private val pictures = HashMap<String, IntArray>()
    private var cards: Map<String, EpisodeInfo> = emptyMap()

    fun hold(episodes: List<FeedEpisode>) {
        cards = episodes.associate { rowKey(it.episode.id) to it.episode }
    }

    fun headed(id: String, height: Int) {
        pictures.getOrPut(rowKey(id)) { IntArray(2) }[0] = height
    }

    fun pictured(id: String, height: Int) {
        pictures.getOrPut(rowKey(id)) { IntArray(2) }[1] = height
    }

    private fun places(): List<CardPlace> = list.layoutInfo.visibleItemsInfo.mapNotNull { row ->
        val episode = cards[row.key] ?: return@mapNotNull null
        val picture = pictures[row.key]?.takeIf { it[1] > 0 } ?: return@mapNotNull null
        CardPlace(episode.id, row.offset + picture[0], row.offset + picture[0] + picture[1])
    }

    /** The part of the list between the bar with the chips and the bars at the bottom. */
    private fun window(): Pair<Int, Int> {
        val info = list.layoutInfo
        val bar = info.visibleItemsInfo.firstOrNull { it.key == barKey }
        return maxOf(0, (bar?.offset ?: 0) + (bar?.size ?: 0)) to info.viewportEndOffset - info.afterContentPadding
    }

    /** Follows the list until the page is left. */
    suspend fun follow(context: Context) = snapshotFlow { list.isScrollInProgress }.collectLatest { moving ->
        if (moving) {
            while (true) {
                delay(LOOK_MS)
                val (from, to) = window()
                if (preview.active != null && places().none { it.id == preview.active && it.halfSeen(from, to) }) preview.show(null)
            }
        } else {
            delay(REST_MS)
            // The first rows may not be laid out yet.
            snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > 0 }
            val (from, to) = window()
            val episode = cards[rowKey(cardInView(places(), from, to).orEmpty())]
            preview.show(episode, episode?.let { PodcastProgress.entry(context, it.id).heardMs() } ?: 0L)
        }
    }

    companion object {
        /** How long the list rests before a card is chosen. */
        private const val REST_MS = 450L
        private const val LOOK_MS = 100L

        fun rowKey(id: String) = "podcast-card-$id"
    }
}

/**
 * The stage for the cards of [episodes] in the [list], whose bar with the chips has the key [barKey]. The previews
 * rest while the list itself is not [shown].
 */
@Composable
internal fun rememberFeedStage(episodes: List<FeedEpisode>, list: LazyListState, barKey: String, shown: Boolean = true): FeedStage {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player: PlayerViewModel = hiltViewModel()
    val stage = remember(list) { FeedStage(EpisodePreview(context, scope), list, barKey) }
    stage.hold(episodes)
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val open = shown && state.isAtLeast(Lifecycle.State.RESUMED) && episodes.isNotEmpty()
    LaunchedEffect(stage, open, episodes) { if (open) stage.follow(context) else stage.preview.rest() }
    DisposableEffect(stage) { onDispose { stage.preview.rest() } }
    // A song that starts is heard instead of the preview.
    LaunchedEffect(stage) { snapshotFlow { player.currentSongPlayingState.value }.drop(1).filter { it }.collect { stage.preview.hush(goOn = false) } }
    return stage
}

/** The rows of [cards] in a list, [columns] beside each other on a wide page. The menu of a card is opened with [onMenu]. */
internal fun LazyListScope.podcastCards(
    cards: List<FeedEpisode>,
    columns: Int,
    stage: FeedStage,
    navController: NavController,
    queue: List<EpisodeInfo>,
    onMenu: (EpisodeInfo) -> Unit,
) {
    for (row in cards.chunked(columns)) {
        item(key = FeedStage.rowKey(row.first().episode.id), contentType = if (row.first().episode.video) "podcast-video" else "podcast-sound") {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 32.dp).then(if (columns > 1) Modifier.padding(horizontal = 8.dp) else Modifier),
                horizontalArrangement = Arrangement.spacedBy(if (columns > 1) 8.dp else 0.dp),
            ) {
                row.forEachIndexed { index, card ->
                    FeedCard(card, first = index == 0, stage, navController, queue, onMenu, Modifier.weight(1f))
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** A card of a feed. In a row that is moved [sideways] its width counts for the preview, and its picture has round corners. */
@Composable
internal fun FeedCard(
    card: FeedEpisode,
    first: Boolean,
    stage: FeedStage,
    navController: NavController,
    queue: List<EpisodeInfo>,
    onMenu: (EpisodeInfo) -> Unit,
    modifier: Modifier,
    sideways: Boolean = false,
) {
    val context = LocalContext.current
    val player: PlayerViewModel = hiltViewModel()
    val episode = card.episode
    val revision by PodcastProgress.revision.collectAsState()
    val entry = remember(episode.id, revision) { PodcastProgress.entry(context, episode.id) }
    val current = episode.song.id == player.currentSongId.value
    val playing = current && player.currentSongPlayingState.value
    val preview = stage.preview
    val actions = remember(episode, queue) {
        EpisodeCardActions(
            open = { EpisodePages.open(navController, episode, songsFrom(queue, episode)) },
            openShow = { if (episode.showId.isNotBlank()) navController.navigate(showRoute(episode.showId, episode.showName)) },
            menu = { onMenu(episode) },
            play = {
                val place = preview.placeMs().takeIf { preview.active == episode.id }
                preview.hush(goOn = false)
                playEpisode(queue, episode, player, navController, place)
            },
            watch = {
                val place = preview.placeMs().takeIf { preview.active == episode.id }
                preview.hush(goOn = false)
                watchEpisode(queue, episode, player, navController, place)
            },
            sound = { preview.toggleSound(episode, PodcastProgress.entry(context, episode.id).heardMs()) },
        )
    }
    Column(modifier) {
        if (card.title.isNotBlank()) {
            FeedHeading(card.title, Modifier.onSizeChanged { if (first) stage.headed(episode.id, it.height) }.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp).heightIn(min = 25.dp))
        }
        val measured = Modifier.onSizeChanged { if (first) stage.pictured(episode.id, if (sideways) it.width else if (episode.video) it.width * 9 / 16 else it.height) }
        if (episode.video) {
            EpisodeVideoCard(episode, entry, preview, playing, starting = false, actions, measured, if (sideways) LookUi.round(8f) else RectangleShape)
        } else {
            val quiet = remember { PowerMode.heatFloor(context) != ThermalGuard.NONE }
            EpisodeSoundCard(episode, entry, preview, quiet, playing, starting = false, actions, Modifier.padding(horizontal = 16.dp).then(measured))
        }
    }
}

/** The songs of [episodes] from [first] on that can be played. */
internal fun songsFrom(episodes: List<EpisodeInfo>, first: EpisodeInfo): List<SongsModel> =
    episodes.dropWhile { it.id != first.id }.ifEmpty { listOf(first) }.filter { it.playable }.map { it.song }

/**
 * Plays [episode] with those after it in [episodes], or pauses and resumes it while it is the current one. With
 * [fromMs] a start begins at that moment of the episode instead of where the listener stopped. The player opens for
 * an episode that starts with a video, as in the official app.
 */
internal fun playEpisode(episodes: List<EpisodeInfo>, episode: EpisodeInfo, player: PlayerViewModel, nav: NavController, fromMs: Long? = null) {
    if (!episode.playable) {
        AppNotice.show(Lang.t("This episode isn't available"), AppNoticeKind.WARNING)
        return
    }
    val song = episode.song
    if (song.id == player.currentSongId.value) {
        SongPlayer.togglePlayback()
        return
    }
    player.updateQueue(songsFrom(episodes, episode))
    player.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
    if (fromMs != null) SongPlayer.handOverStart(song.url, fromMs.coerceAtLeast(1L))
    SongPlayer.playSong(song.url, nav.context)
    openForVideo(episode, nav)
}

/** Opens the player when [episode], which was just started, is watched. */
internal fun openForVideo(episode: EpisodeInfo, nav: NavController) {
    if (episode.video && EpisodeWatching.watches(nav.context)) NowPlayingPane.show(nav)
}

/** What a tap on the picture of a video does: the episode plays with its video in the player, which opens. */
internal fun watchEpisode(episodes: List<EpisodeInfo>, episode: EpisodeInfo, player: PlayerViewModel, nav: NavController, fromMs: Long? = null) {
    EpisodeWatching.wish(nav.context, episode.id)
    if (episode.song.id != player.currentSongId.value) return playEpisode(episodes, episode, player, nav, fromMs)
    if (!SongPlayer.isPlaying()) SongPlayer.togglePlayback()
    // The player has not asked for the video yet when it was closed all the time.
    if (EpisodeVideos.known(episode.id) != false) EpisodeWatching.watch(nav.context, episode.song.url)
    NowPlayingPane.show(nav)
}

/** The menu of the episode that [menu] holds. */
@Composable
internal fun EpisodeMenu(episode: EpisodeInfo?, navController: NavController, onDismiss: () -> Unit) {
    if (episode != null) SongOptionsSheet(song = episode.song, navController = navController, context = LocalContext.current, onDismiss = onDismiss)
}

/** Remembers whose menu is open. */
@Composable
internal fun rememberEpisodeMenu(navController: NavController): (EpisodeInfo) -> Unit {
    var menu by remember { mutableStateOf<EpisodeInfo?>(null) }
    EpisodeMenu(menu, navController) { menu = null }
    return { menu = it }
}
