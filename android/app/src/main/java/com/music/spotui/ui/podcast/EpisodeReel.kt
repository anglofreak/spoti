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
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.metrolist.spotify.SpotifyWatchFeed
import com.metrolist.spotify.SpotifyWatchFeed.Moment
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyImage
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodeMoments
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.podcast.npv.CommentAccess
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.podcast.watch.EpisodePreview
import com.music.spotui.preview.ArtistBorder
import com.music.spotui.preview.EmptyCard
import com.music.spotui.preview.Failed
import com.music.spotui.preview.FollowActivePage
import com.music.spotui.preview.FollowPill
import com.music.spotui.preview.GlyphButton
import com.music.spotui.preview.PreviewViewModel
import com.music.spotui.preview.ReelCardShape
import com.music.spotui.preview.ReelGround
import com.music.spotui.preview.ReelIcons
import com.music.spotui.preview.ReelPager
import com.music.spotui.preview.ReelProgress
import com.music.spotui.preview.Shade
import com.music.spotui.preview.SwipeHint
import com.music.spotui.preview.TagRow
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.EpisodeSaveButton
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.PreviewCover
import com.music.spotui.ui.components.PreviewFrame
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.scrollingText
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.backgroundToEdge
import com.music.spotui.ui.window.uprightClip
import com.music.spotui.ui.window.windowLayout
import com.music.spotui.update.AppNotice
import com.music.spotui.update.NoticePill
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/** The feed of moments of a podcast: one episode on each card, whose video runs with its words, as in the official app. */
object EpisodeReel {
    const val ROUTE = "previews/episodes/{kind}/{id}?name={name}"

    /** Opens the feed [kind] of [id], which stands under [name]. */
    fun open(nav: NavController, kind: String, id: String, name: String) =
        nav.navigate("previews/episodes/$kind/${Uri.encode(id)}?name=${Uri.encode(name)}")
}

/** What a feed holds, also while a page that was opened from it covers it. */
@Stable
internal class EpisodeReelModel(private val app: Context, private val kind: String, private val id: String) : ViewModel() {
    var moments by mutableStateOf<List<Moment>>(emptyList())
        private set
    var failed by mutableStateOf(false)
        private set

    /** What the catalog knows of the episodes. */
    val episodes = mutableStateMapOf<String, EpisodeInfo>()

    /** Whether the next card is heard. */
    var sound = true
    private var next: ByteArray? = null
    private var job: Job? = null

    /** Asks for the first cards, or for those after the last one. */
    fun more() {
        if (job?.isActive == true || (moments.isNotEmpty() && next == null)) return
        failed = false
        job = viewModelScope.launch {
            val page = EpisodeMoments.page(app, kind, id, next)
            if (page != null) {
                next = page.next
                moments = (moments + page.moments).distinctBy { it.episodeId }
            }
            failed = moments.isEmpty()
        }
    }

    suspend fun learn(moment: Moment): EpisodeInfo = episodes[moment.episodeId]
        ?: Podcasts.episode(app, moment.episodeId).getOrNull()?.also { episodes[moment.episodeId] = it }
        ?: plain(moment)
}

/** The episode of [moment] as the feed itself describes it. */
private fun plain(moment: Moment) = EpisodePages.infoOf(
    Podcasts.songOf(SpotifyEpisodeDetails(id = moment.episodeId, name = moment.title, images = listOf(SpotifyImage(moment.cover)), showName = moment.show?.name.orEmpty())),
)

private fun clipOf(moment: Moment) = EpisodePreview.Clip(moment.startMs, moment.endMs, moment.clip, moment.video)

