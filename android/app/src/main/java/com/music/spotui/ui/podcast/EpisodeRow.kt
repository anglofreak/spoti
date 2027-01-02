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

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.podcast.DownloadMarkSize
import com.music.spotui.podcast.EpisodeDownloadButton
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.pressed
import com.music.spotui.ui.artist.rememberPress
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.EpisodeSaveButton
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SongSwipeRow
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** What the parts of an episode's row do. */
internal class EpisodeRowActions(
    val open: (EpisodeInfo) -> Unit,
    val play: (EpisodeInfo) -> Unit,
    val queue: (EpisodeInfo) -> Unit,
    val menu: (EpisodeInfo) -> Unit,
    /** Marks the episode as played, on the page "New Episodes"; its check takes the place of Share there. */
    val played: ((EpisodeInfo) -> Unit)? = null,
)

/**
 * An episode in a list, as the official app shows it: picture and title, two lines of the description, date and
 * length, and its buttons at the end below them. As on a song's row, a swipe to the right adds it to the queue and
 * a long press opens its menu. With [showName] the row names the show, for a list with episodes of several.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EpisodeRow(
    episode: EpisodeInfo,
    entry: PodcastProgress.Entry?,
    isDownloaded: Boolean,
    isNew: Boolean,
    isCurrent: Boolean,
    isPlaying: Boolean,
    actions: EpisodeRowActions,
    showName: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val started = entry != null && !entry.played && entry.positionMs > 0
    SongSwipeRow({ actions.queue(episode) }) {
        Column(modifier.fillMaxWidth().combinedClickable(onLongClick = { actions.menu(episode) }, onClick = { actions.open(episode) })) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    EpisodePicture(episode, small = actions.played != null)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        BeatReactiveTrackTitle(
                            text = episode.title,
                            songId = episode.song.id,
                            subtitle = null,
                            isCurrent = isCurrent,
                            isPlaying = isPlaying,
                            color = ZiroTextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                        )
                        if (showName && episode.showName.isNotBlank()) {
                            Text(Lang.name(episode.showName), color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                val about = episode.description.oneLine()
                if (about.isNotEmpty()) {
                    Text(
                        Lang.name(about),
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                Row(Modifier.padding(top = 5.dp).heightIn(min = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isNew) NewBadge(Lang.t("New"))
                    if (episode.explicit) ExplicitMark()
                    Text(
                        episodeMeta(episode, entry),
                        color = ZiroTextPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (entry?.played == true) FinishedMark()
                    if (started) HeardBar(entry?.fraction ?: 0f, Modifier.width(88.dp))
                }
            }
            Row(Modifier.fillMaxWidth().padding(end = 9.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                MarkButton(ArtistGlyphs.Dots, "More options", { actions.menu(episode) }, tint = ZiroTextSecondary)
                actions.played?.let { played -> MarkButton(ArtistGlyphs.Check, "Mark as played", { played(episode) }, tint = ZiroTextSecondary) }
                    ?: MarkButton(MenuGlyphs.Share, "Share", { shareEpisode(episode) }, tint = ZiroTextSecondary)
                EpisodeDownloadButton(episode.song, isDownloaded, size = DownloadMarkSize, touch = 48.dp)
                EpisodeSaveButton(episode.song, size = 22.dp, touch = 48.dp, off = ZiroTextSecondary)
                RowPlayButton(isCurrent && isPlaying, episode.playable) { actions.play(episode) }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = ZiroTextPrimary.copy(alpha = 0.16f))
        }
    }
}

/** The round play button at the end of an episode's row. */
@Composable
private fun RowPlayButton(playing: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    val label = Lang.t(if (playing) "Pause" else "Play")
    Box(
        Modifier
            .size(48.dp)
            .semantics { contentDescription = label }
            .clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .pressed(press, 0.95f, 0.8f),
        contentAlignment = Alignment.Center,
    ) { PlayMark(starting = false, playing = playing, enabled = enabled) }
}

/** The picture of an episode in its row: that of its video in its own shape, else the square cover, and with [small] always that. */
@Composable
private fun EpisodePicture(episode: EpisodeInfo, small: Boolean) {
    val wide = episode.thumb.isNotBlank() && !small
    val height = if (small) 48.dp else 64.dp
    ResilientArtworkImage(
        url = if (wide) episode.thumb else episode.cover,
        modifier = Modifier.size(if (wide) 114.dp else height, height).clip(LookUi.round(4f)),
        highRes = false,
        compact = true,
        contentDescription = "",
    )
}

/** How much of an episode was heard. */
@Composable
internal fun HeardBar(part: Float, modifier: Modifier = Modifier) = Box(modifier.height(4.dp).clip(RoundedCornerShape(2.dp)).background(ZiroTextPrimary.copy(alpha = 0.2f))) {
    Box(Modifier.fillMaxHeight().fillMaxWidth(part.coerceIn(0.03f, 1f)).background(ZiroRed))
}

/** The round check after the facts of an episode that was heard to its end. The words beside it say the same. */
@Composable
internal fun FinishedMark(modifier: Modifier = Modifier) = Box(modifier.size(12.dp).clip(CircleShape).background(ZiroRed), contentAlignment = Alignment.Center) {
    Icon(ArtistGlyphs.CheckSmall, contentDescription = null, tint = onAccent(), modifier = Modifier.size(7.dp))
}

/** The mark of an episode with explicit content. */
@Composable
internal fun ExplicitMark() = Text(
    "E",
    color = Color.Black,
    fontSize = 9.sp,
    lineHeight = 13.sp,
    fontWeight = FontWeight.Bold,
    modifier = Modifier.clip(RoundedCornerShape(2.dp)).background(ZiroTextSecondary).padding(horizontal = 4.dp),
)

/** A small label in the accent for episodes released since the last visit. */
@Composable
internal fun NewBadge(label: String) = Text(
    label,
    color = onAccent(),
    fontSize = 10.5.sp,
    lineHeight = 14.sp,
    fontWeight = FontWeight.Bold,
    maxLines = 1,
    modifier = Modifier.clip(RoundedCornerShape(50)).background(ZiroRed).padding(horizontal = 7.dp, vertical = 1.dp),
)
