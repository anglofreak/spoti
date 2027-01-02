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
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.di.Palette
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.podcast.DownloadMarkSize
import com.music.spotui.podcast.EpisodeDownloadButton
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.npv.Chapter
import com.music.spotui.podcast.npv.CommentAccess
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.podcast.npv.EpisodeText
import com.music.spotui.podcast.rememberDownloadedEpisodes
import com.music.spotui.stream.AppLinks
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.CoverPicture
import com.music.spotui.ui.artist.HeadingSpacing
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.OutlinedPill
import com.music.spotui.ui.artist.PlayCircle
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.artist.keepsTaps
import com.music.spotui.ui.artist.readFirst
import com.music.spotui.ui.components.BarTitle
import com.music.spotui.ui.components.EpisodeSaveButton
import com.music.spotui.ui.components.FAR
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.PAGE_HEAD
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.scrolled
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.chaptersRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.navigation.transcriptRoute
import com.music.spotui.ui.podcast.ChapterMenu
import com.music.spotui.ui.podcast.ChapterOwner
import com.music.spotui.ui.podcast.ChapterRow
import com.music.spotui.ui.podcast.ChapterSource
import com.music.spotui.ui.podcast.CommentsCard
import com.music.spotui.ui.podcast.CutText
import com.music.spotui.ui.podcast.EpisodeReelCard
import com.music.spotui.ui.podcast.ExplicitMark
import com.music.spotui.ui.podcast.FinishedMark
import com.music.spotui.ui.podcast.HeardBar
import com.music.spotui.ui.podcast.ShadedMark
import com.music.spotui.ui.podcast.episodeMeta
import com.music.spotui.ui.podcast.openForVideo
import com.music.spotui.ui.podcast.rememberChapterNow
import com.music.spotui.ui.podcast.shareEpisode
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.EpisodeViewModel
import com.music.spotui.ui.window.LocalPageEdges
import com.music.spotui.ui.window.drawToEdge
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind

/** The height of the bar below the status bar. */
private val BAR = 52.dp

/** How many chapters the page lists before "Show all", and how many lines of the description. */
private const val CHAPTERS_SHOWN = 3
private const val LINES_SHOWN = 5

private const val HEAD = PAGE_HEAD

/**
 * The page of one podcast episode in the layout of the official app: its picture, title and show, the
 * date and the length or the time left, and its buttons on a backdrop in the picture's colour. Below them
 * the description, whose links open and whose time stamps play the episode from there, the chapters, the
 * listeners' comments, and the ways to the transcript and to the show. The play button stays at the edge of
 * the bar while the page is scrolled.
 */