@Composable
internal fun EpisodeReelScreen(nav: NavController, kind: String, id: String, name: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player: PlayerViewModel = hiltViewModel()
    val model = viewModel { EpisodeReelModel(context.applicationContext, kind, id) }
    val preview = remember { EpisodePreview(context, scope) }
    val moments = model.moments
    val pager = rememberPagerState { model.moments.size }
    var active by remember { mutableIntStateOf(-1) }
    val moment = moments.getOrNull(active)
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val open = state.isAtLeast(Lifecycle.State.RESUMED) && !NowPlayingPane.fillsWindow

    LaunchedEffect(model) {
        if (model.moments.isEmpty()) model.more()
        Podcasts.refreshFollowed(context)
    }
    LaunchedEffect(open, moment?.episodeId) {
        if (!open) return@LaunchedEffect preview.rest()
        if (moment == null) return@LaunchedEffect
        // The sound may have been turned off by another app or the headphones, too.
        if (preview.active != null) model.sound = preview.loud
        preview.show(null)
        if (active >= moments.size - 3) model.more()
        val episode = model.learn(moment)
        if (model.sound) preview.toggleSound(episode, 0L, clipOf(moment)) else preview.show(episode, 0L, clipOf(moment))
        EpisodeNow.loadComments(context, episode.id)
        moments.getOrNull(active + 1)?.let { model.learn(it) }
    }
    DisposableEffect(preview) { onDispose { preview.rest() } }
    // A song that starts is heard instead of the preview.
    LaunchedEffect(preview) { snapshotFlow { player.currentSongPlayingState.value }.drop(1).filter { it }.collect { preview.hush(goOn = false) } }

    val hints = remember { context.getSharedPreferences(PreviewViewModel.HINT_STORE, Context.MODE_PRIVATE) }
    var hint by remember { mutableStateOf(!hints.getBoolean(PreviewViewModel.HINT_SEEN, false)) }
    if (hint && active > 0) LaunchedEffect(Unit) {
        hint = false
        hints.edit().putBoolean(PreviewViewModel.HINT_SEEN, true).apply()
    }
    var comments by remember { mutableStateOf<EpisodeInfo?>(null) }
    val onMenu = rememberEpisodeMenu(nav)

    Box(Modifier.fillMaxSize().backgroundToEdge(ReelGround)) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().clipToBounds()) {
            if (moments.isEmpty()) {
                EmptyCard(Color.Black) { if (model.failed) Failed(model::more) }
            } else {
                FollowActivePage(pager) { active = it }
                ReelPager(pager, key = { moments.getOrNull(it)?.episodeId ?: it }) { index ->
                    val here = moments.getOrNull(index) ?: return@ReelPager
                    val episode = model.episodes[here.episodeId] ?: remember(here) { plain(here) }
                    MomentCard(
                        here,
                        episode,
                        preview,
                        nav,
                        onWatch = {
                            if (hint) {
                                hint = false
                            } else {
                                val place = if (preview.active == episode.id) preview.placeMs() else null
                                preview.hush(goOn = false)
                                model.sound = false
                                val from = place ?: here.startMs.takeIf { it > 0L }
                                if (episode.video) {
                                    watchEpisode(listOf(episode), episode, player, nav, from)
                                } else {
                                    if (episode.song.id != player.currentSongId.value || !SongPlayer.isPlaying()) playEpisode(listOf(episode), episode, player, nav, from)
                                    NowPlayingPane.show(nav)
                                }
                            }
                        },
                        onComments = { comments = episode },
                        onMenu = { onMenu(episode) },
                    )
                }
            }
            Header(name, preview.loud, nav::navigateUp) {
                val shown = moment ?: return@Header
                preview.toggleSound(model.episodes[shown.episodeId] ?: plain(shown), 0L, clipOf(shown))
                model.sound = preview.loud
            }
            NoticePill(Modifier.align(Alignment.TopCenter).padding(start = 16.dp, end = 16.dp, top = 64.dp), fromTop = true)
        }
        if (hint && active == 0 && moments.size > 1) SwipeHint()
    }
    comments?.let { CommentsSheet(it.id, it.title, it.showName, null) { comments = null } }
}

/** Back, the name of the feed and the sound switch over the cards. */
@Composable
private fun Header(name: String, loud: Boolean, onBack: () -> Unit, onSound: () -> Unit) = Box(Modifier.fillMaxWidth().height(HEADER)) {
    GlyphButton(ReelIcons.Back, "Back", 24.dp, Modifier.align(Alignment.CenterStart).padding(start = 8.dp), onBack)
    Text(
        Lang.name(name),
        color = Color.White,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier.align(Alignment.Center).padding(horizontal = 62.dp).redrawnAlone(room = 4.dp).scrollingText(name, rounds = Int.MAX_VALUE, restMs = 1_600L),
    )
    GlyphButton(if (loud) ReelIcons.Sound else ReelIcons.Muted, if (loud) "Mute" else "Unmute", 24.dp, Modifier.align(Alignment.CenterEnd).padding(end = 8.dp), onSound)
}

