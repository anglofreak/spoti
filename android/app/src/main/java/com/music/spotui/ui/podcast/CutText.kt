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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import com.music.spotui.stream.Lang

/**
 * A long [text], of which [lines] are shown until a tap opens it. While it is cut, "see more" stands at the end of its
 * last line in the colour [bright]; another tap closes it again.
 */
@Composable
internal fun CutText(text: AnnotatedString, style: TextStyle, bright: Color, lines: Int, open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val more = Lang.t("see more")
    val measurer = rememberTextMeasurer()
    val whole = LocalTextStyle.current.merge(style)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        var cutAt by remember(text, maxWidth, lines) { mutableIntStateOf(WHOLE) }
        val cut = !open && cutAt != WHOLE
        val shown = if (!cut) text else buildAnnotatedString {
            append(text.subSequence(0, cutAt))
            append("… ")
            withStyle(SpanStyle(color = bright, fontWeight = FontWeight.Bold)) { append(more) }
        }
        Text(
            shown,
            style = whole,
            maxLines = if (open) Int.MAX_VALUE else lines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = {
                if (!open && cutAt == WHOLE && it.hasVisualOverflow) {
                    val end = measurer.measure("… $more", whole.copy(fontWeight = FontWeight.Bold)).size.width
                    cutAt = cutBefore(it, end)
                }
            },
            modifier = Modifier.fillMaxWidth().clickable(enabled = cut || open, interactionSource = null, indication = null) { onToggle() },
        )
    }
}

/** [CutText] for a text without links that remembers by itself whether it is open. */
@Composable
internal fun CutText(text: String, style: TextStyle, bright: Color, lines: Int, modifier: Modifier = Modifier) {
    var open by remember(text) { mutableStateOf(false) }
    CutText(remember(text) { AnnotatedString(text) }, style, bright, lines, open, { open = !open }, modifier)
}

/** The text is not cut. */
private const val WHOLE = -1

/** The place in the text of [layout] after which [width] pixels are free in its last line, at the end of a word. */
private fun cutBefore(layout: TextLayoutResult, width: Int): Int {
    val line = layout.lineCount - 1
    val middle = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
    val first = layout.getLineStart(line)
    val leftToRight = layout.getParagraphDirection(first) == ResolvedTextDirection.Ltr
    val room = layout.size.width - width
    val used = if (leftToRight) layout.getLineRight(line) else layout.size.width - layout.getLineLeft(line)
    val end = if (used <= room) layout.getLineEnd(line, visibleEnd = true)
    else layout.getOffsetForPosition(Offset(if (leftToRight) room.toFloat() else width.toFloat(), middle))
    return layout.layoutInput.text.text.substring(0, end.coerceAtLeast(first)).trimEnd().length
}