@Composable
fun EpisodeScreen(navController: NavController, episodeId: String, title: String = "", startMs: Long = 0L) {
    val vm: EpisodeViewModel = hiltViewModel()
    val context = LocalContext.current
    LaunchedEffect(episodeId) { vm.load(context, episodeId, startMs) }

    val episode by vm.episode.collectAsState()
    val extras by vm.extras.collectAsState()
    val failed by vm.failed.collectAsState()
    val isCurrent = episode?.song?.id == vm.currentSongId.value
    val playing = isCurrent && vm.currentSongPlayingState.value
    var aboutOpen by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var chapterMenu by remember { mutableStateOf<Chapter?>(null) }

    val showCover = extras?.show?.cover?.ifBlank { null } ?: episode?.showCover.orEmpty()
    val backdrop = rememberEpisodeBackdrop(showCover.ifBlank { episode?.cover.orEmpty() })
    val chapters = extras?.chapters.orEmpty()
    val chapterNow = rememberChapterNow(chapters, isCurrent, playing)
    val showName = episode?.showName?.ifBlank { null } ?: extras?.show?.name.orEmpty()
    fun openShow() {
        val id = episode?.showId?.ifBlank { null } ?: extras?.show?.id ?: return
        navController.navigate(showRoute(id, showName))
    }
    fun play() {
        if (episode?.playable == false) return AppNotice.show(Lang.t("This episode isn't available"), AppNoticeKind.WARNING)
        val starts = !isCurrent
        vm.play(context)
        if (starts) episode?.let { openForVideo(it, navController) }
    }

    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val status = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val edges = LocalPageEdges.current
    val places = remember { HeadPlaces() }
    val shownTitle = Lang.name(episode?.title?.ifBlank { null } ?: title)
    val filling = with(density) { 90.dp.toPx() }
    val filled = remember(filling) { { (listState.scrolled() / filling).coerceIn(0f, 1f) } }
    val bar = with(density) { BAR.toPx() }

    Box(
        Modifier.fillMaxSize().background(AppBackground).drawBehind {
            // The colour ends where the page is black in the official app, and goes up with the page.
            val gone = listState.scrolled().takeIf { it != FAR } ?: return@drawBehind
            drawToEdge(edges, Brush.verticalGradient(0f to lerp(backdrop.value, Color.Black, 0.52f), 1f to AppBackground, startY = -gone, endY = (380.dp + status).toPx() - gone))
        },
    ) {
        LazyColumn(
            state = listState,
            contentPadding = pagePadding(top = status, bottom = bottomChromeInset() + 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = HEAD) { EpisodeHead(episode, episodeId, shownTitle, showName, showCover, places, navController, ::openShow) }
            if (failed) item(key = "failed") {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(Lang.t("Couldn't load this episode"), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    OutlinedPill(Lang.t("Try again"), { vm.retry(context) })
                }
            }
            val source = extras?.html?.ifBlank { null } ?: extras?.description?.ifBlank { null } ?: episode?.description.orEmpty()
            if (source.isNotBlank()) item(key = "about") {
                EpisodeAbout(source, episode?.durationMs ?: 0L, aboutOpen, onToggle = { aboutOpen = !aboutOpen }, onTime = { vm.play(context, it) })
            }
            if (chapters.isNotEmpty()) {
                item(key = "chapters") {
                    ChaptersHead(extras?.chaptersFromDescription == true, chapters.size > CHAPTERS_SHOWN) { navController.navigate(chaptersRoute(episodeId)) }
                }
                // The chapter that plays is always among those shown.
                val first = (chapterNow - CHAPTERS_SHOWN + 1).coerceAtLeast(0)
                itemsIndexed(chapters.drop(first).take(CHAPTERS_SHOWN), key = { index, _ -> "chapter $index" }, contentType = { _, _ -> "chapter" }) { index, chapter ->
                    ChapterRow(chapter, episode?.song?.id ?: 0, first + index == chapterNow, playing, onMenu = { chapterMenu = chapter }) { vm.play(context, chapter.startMs) }
                }
            }
            if (extras?.loaded == true && PodcastExtras.showComments(context)) item(key = "comments") {
                // Read when the listener comes near them.
                LaunchedEffect(episodeId) { EpisodeNow.loadComments(context, episodeId) }
                val page = EpisodeNow.known(episodeId)?.comments
                if (page != null && page.access != CommentAccess.HIDDEN) {
                    CommentsCard(episodeId, episode?.title.orEmpty(), showName, page, back = ZiroTextPrimary.copy(alpha = 0.1f), modifier = Modifier.padding(top = 16.dp))
                }
            }
            if (episode != null) item(key = "ways") {
                Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                    if (extras?.transcript?.spoken?.isNotEmpty() == true) WayRow(Lang.t("Episode transcript")) { navController.navigate(transcriptRoute(episodeId)) }
                    WayRow(Lang.t("See all episodes"), ::openShow)
                }
            }
        }

        Box(
            Modifier
                .readFirst()
                .keepsTaps { filled() > 0.5f }
                .fillMaxWidth()
                .height(status + BAR)
                .drawBehind { drawToEdge(edges, SolidColor(lerp(backdrop.value, Color.Black, 0.62f)), alpha = filled()) }
                .insidePage()
                .padding(top = status),
        ) {
            ShadedMark(ArtistGlyphs.Back, "Back", { navController.navigateUp() }, Modifier.align(Alignment.CenterStart).padding(start = 10.dp)) { 1f - filled() }
            BarTitle(shownTitle, Modifier.align(Alignment.Center).padding(horizontal = 72.dp)) { places.titleGone(listState.scrolled(), bar) }
            if (episode != null) {
                ShadedMark(ArtistGlyphs.Dots, "More options", { menuOpen = true }, Modifier.align(Alignment.CenterEnd).padding(end = 10.dp)) { 1f - filled() }
            }
        }
        if (episode != null) Box(Modifier.fillMaxWidth().insidePage()) {
            PlayCircle(
                playing,
                ::play,
                Modifier.align(Alignment.TopEnd).padding(end = 15.dp).graphicsLayer {
                    // It goes up with its row until its middle meets the lower edge of the bar.
                    val row = places.buttons.floatValue
                    translationY = maxOf(bar, row - listState.scrolled()) + status.toPx() - size.height / 2f
                    alpha = if (row > 0f) 1f else 0f
                },
            )
        }
    }

    val shown = episode
    if (menuOpen && shown != null) SongOptionsSheet(song = shown.song, navController = navController, context = context, onDismiss = { menuOpen = false })
    chapterMenu?.let { chapter -> if (shown != null) ChapterMenu(chapter, ChapterOwner(shown), navController) { chapterMenu = null } }
}

