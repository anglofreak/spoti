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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.tightened
import com.music.spotui.vibes.Vibes

/** The part of a low window that the cover and the controls take beside the lyrics, and its least and most in dp. */
private const val SHARE = 0.36f
private const val MIN_DP = 270f
private const val MAX_DP = 360f

/** The room above the lines beside the cover, where they fade out. */
internal val BESIDE_TOP = 16.dp

private const val SHOW_MS = 260
private const val HIDE_MS = 320

/** The width in dp of the cover and the controls beside the lyrics in a window [windowDp] wide. */
internal fun besideWidth(windowDp: Float): Float = (windowDp * SHARE).coerceIn(MIN_DP, MAX_DP)

/**
 * The head and the foot of the full screen lyrics in a low window, such as a phone on its side: the cover, the
 * title and the artist with the controls below them, as high as the window, so that the lines have all of its
 * height beside them. While the controls are away ([controlsShown]) the cover takes their room.
 */
@Composable
internal fun SongBeside(
    state: StudioUiState,
    clock: LyricsClock,
    actions: StudioActions,
    controlsShown: Boolean,
    bottomButtons: Dp,
    onSettings: () -> Unit,
    showFooter: Boolean = true,
) {
    val font = LocalPageFont.current
    val colour = LocalPageColour.current
    val top = if (Vibes.hangsInPlayer()) 40.dp else 24.dp
    Column(
        Modifier.width(besideWidth(LocalConfiguration.current.screenWidthDp.toFloat()).dp).fillMaxHeight()
            .padding(start = studioGutter(state.config.margin, inline = false).coerceAtMost(25.dp), top = top),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            CoverArt(state.cover, 16.dp, 14.dp, Modifier.aspectRatio(1f, matchHeightConstraintsFirst = true))
        }
        Spacer(Modifier.height(12.dp))
        Text(
            Lang.name(state.title),
            style = TextStyle(
                fontFamily = font,
                fontWeight = FontWeight.Bold,
                fontSize = fixedSp(18f),
                lineHeight = fixedSp(21.5f),
                letterSpacing = tightened(fixedSp(-0.25f)),
                textAlign = TextAlign.Center,
            ),
            color = colour, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(
            Lang.name(state.artist),
            style = TextStyle(fontFamily = font, fontSize = fixedSp(13f), textAlign = TextAlign.Center),
            color = colour.copy(alpha = 0.65f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp),
        )
        if (showFooter) {
            AnimatedVisibility(
                visible = controlsShown,
                enter = fadeIn(tween(SHOW_MS)) + expandVertically(tween(SHOW_MS), Alignment.Top),
                exit = fadeOut(tween(HIDE_MS / 2)) + shrinkVertically(tween(HIDE_MS), Alignment.Top),
            ) {
                Footer(state, clock, actions, bottomButtons, onSettings, beside = true)
            }
            // Without the controls the title ends as far from the lower edge as the cover lies from the upper one.
            AnimatedVisibility(
                visible = !controlsShown,
                enter = expandVertically(tween(HIDE_MS)),
                exit = shrinkVertically(tween(SHOW_MS)),
            ) { Spacer(Modifier.height(24.dp + bottomButtons)) }
        } else {
            Spacer(Modifier.height(24.dp + bottomButtons))
        }
    }
}
