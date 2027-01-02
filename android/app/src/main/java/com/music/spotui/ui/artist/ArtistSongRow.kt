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

package com.music.spotui.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AddedMark
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.SongSwipeRow
import com.music.spotui.ui.components.offlineUnavailableContent
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroTextPrimary

/** The height of a row of a song. */
internal val SongRowHeight = 64.dp

/** From the end of the text to the touch area of the three dots, and from there to the edge of the page. */
private val TEXT_END = 20.8.dp

/**
 * A song on an artist's page. [place] is its number in the list, or null in a list without numbers,
 * and [line] what stands under its title: how often it was played, or who sings it.
 */
@Composable
internal fun ArtistSongRow(
    song: SongsModel,
    place: Int?,
    line: String,
    current: Boolean,
    playing: Boolean,
    unavailable: Boolean,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = SongRowHeight,
    end: Dp = 8.dp,
) {
    Box(modifier) {
        SongSwipeRow(onQueue) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = height)
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = RowPress,
                        role = Role.Button,
                        onLongClickLabel = Lang.t("More options"),
                        onLongClick = onMenu,
                        onClick = onPlay,
                    )
                    .padding(start = 16.dp, end = end),
            ) {
                NativePrefetch.row(song)
                if (place != null) {
                    Text(
                        "$place",
                        color = ZiroTextPrimary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        modifier = Modifier.widthIn(min = 30.4.dp).offlineUnavailableContent(unavailable),
                    )
                }
                CoverPicture(song.coverUri, 48.dp, Modifier.offlineUnavailableContent(unavailable))
                Column(Modifier.weight(1f).padding(start = 12.dp, top = 1.7.dp, end = TEXT_END - end).offlineUnavailableContent(unavailable)) {
                    BeatReactiveTrackTitle(
                        text = song.title,
                        songId = song.id,
                        subtitle = song.spotifyTrackId,
                        isCurrent = current,
                        isPlaying = playing,
                        color = ZiroTextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Normal,
                        lineHeight = 22.sp,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 0.9.dp)) {
                        if (song.explicit) ExplicitMark()
                        Text(line, color = PageGrey, fontSize = 13.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                AddedMark(song)
                MarkButton(ArtistGlyphs.Dots, "More options", onMenu, tint = PageGrey, scale = 0.9f, dim = 1f)
            }
        }
    }
}

/** The letter E in a small grey tile, before the line of a song with explicit words. */
@Composable
internal fun ExplicitMark() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.padding(end = 4.dp).size(14.dp).clip(RoundedCornerShape(2.dp)).background(PageGrey),
    ) { Text(Lang.name("E"), color = AppBackground, fontSize = 9.sp, lineHeight = 10.sp, fontWeight = FontWeight.Bold) }
}

/** How often a song was played, as the official app writes it: small numbers are not told. */
internal fun playsText(count: Long): String = if (count < 1000) Lang.name("< 1000") else fullCount(count)