/** One episode of the feed: its moment, and below it the comments, the podcast, the tags and the episode. In a low window these stand beside the picture. */
@Composable
private fun MomentCard(
    moment: Moment,
    episode: EpisodeInfo,
    preview: EpisodePreview,
    nav: NavController,
    onWatch: () -> Unit,
    onComments: () -> Unit,
    onMenu: () -> Unit,
) {
    val active = preview.active == episode.id
    val beside = windowLayout().lowLandscape
    val facts: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier) {
            Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                if (moment.video.isEmpty()) CommentsButton(episode.id, Modifier.align(Alignment.End).padding(end = 7.dp), onComments)
                moment.show?.let { ShowRow(it, nav) { shareEpisode(episode) } }
                Spacer(Modifier.height(7.dp))
                if (moment.about.isEmpty()) {
                    TagRow(moment.tags, onTag = { EpisodeReel.open(nav, SpotifyWatchFeed.TAG, it.id, it.title) }, onMenu)
                } else {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(Lang.name(moment.about), color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        GlyphButton(ReelIcons.More, "More options", 24.dp, Modifier.height(36.dp), onMenu)
                    }
                }
                Spacer(Modifier.height(14.dp))
                EpisodeBox(moment, episode) { EpisodePages.open(nav, episode) }
            }
            ReelProgress(
                active = active,
                moving = false,
                id = episode.id,
                color = Color.White,
                pulse = null,
                progressOf = { preview.through() },
                modifier = Modifier.align(Alignment.BottomCenter).padding(start = 29.dp, end = 29.dp, bottom = 5.dp),
            )
        }
    }
    val tap = Modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClickLabel = Lang.t("Play"), onClick = onWatch)
    if (beside) {
        Row(Modifier.fillMaxSize().clip(ReelCardShape).background(Color.Black), verticalAlignment = Alignment.Bottom) {
            Box(Modifier.weight(1.3f).fillMaxHeight().then(tap), contentAlignment = Alignment.Center) { MomentPicture(moment, episode, preview, active) }
            facts(Modifier.weight(1f))
        }
    } else {
        Box(Modifier.fillMaxSize().uprightClip().clip(ReelCardShape).background(Color.Black).then(tap)) {
            // The middle of the picture is two fifths down the card; an upright video fills it.
            if (moment.video.isNotEmpty()) {
                MomentPicture(moment, episode, preview, active)
                Shade(video = true)
            } else Box(
                Modifier.layout { measurable, constraints ->
                    val picture = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        picture.place((constraints.maxWidth - picture.width) / 2, (constraints.maxHeight * 0.4f - picture.height / 2f).roundToInt())
                    }
                },
            ) { MomentPicture(moment, episode, preview, active) }
            facts(Modifier.align(Alignment.BottomCenter))
        }
    }
}

/** The video of the moment with the words that are spoken, or the cover of an episode that is only heard. */
@Composable
private fun MomentPicture(moment: Moment, episode: EpisodeInfo, preview: EpisodePreview, active: Boolean) =
    Box(if (moment.video.isEmpty()) Modifier.fillMaxWidth().aspectRatio(16f / 9f) else Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val still = moment.still.ifEmpty { episode.wide }
        val wide = still.isNotBlank()
        ResilientArtworkImage(
            url = still.ifBlank { moment.cover },
            modifier = Modifier.fillMaxHeight().then(if (wide) Modifier.fillMaxWidth() else Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp))),
            highRes = true,
            contentDescription = "",
        )
        if (active) {
            val filling = if (moment.video.isEmpty()) Modifier else Modifier.graphicsLayer {
                // A video that is nearly as slim as the card loses a little of its edges instead of leaving stripes.
                val slimmer = preview.aspect * size.height / size.width
                val scale = max(slimmer, 1f / slimmer).takeIf { it < NEARLY } ?: 1f
                scaleX = scale
                scaleY = scale
            }
            MovingPicture(preview, Modifier.matchParentSize().then(filling))
            Caption({ preview.caption }, Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp).padding(bottom = 8.dp))
        }
    }

