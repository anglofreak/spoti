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

package com.music.spotui.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.play.Reason
import com.music.spotui.play.ReasonLine
import com.music.spotui.play.WhySong
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel

/** The reasons of [song] in the queue that plays; the menu of a song has the row "Why this song?" when there are any. */
@Composable
internal fun rememberReasons(song: SongsModel?): List<Reason> = remember(song?.id) { WhySong.of(CurrentSongState.shared, song) }

/** Why the app put [song] into the queue, in one or two lines. A tap on one opens the song's album, the artist or the list that it names. */
@Composable
internal fun WhySongSheet(song: SongsModel, reasons: List<Reason>, navController: NavController, player: PlayerViewModel, onDismiss: () -> Unit) {
    val lines by produceState<List<ReasonLine>?>(null, reasons) { value = WhySong.inWords(reasons, song) }
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = { MenuSheetHeader(cover = song.coverUri, title = Lang.name(song.title), subtitle = Lang.t("Why this song?")) },
    ) {
        val shown = lines
        if (shown == null) {
            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = ZiroRed, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
            }
        } else {
            for (line in shown) {
                val open = opening(line, navController, player)
                ReasonRow(line, open?.let { { onDismiss(); it() } })
            }
        }
    }
}

/** What a tap on [line] opens, or null when it names nothing with a page. */
private fun opening(line: ReasonLine, navController: NavController, player: PlayerViewModel): (() -> Unit)? {
    val (kind, id) = line.uri.removePrefix("spotify:").split(':').takeIf { it.size == 2 && it[1].isNotBlank() } ?: return null
    fun go(route: String): () -> Unit = { navController.navigate(route) }
    return when (kind) {
        "track" -> if (line.rule == Reason.OFTEN) {
            { player.mainArtist(id, line.name) { name, artist -> navController.navigate(artistRoute(name, artist)) } }
        } else {
            { player.goToAlbum(id) { navController.navigate(it) } }
        }
        "artist" -> go(artistRoute(line.name, id))
        "playlist" -> go(playlistRoute(id, line.name))
        "collection" -> go(Routes.Liked.route)
        else -> null
    }
}

@Composable
private fun ReasonRow(line: ReasonLine, onClick: (() -> Unit)?) {
    val press = if (onClick == null) Modifier else Modifier.clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button, onClick = onClick)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).then(press).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(iconOf(line.rule), contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        val text = buildAnnotatedString {
            append(line.text)
            val at = if (onClick == null) -1 else line.text.indexOf(line.name)
            if (at >= 0) addStyle(SpanStyle(fontWeight = FontWeight.Bold), at, at + line.name.length)
        }
        Text(text, color = ZiroTextPrimary, fontSize = 16.sp, modifier = Modifier.weight(1f))
    }
}

private fun iconOf(rule: String): ImageVector = when (rule) {
    Reason.OFTEN -> MenuGlyphs.Artist
    Reason.LIKE -> MenuGlyphs.Alike
    Reason.IN -> MenuGlyphs.Lines
    Reason.AWAY -> MenuGlyphs.Timer
    Reason.SAYS -> MenuGlyphs.Info
    else -> MenuGlyphs.Radio
}
