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

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.podcast.npv.Transcript
import com.music.spotui.podcast.npv.TranscriptKind
import com.music.spotui.podcast.npv.TranscriptLine
import com.music.spotui.podcast.npv.TranscriptTiming
import com.music.spotui.podcast.npv.rememberEpisodeClock
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.verticalFadingEdges
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.window.backgroundToEdge
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pageSide

/** The look of a transcript: the size of its lines, and the colours of what was said and what comes. */
internal class TranscriptLook(val size: TextUnit, val height: TextUnit, val said: Color, val coming: Color, val stamps: Boolean, val padding: PaddingValues)

/**
 * The lines of a [transcript]. While its episode plays ([clock] is its time, null when another one is current), the
 * words that were said change colour one by one, and the list keeps the line being said in view unless the listener
 * scrolls it, which it only lets them do with [scrolls]. A tap on a line runs [onLine] with its start.
 */
@Composable
internal fun TranscriptLines(
    transcript: Transcript,
    clock: State<Long>?,
    look: TranscriptLook,
    modifier: Modifier = Modifier,
    scrolls: Boolean = true,
    onLine: (Long) -> Unit,
) {
    val lines = transcript.spoken
    val timed = transcript.timing != TranscriptTiming.NONE
    val active by remember(transcript, clock) { derivedStateOf { if (clock == null || !timed) -1 else transcript.activeIndex(clock.value) } }
    val stamped = remember(transcript, look.stamps) { if (look.stamps && timed) stampedLines(lines) else emptySet() }
    val listState = rememberLazyListState()
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    var heldUntil by remember { mutableLongStateOf(0L) }
    LaunchedEffect(dragged) { if (dragged) heldUntil = System.currentTimeMillis() + 4_000L }
    val margin = with(LocalDensity.current) { 8.dp.toPx() }
    LaunchedEffect(active) {
        if (active < 0 || System.currentTimeMillis() < heldUntil || listState.isScrollInProgress) return@LaunchedEffect
        val target = (active - 1).coerceAtLeast(0)
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
        if (info != null) listState.animateScrollBy(info.offset.toFloat() - margin) else listState.scrollToItem(target)
    }
    LazyColumn(state = listState, contentPadding = look.padding, userScrollEnabled = scrolls, modifier = modifier) {
        itemsIndexed(lines, key = { index, line -> "${line.startMs}:$index" }) { index, line ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable(remember { MutableInteractionSource() }, indication = null, enabled = timed, role = Role.Button) {
                        onLine(line.startMs)
                        heldUntil = 0L
                    },
            ) {
                if (index in stamped) {
                    Text(clockText(line.startMs), color = look.said.copy(alpha = 0.85f), fontSize = 15.sp, modifier = Modifier.padding(top = if (index == 0) 0.dp else 24.dp, bottom = 8.dp))
                }
                // Only the line being said follows the time; the others are said or to come as a whole.
                val said by remember(transcript, clock, index) {
                    derivedStateOf {
                        when {
                            clock == null || !timed || index < active -> line.text.length
                            index == active -> transcript.spokenChars(index, clock.value)
                            else -> 0
                        }
                    }
                }
                val music = line.kind == TranscriptKind.MUSIC
                val shown = if (music) "♪ " + line.text else line.text
                val lit = if (music) (if (said > 0) shown.length else 0) else said.coerceAtMost(shown.length)
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = look.said)) { append(shown.substring(0, lit)) }
                        withStyle(SpanStyle(color = look.coming)) { append(shown.substring(lit)) }
                    },
                    fontSize = look.size,
                    lineHeight = look.height,
                    fontWeight = FontWeight.Bold,
                    fontStyle = if (music) FontStyle.Italic else FontStyle.Normal,
                )
            }
        }
    }
}

/** The surface of a transcript of an episode whose cover has the colour [tint]. */
internal fun transcriptBack(tint: Color): Color = lerp(tint, Color.Black, 0.25f)