/** Opens the comments; their number stands below the icon once it is known. */
@Composable
private fun CommentsButton(episodeId: String, modifier: Modifier, onClick: () -> Unit) {
    val page = EpisodeNow.known(episodeId)?.comments
    if (page?.access == CommentAccess.HIDDEN) return
    Column(modifier.width(48.dp).height(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        GlyphButton(ReelIcons.Comments, "Comments", 24.dp, onClick = onClick)
        val count = page?.total ?: 0
        if (count > 0) Text("$count", color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, modifier = Modifier.offset(y = (-3).dp))
    }
}

/** The podcast with its followers, a Follow button and the share button. */
@Composable
private fun ShowRow(show: SpotifyWatchFeed.Artist, nav: NavController, onShare: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val followed by Podcasts.followed.collectAsState()
    var wish by remember(show.id) { mutableStateOf<Boolean?>(null) }
    val following = wish ?: (followed?.any { it.id == show.id } == true)
    Row(Modifier.fillMaxWidth().height(40.dp).padding(end = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f, fill = false)
                    .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClickLabel = Lang.t("Go to podcast")) { nav.navigate(showRoute(show.id, show.name)) }
                    .padding(start = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ResilientArtworkImage(url = show.image, modifier = Modifier.size(31.dp).clip(RoundedCornerShape(4.dp)), highRes = false, compact = true, contentDescription = "")
                Column(Modifier.padding(start = 9.dp).weight(1f, fill = false)) {
                    Text(Lang.name(show.name), color = Color.White, fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (show.followers.isNotBlank()) Text(show.followers, color = Color.White, fontSize = 11.5.sp, lineHeight = 14.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.width(8.dp))
            FollowPill(following) {
                val follow = !following
                wish = follow
                scope.launch {
                    // The page of the show names its publisher, which the library shows.
                    val info = Podcasts.show(context, show.id).getOrNull() ?: ShowInfo(show.id, show.name, "", "", show.image, follow)
                    if (!Podcasts.setFollowed(context, info, follow)) AppNotice.error(Lang.t("Couldn't update your library"))
                    wish = null
                }
            }
        }
        GlyphButton(MenuGlyphs.Share, "Share", 23.dp, onClick = onShare)
    }
}

/** The episode itself: a tap opens its page, the plus saves it. */
@Composable
private fun EpisodeBox(moment: Moment, episode: EpisodeInfo, onOpen: () -> Unit) = Row(
    Modifier
        .padding(horizontal = 8.dp)
        .fillMaxWidth()
        .heightIn(min = 78.dp)
        .clip(RoundedCornerShape(16.dp))
        .background(Color(0x21FFFFFF))
        .clickable(role = Role.Button, onClick = onOpen)
        .padding(start = 8.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    ResilientArtworkImage(url = episode.cover, modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)), highRes = false, compact = true, contentDescription = "")
    Column(Modifier.weight(1f).padding(start = 8.dp, top = 6.dp, bottom = 6.dp)) {
        Text(Lang.name(moment.title), color = Color.White, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(if (episode.releaseDate.isBlank()) moment.line else facts(episodeDay(episode.releaseDate), episodeLength(episode, null)), color = Color(0xD9FFFFFF), fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    EpisodeSaveButton(episode.song, size = 27.dp, touch = 48.dp)
}

/** The previews picture on the page of a podcast or an episode with the space after it. It takes no space while there are no moments to show. */
@Composable
internal fun EpisodeReelCard(kind: String, id: String, nav: NavController, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var first by remember(kind, id) { mutableStateOf(EpisodeMoments.known(kind, id)?.moments?.firstOrNull()) }
    LaunchedEffect(kind, id) { if (first == null) first = EpisodeMoments.page(context, kind, id)?.moments?.firstOrNull() }
    AnimatedVisibility(first != null, modifier, enter = fadeIn() + expandHorizontally()) {
        PreviewFrame(
            border = { ArtistBorder },
            played = rememberSaveable { mutableStateOf(false) },
            onClick = { EpisodeReel.open(nav, kind, id, first?.show?.name.orEmpty()) },
            modifier = Modifier.padding(end = 16.dp),
        ) { PreviewCover(first?.run { still.ifEmpty { cover } }.orEmpty()) }
    }
}

private const val NEARLY = 1.35f
private val HEADER = 54.dp