/** Where the parts of the head lie that the bar follows, in pixels from its top. Only drawing reads them. */
private class HeadPlaces {
    val titleEnd = mutableFloatStateOf(0f)
    val buttons = mutableFloatStateOf(0f)

    /** How much of the title has gone below the bar, which then names the episode, when [scrolled] pixels are gone. */
    fun titleGone(scrolled: Float, bar: Float): Float {
        val end = titleEnd.floatValue
        if (scrolled == FAR) return 1f
        return if (end <= 0f) 0f else ((scrolled - (end - bar)) / (bar / 2f) + 1f).coerceIn(0f, 1f)
    }
}

/** Whether two addresses name the same picture, which the service offers in several sizes. */
private fun samePicture(one: String, other: String): Boolean = one.substringAfterLast('/').takeLast(PICTURE_NAME) == other.substringAfterLast('/').takeLast(PICTURE_NAME)

/** The end of a picture's address that is the same in every size. */
private const val PICTURE_NAME = 24

/** The picture, title, show, date and buttons of an episode. The place of the play button is left free. */
@Composable
private fun EpisodeHead(episode: EpisodeInfo?, episodeId: String, title: String, showName: String, showCover: String, places: HeadPlaces, nav: NavController, onShow: () -> Unit) {
    val context = LocalContext.current
    val revision by PodcastProgress.revision.collectAsState()
    val entry = remember(episodeId, revision) { PodcastProgress.entry(context, episodeId) }
    // An episode without a picture of its own has none here, as in the official app.
    val wide = episode?.wide.orEmpty()
    val square = episode?.cover.orEmpty().takeIf { wide.isBlank() && showCover.isNotBlank() && !samePicture(it, showCover) }.orEmpty()
    Column(Modifier.fillMaxWidth()) {
        if (wide.isNotBlank() || square.isNotBlank()) {
            Box(Modifier.fillMaxWidth().padding(top = 35.dp), contentAlignment = Alignment.Center) {
                val shape = LookUi.round(4f)
                ResilientArtworkImage(
                    url = wide.ifBlank { square },
                    modifier = Modifier.size(if (wide.isNotBlank()) 287.dp else 162.dp, 162.dp).shadow(16.dp, shape).clip(shape),
                    highRes = true,
                    contentDescription = "",
                )
            }
        }
        Text(
            title,
            color = ZiroTextPrimary,
            fontSize = 22.sp,
            lineHeight = 29.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = HeadingSpacing,
            maxLines = 5,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(start = 16.dp, end = 16.dp, top = if (wide.isNotBlank() || square.isNotBlank()) 40.dp else 43.dp)
                .onPlaced { places.titleEnd.floatValue = it.positionInParent().y + it.size.height }
                .semantics { heading() },
        )
        if (showName.isNotBlank()) {
            Row(
                Modifier
                    .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClickLabel = Lang.t("Go to podcast"), onClick = onShow)
                    .padding(start = 16.dp, end = 16.dp, top = 11.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showCover.isNotBlank()) {
                    CoverPicture(showCover, 20.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(Lang.name(showName), color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (episode != null) {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).heightIn(min = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                if (episode.explicit) {
                    ExplicitMark()
                    Spacer(Modifier.width(5.dp))
                }
                Text(episodeMeta(episode, entry), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (entry?.played == true) FinishedMark(Modifier.padding(start = 5.dp))
                if (entry != null && !entry.played && entry.positionMs > 0) HeardBar(entry.fraction, Modifier.padding(start = 6.dp).width(88.dp))
            }
            Row(
                Modifier.padding(start = 4.dp, top = 9.dp).height(56.dp).onPlaced { places.buttons.floatValue = it.positionInParent().y + it.size.height / 2f },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EpisodeReelCard(SpotifyWatchFeed.EPISODE, episodeId, nav, Modifier.padding(start = 12.dp))
                EpisodeSaveButton(episode.song, size = 22.dp, touch = 48.dp, off = ZiroTextSecondary)
                if (episode.playable) EpisodeDownloadButton(episode.song, episode.song.url in rememberDownloadedEpisodes(), size = DownloadMarkSize, touch = 48.dp)
                MarkButton(MenuGlyphs.Share, "Share", { shareEpisode(episode.copy(showName = showName)) }, tint = ZiroTextSecondary)
            }
        }
    }
}

/** The colour of the picture [cover], to which the page turns once it is known. Only the drawing of the page reads it. */
@Composable
private fun rememberEpisodeBackdrop(cover: String): State<Color> {
    val context = LocalContext.current
    var tint by remember { mutableStateOf(Palette.known(cover) ?: Color(0xFF3A3A3A)) }
    val backdrop = animateColorAsState(tint, label = "episode-tint")
    LaunchedEffect(cover) {
        if (cover.isNotBlank()) Palette().extractTintColor(context, cover) { tint = it }
    }
    return backdrop
}

/** The heading of the chapters; "Show all" opens the page with every one of them. */
@Composable
private fun ChaptersHead(fromDescription: Boolean, more: Boolean, onMore: () -> Unit) = Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp)) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp).heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(Lang.t("Chapters"), color = ZiroTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
        if (more) {
            Text(
                Lang.t("Show all"),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onMore).padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
    ChapterSource(fromDescription, Modifier.padding(horizontal = 16.dp))
}

/** A row that leads to another page. */
@Composable
private fun WayRow(label: String, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button, onClick = onClick)
        .heightIn(min = 56.dp)
        .padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, modifier = Modifier.weight(1f))
    Icon(ArtistGlyphs.Forward, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(24.dp))
}