/** The colour of the words that are still to come on the surface [back]. */
internal fun comingColour(back: Color): Color = if (back.luminance() > 0.1f) Color.Black.copy(alpha = 0.82f) else Color.White.copy(alpha = 0.42f)

/** The transcript of the playing episode in the place of its cover. A tap on a line plays from there. */
@Composable
internal fun EpisodeCaptions(transcript: Transcript, playing: Boolean, modifier: Modifier = Modifier) = TranscriptLines(
    transcript,
    rememberEpisodeClock(playing),
    TranscriptLook(25.sp, 37.sp, Color.White, Color.White.copy(alpha = 0.42f), stamps = false, PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 120.dp)),
    modifier.verticalFadingEdges(topFraction = 0.06f, bottomFraction = 0.18f),
) { SongPlayer.seekTo(InsertedAds.toFileMs(it)) }

/** How much of the episode stands between two times of a transcript. */
private const val STAMP_MS = 20_000L

/** The places of the [lines] above which their time stands: the first, and each one twenty seconds after the last of them. */
internal fun stampedLines(lines: List<TranscriptLine>): Set<Int> {
    val stamped = HashSet<Int>()
    var last = Long.MIN_VALUE
    lines.forEachIndexed { index, line ->
        if (last == Long.MIN_VALUE || line.startMs - last >= STAMP_MS) {
            stamped += index
            last = line.startMs
        }
    }
    return stamped
}

/** The page with the whole transcript of an episode, in the colour of its picture. */
@Composable
internal fun TranscriptScreen(navController: NavController, entry: NavBackStackEntry, episodeId: String) {
    val vm = episodePageModel(navController, entry)
    val context = LocalContext.current
    LaunchedEffect(episodeId) { vm.load(context, episodeId) }
    val episode by vm.episode.collectAsState()
    val extras by vm.extras.collectAsState()
    var menuOpen by remember { mutableStateOf(false) }
    val cover = episode?.showCover?.ifBlank { null } ?: episode?.cover.orEmpty()
    var tint by remember { mutableStateOf(Palette.known(cover) ?: Color(0xFF6B6B66)) }
    LaunchedEffect(cover) { if (cover.isNotBlank()) Palette().extractTintColor(context, cover) { tint = it } }
    val back by animateColorAsState(transcriptBack(tint), label = "transcript")
    val coming = comingColour(back)
    val isCurrent = episode?.song?.id == vm.currentSongId.value
    val playing = isCurrent && vm.currentSongPlayingState.value
    val clock = if (isCurrent) rememberEpisodeClock(playing) else null

    Column(Modifier.fillMaxSize().backgroundToEdge(back).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().insidePage().height(56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            MarkButton(ArtistGlyphs.Back, "Back", { navController.navigateUp() })
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                val show = episode?.showName.orEmpty()
                if (show.isNotBlank()) Text(Lang.name(show), color = Color.White, fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Lang.name(episode?.title.orEmpty()), color = Color.White, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (episode != null) MarkButton(ArtistGlyphs.Dots, "More options", { menuOpen = true }) else Spacer(Modifier.size(48.dp))
        }
        val transcript = extras?.transcript
        if (transcript != null) {
            TranscriptLines(
                transcript,
                clock,
                TranscriptLook(23.sp, 36.sp, Color.White, coming, stamps = true, PaddingValues(start = 24.dp + pageSide(), end = 24.dp + pageSide(), top = 12.dp, bottom = bottomChromeInset() + 80.dp)),
                Modifier.fillMaxSize().verticalFadingEdges(topFraction = 0.02f, bottomFraction = 0.2f),
            ) { vm.play(context, it) }
        }
    }
    val song = episode?.song
    if (menuOpen && song != null) SongOptionsSheet(song = song, navController = navController, context = context, onDismiss = { menuOpen = false })
}
