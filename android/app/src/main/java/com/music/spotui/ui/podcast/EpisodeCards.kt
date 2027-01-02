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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.podcast.npv.Chapter
import com.music.spotui.podcast.npv.CommentAccess
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.podcast.npv.Transcript
import com.music.spotui.podcast.npv.rememberEpisodeClock
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.CoverPicture
import com.music.spotui.ui.artist.FOLLOW_OUTLINE
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.OutlinedPill
import com.music.spotui.ui.components.EpisodeSaveButton
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.verticalFadingEdges
import com.music.spotui.ui.navigation.episodeRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.navigation.transcriptRoute
import com.music.spotui.ui.theme.ZiroRed

private val Subdued = Color(0xFFB3B3B3)
private val About = TextStyle(color = Subdued, fontSize = 13.sp, lineHeight = 19.5.sp)

/** How many chapters the card below the player lists. */
private const val CHAPTERS_ON_CARD = 3

/** What plays, as far as the cards below its player need it. [colour] is that of its cover and [back] the surface of a card. */
internal class EpisodeOnCards(val songId: Int, val cover: String, val playing: Boolean, val colour: () -> Color, val back: Color)

/**
 * The cards that Now Playing lists under the player for an episode, in the official app's order: comments, about the
 * podcast, chapters, the transcript and about the episode.
 */
@Composable
internal fun EpisodeCards(extras: EpisodeNow.Extras, now: EpisodeOnCards, navController: NavController) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val page = extras.comments
        if (PodcastExtras.showComments(context) && page != null && page.access != CommentAccess.HIDDEN) {
            CommentsCard(extras.episodeId, extras.title, extras.show?.name.orEmpty(), page, now.back)
        }
        extras.show?.let { AboutPodcastCard(it, now.back, navController) }
        if (extras.chapters.isNotEmpty()) ChaptersCard(extras, now, navController)
        extras.transcript?.takeIf { it.spoken.isNotEmpty() }?.let { ReadAlongCard(it, extras, now, navController) }
        if (extras.description.isNotBlank() || extras.title.isNotBlank()) AboutEpisodeCard(extras, now.back, navController)
    }
}

@Composable
private fun Card(back: Color, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp)).background(back).then(modifier),
    content = content,
)

@Composable
private fun AboutPodcastCard(show: ShowInfo, back: Color, navController: NavController) {
    val context = LocalContext.current
    fun open() = navController.navigate(showRoute(show.id, show.name))
    Card(back, Modifier.padding(16.dp)) {
        CardHead(Lang.t("About the podcast"))
        Row(Modifier.padding(top = 18.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = ::open),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverPicture(show.cover, 48.dp)
                Column(Modifier.padding(horizontal = 12.dp)) {
                    if (show.publisher.isNotBlank()) Text(Lang.name(show.publisher), color = Subdued, fontSize = 13.sp, lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Lang.name(show.name), color = Color.White, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            OutlinedPill(
                label = Lang.t(if (show.followed) "Following" else "Follow"),
                onClick = { EpisodeNow.follow(context, !show.followed) },
                description = Lang.format(if (show.followed) "Unfollow {}" else "Follow {}", show.name),
                outline = Color.White.copy(alpha = FOLLOW_OUTLINE),
            )
        }
        if (show.description.isNotBlank()) CutText(show.description, About, Color.White, lines = 3)
    }
}

@Composable
private fun ChaptersCard(extras: EpisodeNow.Extras, now: EpisodeOnCards, navController: NavController) {
    var all by remember { mutableStateOf(false) }
    var menuOf by remember { mutableStateOf<Chapter?>(null) }
    val current = rememberChapterNow(extras.chapters, isCurrent = true, now.playing)
    val first = current.coerceIn(0, (extras.chapters.size - CHAPTERS_ON_CARD).coerceAtLeast(0))
    Card(now.back, Modifier.padding(vertical = 16.dp)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            CardHead(Lang.t("Chapters"), if (extras.chapters.size > CHAPTERS_ON_CARD) Lang.t("Show all") else null) { all = true }
            ChapterSource(extras.chaptersFromDescription, Modifier.padding(top = 2.dp, bottom = 8.dp))
        }
        extras.chapters.drop(first).take(CHAPTERS_ON_CARD).forEachIndexed { index, chapter ->
            ChapterRow(chapter, now.songId, first + index == current, now.playing, onMenu = { menuOf = chapter }) { playChapter(chapter) }
        }
    }
    if (all) ChaptersSheet(extras, now, navController) { all = false }
    menuOf?.let { chapter -> ChapterMenu(chapter, extras.owner(now), navController, leadsToEpisode = true) { menuOf = null } }
}

/** The episode of these [EpisodeNow.Extras] as the menu of a chapter names it. */
private fun EpisodeNow.Extras.owner(now: EpisodeOnCards) = ChapterOwner(episodeId, title, now.cover, show?.id.orEmpty(), show?.name.orEmpty())

/** Moves the playing episode to the start of [chapter]. */
private fun playChapter(chapter: Chapter) {
    SongPlayer.seekTo(InsertedAds.toFileMs(chapter.startMs))
    if (!SongPlayer.isPlaying()) SongPlayer.play()
}

/** Every chapter of the playing episode; a tap plays from the start of one. */
@Composable
internal fun ChaptersSheet(extras: EpisodeNow.Extras, now: EpisodeOnCards, navController: NavController, onDismiss: () -> Unit) {
    var menuOf by remember { mutableStateOf<Chapter?>(null) }
    EpisodeSheetFrame(Lang.t("Chapters"), onDismiss) {
        val current = rememberChapterNow(extras.chapters, isCurrent = true, now.playing)
        ChapterList(extras.chapters, current, now.songId, now.playing, extras.chaptersFromDescription, onMenu = { menuOf = it }) {
            playChapter(it)
            onDismiss()
        }
    }
    menuOf?.let { chapter ->
        ChapterMenu(chapter, extras.owner(now), navController, leadsToEpisode = true, onLeave = onDismiss) { menuOf = null }
    }
}

/** The transcript at the place that plays. A tap anywhere opens all of it on a page of its own. */
@Composable
private fun ReadAlongCard(transcript: Transcript, extras: EpisodeNow.Extras, now: EpisodeOnCards, navController: NavController) {
    val context = LocalContext.current
    fun open() = navController.navigate(transcriptRoute(extras.episodeId))
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(12.dp))
            .drawBehind { drawRect(transcriptBack(now.colour())) }
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClickLabel = Lang.t("Episode transcript"), onClick = ::open),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(Lang.t("Read along"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f))
            RoundMark(MenuGlyphs.Share, "Share") { shareEpisode(extras.episodeId, extras.title, extras.show?.name.orEmpty(), now.cover) }
            RoundMark(PodcastGlyphs.Expand, "Expand", ::open)
        }
        val coming = comingColour(transcriptBack(now.colour()))
        TranscriptLines(
            transcript,
            rememberEpisodeClock(now.playing),
            TranscriptLook(22.sp, 36.sp, Color.White, coming, stamps = false, PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 90.dp)),
            Modifier.fillMaxWidth().height(274.dp).verticalFadingEdges(topFraction = 0.16f, bottomFraction = 0.24f),
            scrolls = false,
        ) { open() }
    }
}

