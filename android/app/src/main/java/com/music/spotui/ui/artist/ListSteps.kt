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

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long rows fade, and how long the others take to their new places. */
private const val FADE_MS = 120
private const val MOVE_MS = 250

/** Starts slowly, is fastest in the middle and ends slowly. */
private val RowCurve = Easing { part -> ((1 - cos(PI * part)) / 2).toFloat() }

/**
 * Changes a list in steps, as after a tap on "See more" or on a chip: the rows that go fade out, then
 * the others move, and then the new ones fade in. At all other times, such as when another tab opens
 * or parts of the page arrive later, everything takes its place at once.
 */
internal class ListSteps(private val scope: CoroutineScope) {
    var running by mutableStateOf(false)
        private set

    /** Makes the [change]. The list only animates parts that it knew with their animations before, so those come a frame earlier. */
    fun begin(change: () -> Unit) {
        running = true
        scope.launch {
            repeat(2) { withFrameNanos { } }
            change()
        }
    }

    fun end() {
        running = false
    }
}

internal val LocalListSteps = compositionLocalOf<ListSteps?> { null }

/** The steps of a list that shows what [states] say. They end after the last movement. */
@Composable
internal fun rememberListSteps(vararg states: Any?): ListSteps {
    val scope = rememberCoroutineScope()
    val steps = remember { ListSteps(scope) }
    LaunchedEffect(steps.running, *states) {
        if (!steps.running) return@LaunchedEffect
        delay(2L * FADE_MS + MOVE_MS)
        steps.end()
    }
    return steps
}

/**
 * Rows that come fade in, those that go fade out, and the others move to their new places: one after
 * the other on a page with [ListSteps], and at the same time in a list without them.
 */
@Composable
internal fun LazyItemScope.RowMotion(content: @Composable () -> Unit) {
    val steps = LocalListSteps.current
    val motion = when {
        steps == null -> Modifier.animateItem(tween(FADE_MS, easing = RowCurve), tween(MOVE_MS, easing = RowCurve), tween(FADE_MS, easing = RowCurve))
        steps.running -> Modifier.animateItem(
            fadeInSpec = tween(FADE_MS, FADE_MS + MOVE_MS, RowCurve),
            placementSpec = tween(MOVE_MS, FADE_MS, RowCurve),
            fadeOutSpec = tween(FADE_MS, easing = RowCurve),
        )
        else -> Modifier
    }
    Box(motion) { content() }
}

/** A section around a list that changes in steps: it moves along with the rows. */
@Composable
internal fun LazyItemScope.SectionMotion(content: @Composable () -> Unit) {
    val inSteps = LocalListSteps.current?.running == true
    Column(if (inSteps) Modifier.animateItem(fadeInSpec = null, placementSpec = tween(MOVE_MS, FADE_MS, RowCurve), fadeOutSpec = null) else Modifier) { content() }
}

/**
 * Draws [content] for [value]. After a change the former one fades out, and the new one fades in when
 * the rows around it have moved. The part stays the same one all the time, so a screen reader keeps
 * its place on it.
 */
@Composable
internal fun <T> Exchanged(value: T, content: @Composable (T) -> Unit) {
    var shown by remember { mutableStateOf(value) }
    val light = remember { Animatable(1f) }
    LaunchedEffect(value) {
        if (shown != value) {
            light.animateTo(0f, tween(FADE_MS, easing = RowCurve))
            shown = value
            light.animateTo(1f, tween(FADE_MS, MOVE_MS, RowCurve))
        } else {
            light.animateTo(1f, tween(FADE_MS, easing = RowCurve))
        }
    }
    Box(Modifier.graphicsLayer { alpha = light.value }) { content(shown) }
}

/**
 * While [on], a row takes only the upper part of its height and runs out into the page. The height
 * changes at once and the picture as in [Exchanged].
 */
@Composable
internal fun Fading(on: Boolean, content: @Composable () -> Unit) {
    Box(
        Modifier.layout { row, room ->
            // The row keeps its own height, which grows with the size of the text.
            val whole = row.measure(room)
            layout(whole.width, if (on) (whole.height * SHOWN_PART).roundToInt() else whole.height) { whole.place(0, 0) }
        },
    ) {
        Exchanged(on) { cut -> Box(if (cut) Modifier.runningOut() else Modifier) { content() } }
    }
}

/** Fades from a little below full light at the top to nothing where the shown part ends. */
private fun Modifier.runningOut(): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(
            Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent), endY = size.height * SHOWN_PART),
            blendMode = BlendMode.DstIn,
        )
    }

/** How much of the last row shows before "See more". */
private const val SHOWN_PART = 0.75f
