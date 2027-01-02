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

package com.music.spotui.lyrics.studio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.share.ShareMode
import com.music.spotui.share.ShareSheet
import com.music.spotui.share.ShareTarget
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.rememberCopyLabel
import com.music.spotui.ui.window.DialogNavigationButtonsOver
import kotlinx.coroutines.delay

/** Most lines a shared quote can hold, like a lyric card. */
private const val MAX_SHARED_LINES = 5

/** How long the copy button reads "Copied!" before the sheet closes. */
private const val COPIED_BEFORE_CLOSE_MS = 700L

/**
 * Actions for one lyric line, opened by a long press: play from the line, copy it, open the share
 * sheet on Lyrics with the chosen lines, or open the song's meaning sheet with the chosen lines.
 * Up to [MAX_SHARED_LINES] following lines can be added.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LineMenu(line: StudioLine, state: StudioUiState, highlight: Color, actions: StudioActions, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val font = LocalStudioFont.current
    val lineFont = LocalLyricLineFont.current
    val sung = remember(state.lines) { state.lines.filterNot { it.isGap } }
    val start = remember(sung, line) { sung.indexOfFirst { it === line }.coerceAtLeast(0) }
    var count by remember(line) { mutableIntStateOf(1) }
    val available = (sung.size - start).coerceIn(1, MAX_SHARED_LINES)
    val quote = remember(sung, start, count) {
        sung.subList(start, (start + count).coerceAtMost(sung.size)).joinToString("\n") { it.text }.ifEmpty { line.text }
    }
    val synced = sung.any { it.timeMs > 0 }
    val copyLabel = rememberCopyLabel("Copy")
    // Copying closes the sheet once its button has said so.
    LaunchedEffect(copyLabel.copies) {
        if (copyLabel.copies == 0) return@LaunchedEffect
        delay(COPIED_BEFORE_CLOSE_MS)
        onDismiss()
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        containerColor = Color(0xFF1F1F1F),
        scrimColor = Color.Black.copy(alpha = 0.45f),
    ) {
        DialogNavigationButtonsOver(Color(0xFF1F1F1F))
        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp).padding(bottom = 18.dp).navigationBarsPadding()) {
            Text(
                Lang.name(quote),
                style = TextStyle(fontFamily = lineFont, fontWeight = FontWeight.Bold, fontSize = fixedSp(20f), lineHeight = fixedSp(25f)),
                color = Color.White, maxLines = 6, overflow = TextOverflow.Ellipsis,
            )
            Text(
                Lang.name(listOf(state.title, state.artist).filter { it.isNotBlank() }.joinToString(" · ")),
                style = TextStyle(fontFamily = font, fontSize = fixedSp(13f)),
                color = Color.White.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (available > 1) {
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Lines",
                        style = TextStyle(fontFamily = font, fontSize = fixedSp(14f), fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                    )
                    Stepper("Fewer lines", "−", enabled = count > 1) { count-- }
                    Text(
                        "$count",
                        style = TextStyle(fontFamily = font, fontSize = fixedSp(15f), fontWeight = FontWeight.Bold),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 14.dp),
                    )
                    Stepper("More lines", "+", enabled = count < available) { count++ }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (synced && line.timeMs > 0) {
                    MenuPill("Play from here", highlight) {
                        actions.seek(line.timeMs)
                        onDismiss()
                    }
                }
                MenuPill(copyLabel.text, null) {
                    copyLyrics(context, quote)
                    copyLabel.confirm()
                }
                MenuPill(Lang.t("Share"), null) {
                    val accent = if (state.config.highlight == StudioPrefs.HIGHLIGHT_WHITE) state.accent ?: Color.White else highlight
                    val link = state.trackId.takeIf { it.isNotBlank() }?.let { "https://open.spotify.com/track/$it" }
                    val end = (start + count - 1).coerceAtMost((sung.size - 1).coerceAtLeast(0))
                    ShareSheet.open(
                        ShareTarget(
                            kind = ShareTarget.KIND_SONG,
                            title = state.title,
                            subtitle = state.artist,
                            link = link,
                            plainText = Lang.format("Listening to {} by {}", state.title, state.artist),
                            trackId = state.trackId,
                            song = playingSong(state.trackId),
                            initialMode = ShareMode.LYRICS,
                            initialLines = state.lines,
                            initialSelectedRange = start..end,
                            initialPositionMs = line.timeMs,
                            initialCover = state.cover?.asAndroidBitmap(),
                            initialBlurred = state.blurred?.asAndroidBitmap(),
                            initialAccent = accent.toArgb(),
                        ),
                    )
                    onDismiss()
                }
                if (state.title.isNotBlank()) {
                    // Opens the Genius meaning sheet hosted by Now Playing, with the chosen lines to explain.
                    MenuPill("What it means", null) {
                        onDismiss()
                        com.music.spotui.meaning.SongMeanings.open(
                            state.title, state.artist, state.trackId, "", state.durationMs, quote,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Stepper(description: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = TextStyle(fontFamily = LocalStudioFont.current, fontSize = fixedSp(18f), fontWeight = FontWeight.Bold),
        color = Color.White.copy(alpha = if (enabled) 1f else 0.3f),
        modifier = Modifier.size(36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.1f))
            .clickable(enabled = enabled, onClickLabel = description, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(top = 5.dp),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

@Composable
private fun MenuPill(label: String, accent: Color?, onClick: () -> Unit) {
    val background = accent ?: Color.White.copy(alpha = 0.1f)
    val ink = if (accent == null) Color.White else if (accent.luminance() > 0.5f) Color(0xFF1A1420) else Color.White
    Text(
        label,
        style = TextStyle(fontFamily = LocalStudioFont.current, fontSize = fixedSp(14f), fontWeight = FontWeight.Bold),
        color = ink,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(background).clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
    )
}

/** The song that plays, when it is [trackId]; a video of its lyrics finds its sound with it. */
private fun playingSong(trackId: String): SongsModel? {
    val state = SongPlayer.currentState() ?: return null
    return state.queue.value.firstOrNull { it.id == state.songId.value }?.takeIf { it.spotifyTrackId == trackId }
}

private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue

/** Puts lyric text on the clipboard. */
internal fun copyLyrics(context: Context, text: String) {
    runCatching {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Lyrics", text))
    }
}
