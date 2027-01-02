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

package com.music.spotui.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The smallest that content is drawn to fit; what is still too high then scrolls. A button of 48 dp stays
 * just under 40 dp high with it, which a finger still meets.
 */
internal const val SMALLEST_FIT = 0.825f

/** A change of the size below this keeps the width that was used before. */
private const val SAME_SIZE = 0.004f

/**
 * Draws content that is higher than [height] a little smaller, so that all of it is seen, and leaves
 * everything else as it is. It is for places whose height the listener's choices fill to a different degree, such as
 * the controls of Now Playing in a low window with the lyrics line or a larger text size. The content is
 * laid out as wide as it needs to be to reach both sides again.
 */
@Composable
internal fun Modifier.drawnToFit(height: Dp): Modifier {
    var size by remember { mutableFloatStateOf(1f) }
    return layout { measurable, constraints ->
        val room = height.toPx()
        val width = constraints.maxWidth
        val content = measurable.measure(
            constraints.copy(minWidth = (constraints.minWidth / size).roundToInt(), maxWidth = (width / size).roundToInt()),
        )
        // Content that fills the room exactly can be a pixel higher than it after rounding.
        val fit = if (content.height <= room + 1f) 1f else (room / content.height).coerceIn(SMALLEST_FIT, 1f)
        if (abs(fit - size) > SAME_SIZE || fit == 1f) size = fit
        if (fit == 1f) {
            layout(content.width, content.height) { content.place(0, 0) }
        } else {
            layout((content.width * fit).roundToInt().coerceAtMost(width), (content.height * fit).roundToInt()) {
                content.placeWithLayer((width - (content.width * fit).roundToInt()) / 2, 0) {
                    scaleX = fit
                    scaleY = fit
                    transformOrigin = TransformOrigin(0f, 0f)
                }
            }
        }
    }
}