/** A small mark in a dark round, within a card. */
@Composable
private fun RoundMark(icon: ImageVector, label: String, onClick: () -> Unit) = MarkButton(
    icon,
    label,
    onClick,
    modifier = Modifier.drawBehind { drawCircle(Color.Black.copy(alpha = 0.32f), 16.dp.toPx()) },
    size = 44.dp,
    iconSize = 16.dp,
)

@Composable
private fun AboutEpisodeCard(extras: EpisodeNow.Extras, back: Color, navController: NavController) {
    val context = LocalContext.current
    Card(back, Modifier.padding(16.dp)) {
        CardHead(Lang.t("About the episode"))
        Row(Modifier.padding(top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button) {
                    navController.navigate(episodeRoute(extras.episodeId, extras.title))
                },
            ) {
                if (extras.title.isNotBlank()) Text(Lang.name(extras.title), color = Color.White, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val day = episodeDay(extras.releaseIso)
                if (day.isNotBlank()) Text(day, color = Subdued, fontSize = 13.sp, lineHeight = 20.sp, maxLines = 1)
            }
            val song = remember(extras.episodeId, extras.title, extras.show) {
                Podcasts.songOf(SpotifyEpisodeDetails(id = extras.episodeId, name = extras.title, durationMs = extras.durationMs, showName = extras.show?.name.orEmpty()), fallbackCover = extras.show?.cover.orEmpty())
            }
            EpisodeSaveButton(song, size = 24.dp, touch = 48.dp, off = Subdued)
        }
        if (extras.description.isNotBlank()) CutText(extras.description, About, Color.White, lines = 3)
    }
}

/**
 * The labelled buttons above the title of an episode: whether it is [watched] (null without a video), its chapters,
 * and whether its transcript stands in the place of the cover ([readAlong], null without a transcript).
 */
@Composable
internal fun EpisodePills(
    extras: EpisodeNow.Extras,
    now: EpisodeOnCards,
    navController: NavController,
    readAlong: Boolean?,
    onReadAlong: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    watched: Boolean? = null,
    onWatch: (Boolean) -> Unit = {},
) {
    var chapters by remember { mutableStateOf(false) }
    if (extras.chapters.isEmpty() && readAlong == null && watched == null) return
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (watched != null) {
            EpisodePill(if (watched) PodcastGlyphs.Podcast else PodcastGlyphs.Video, Lang.t(if (watched) "Switch to audio" else "Switch to video"), { onWatch(!watched) })
        }
        if (extras.chapters.isNotEmpty()) EpisodePill(PodcastGlyphs.Chapters, Lang.t("Chapters"), { chapters = true })
        if (readAlong != null) {
            val on = ZiroRed
            EpisodePill(
                if (readAlong) PodcastGlyphs.SubtitlesOn else PodcastGlyphs.Subtitles,
                Lang.t("Read along"),
                { onReadAlong(!readAlong) },
                Modifier.semantics { selected = readAlong },
                tint = if (readAlong) on else Color.White,
            )
        }
    }
    if (chapters) ChaptersSheet(extras, now, navController) { chapters = false }
}
