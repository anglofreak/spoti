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

package com.music.spotui.replay.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.spotui.replay.compat.AsyncImage
import com.music.spotui.replay.compat.PAGE_GUTTER
import com.music.spotui.replay.compat.ROW_ART_PX
import com.music.spotui.replay.compat.ReplayIcons
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.compat.artworkAt
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.replay.stats.LostMemories
import com.music.spotui.replay.toSongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.DateText
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.SongMenu
import java.util.Locale

/** What there is to remember today; empty until it was read. Read again when months of the history are added or removed. */
@Composable
internal fun rememberLostMemories(): List<LostMemories.Memory> {
    val context = LocalContext.current
    val revision by ListeningStats.sourceRevision.collectAsState()
    return produceState(emptyList<LostMemories.Memory>(), revision) { value = LostMemories.find(context) }.value
}

/** The words also stand inside of lines elsewhere; here they are a title and begin with a capital letter. */
private val LostMemories.Memory.title: String
    get() = (if (years == 1) Lang.t("1 year ago") else Lang.format("{} years ago", years)).replaceFirstChar { it.titlecase(Locale.getDefault()) }

/** One year: its most played song with a button that plays them all; a tap opens the list. */
@Composable
internal fun MemoryRow(memory: LostMemories.Memory, dark: Boolean, onOpen: () -> Unit, onPlay: () -> Unit) {
    val song = memory.songs.first().song
    MemoryLine(
        song = song,
        title = memory.title,
        detail = Lang.name(song.title) + " · " + Lang.name(song.artist),
        ink = if (dark) Color.White else Color.Black,
        modifier = Modifier.clickable(onClick = onOpen).padding(start = PAGE_GUTTER + 4.dp, end = PAGE_GUTTER - 8.dp, top = 4.dp, bottom = 4.dp),
    ) { ink -> PlayButton(ink, onPlay) }
}

/** The songs of [memory], the ones that played most first, each with its number of plays. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemorySheet(memory: LostMemories.Memory, onPlay: (Song) -> Unit, onDismiss: () -> Unit) {
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        val ink = Color.White
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding()) {
            item(key = "head") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(start = PAGE_GUTTER + 4.dp, end = PAGE_GUTTER - 8.dp, bottom = 8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(memory.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.W800, color = ink)
                        Text(
                            DateText.of(memory.first, "MMMd") + " – " + DateText.of(memory.last, "yMMMd"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = ink.copy(alpha = 0.6f),
                        )
                    }
                    PlayButton(ink) { onPlay(memory.songs.first().song) }
                }
            }
            itemsIndexed(memory.songs, key = { index, one -> "$index-${one.song.videoId}" }) { _, one ->
                MemoryLine(
                    song = one.song,
                    title = Lang.name(one.song.title),
                    detail = Lang.name(one.song.artist),
                    ink = ink,
                    modifier = Modifier
                        .combinedClickable(onLongClick = { one.song.toSongsModel()?.let { SongMenu.open(it, one.song.artistId.orEmpty()) } }) { onPlay(one.song) }
                        .padding(horizontal = PAGE_GUTTER + 4.dp, vertical = 7.dp),
                ) { Text(one.plays.toString(), style = MaterialTheme.typography.labelMedium, color = it.copy(alpha = 0.6f)) }
            }
        }
    }
}

@Composable
private fun MemoryLine(song: Song, title: String, detail: String, ink: Color, modifier: Modifier, end: @Composable (Color) -> Unit) {
    Row(Modifier.fillMaxWidth().then(modifier), verticalAlignment = Alignment.CenterVertically) {
        val art = song.thumbnailUrl
        val shape = RoundedCornerShape(6.dp)
        if (art.isNullOrBlank()) InitialTile(song.title, 48.dp, shape)
        else AsyncImage(art.artworkAt(ROW_ART_PX), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(shape))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.W600, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = 0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        end(ink)
    }
}

@Composable
private fun PlayButton(ink: Color, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick), Alignment.Center) {
        Icon(ReplayIcons.Play, contentDescription = Lang.t("Play"), tint = ink, modifier = Modifier.size(28.dp))
    }
}
