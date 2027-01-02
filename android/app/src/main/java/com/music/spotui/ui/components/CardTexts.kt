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

import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

/** One text of a card: its [size] and the height of its lines in sp, of which it takes [atMost]. */
internal class CardText(
    val text: String,
    val size: Float,
    val lineHeight: Float = 24f,
    val atMost: Int = 2,
    val weight: FontWeight = FontWeight.Normal,
)

/**
 * The height that the texts of the tallest card of a shelf take, for cards with [width] for them. A
 * sideways list is only as tall as the cards in view, so without this height kept free in every card
 * the page below moves up and down whenever a card with one line more or less comes in.
 */
@Composable
internal fun <T> tallestText(cards: List<T>, width: Dp, texts: (T) -> List<CardText>): Dp {
    val density = LocalDensity.current
    val style = LocalTextStyle.current
    val fonts = LocalFontFamilyResolver.current
    return remember(cards, width, density, style) {
        with(density) {
            val paint = TextPaint()
            val room = width.toPx()
            fun height(line: CardText): Int {
                paint.textSize = line.size.sp.toPx()
                paint.typeface = fonts.resolve(style.fontFamily, line.weight).value as? Typeface
                paint.letterSpacing = if (style.letterSpacing.isSp) style.letterSpacing.value / line.size else 0f
                // A text that only just fits counts as one that does not, because the page sets it more exactly.
                val fits = '\n' !in line.text && paint.measureText(line.text) * 1.03f <= room
                // Compose keeps the proportion of both where Android enlarges small letters more than large ones.
                return ceil(paint.textSize * line.lineHeight / line.size).toInt() * if (fits) 1 else line.atMost
            }
            (cards.maxOfOrNull { card -> texts(card).sumOf(::height) } ?: 0).toDp()
        }
    }
}