/**
 * The description. Its links open, its time stamps run [onTime], and a tap anywhere else shows all of it.
 * While it is cut, "see more" stands at the end of its last line.
 */
@Composable
private fun EpisodeAbout(source: String, durationMs: Long, open: Boolean, onToggle: () -> Unit, onTime: (Long) -> Unit) {
    val context = LocalContext.current
    val about = remember(source, durationMs) { EpisodeText.of(source, durationMs) }
    val accent = ZiroRed
    val bright = ZiroTextPrimary
    val text = remember(about, accent, bright) {
        val time = TextLinkStyles(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold))
        val link = TextLinkStyles(SpanStyle(color = bright, textDecoration = TextDecoration.Underline))
        AnnotatedString.Builder(about.text).apply {
            for (mark in about.marks) when (mark) {
                is EpisodeText.Link -> addLink(LinkAnnotation.Clickable("link", link) { openEpisodeLink(context, mark.address) }, mark.start, mark.end)
                is EpisodeText.Time -> addLink(LinkAnnotation.Clickable("time", time) { onTime(mark.ms) }, mark.start, mark.end)
            }
        }.toAnnotatedString()
    }
    CutText(
        text,
        TextStyle(color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 19.5.sp),
        bright,
        LINES_SHOWN,
        open,
        onToggle,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
    )
}

/** Opens a link of a description: the app's own page when it has one, else the browser. */
private fun openEpisodeLink(context: Context, address: String) {
    if (AppLinks.openInApp(context, address)) return
    val opened = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    if (opened.isFailure) AppNotice.error(Lang.t("Couldn't open this link"))
}
