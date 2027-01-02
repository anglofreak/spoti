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
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.theme.AppBackground
import kotlinx.coroutines.launch

/** How long a control takes to answer a finger, and to come back. */
internal const val PRESS_MS = 100

/**
 * From 0, at rest, to 1 while a finger is on the control of [source]. A short tap goes the whole
 * way there and back as well, although the finger has left the control before.
 */
@Composable
internal fun rememberPress(source: InteractionSource): State<Float> {
    val press = remember(source) { Animatable(0f) }
    LaunchedEffect(source) { press.follow(source) }
    return press.asState()
}

/** Goes to 1 and back to 0 with each touch, one after the other, so that no touch is too short to be seen. */
private suspend fun Animatable<Float, AnimationVector1D>.follow(source: InteractionSource) {
    source.interactions.collect { interaction ->
        when (interaction) {
            is PressInteraction.Press -> animateTo(1f, tween(PRESS_MS))
            is PressInteraction.Release, is PressInteraction.Cancel -> animateTo(0f, tween(PRESS_MS))
        }
    }
}

/** Has a screen reader read a bar that lies over a page before the page itself. */
internal fun Modifier.readFirst(): Modifier = semantics {
    isTraversalGroup = true
    traversalIndex = -1f
}

/** Keeps the taps on a bar from the rows that pass under it, which could be opened through it otherwise, while it is [solid]. */
@Composable
internal fun Modifier.keepsTaps(solid: () -> Boolean): Modifier {
    val asked by rememberUpdatedState(solid)
    val keeps by remember { derivedStateOf { asked() } }
    return if (keeps) pointerInput(Unit) { detectTapGestures { } } else this
}

/** Shrinks to [scale] and dims to [alpha] while [press] is 1. */
internal fun Modifier.pressed(press: State<Float>, scale: Float = 1f, alpha: Float = 1f): Modifier = graphicsLayer {
    val part = press.value
    val size = 1f + (scale - 1f) * part
    scaleX = size
    scaleY = size
    this.alpha = 1f + (alpha - 1f) * part
}

/** A tap that makes the control a little smaller while the finger is on it, as the buttons of the official app do, and shows no area around it. */
@Composable
internal fun Modifier.shrinkingTap(
    scale: Float = 0.9f,
    enabled: Boolean = true,
    role: Role = Role.Button,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    return pressed(rememberPress(source), scale, 0.7f).clickable(source, indication = null, enabled = enabled, role = role, onClick = onClick)
}

/**
 * What a row of a list shows while a finger is on it: a rounded area a little inside the row that
 * is darker than the page. It costs nothing until the row is touched.
 */
internal object RowPress : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource) { darken(4.dp.toPx(), it) }

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = -1
}

/** The same for the tall rows of releases, whose dark area fills the whole row. */
internal object WideRowPress : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource) { darken(0f, it) }

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = -2
}

/** What a filled control shows while a finger is on it: a thin veil in the colour of its text, [front], up to [strength]. */
internal data class VeilPress(private val front: Color, private val strength: Float = 0.12f) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        PressNode(interactionSource) { drawRect(front, alpha = strength * it) }
}

/** Darkens the area [inset] inside a row; it has round corners unless it fills the row. */
private fun DrawScope.darken(inset: Float, part: Float) {
    val strength = if (AppBackground.luminance() > 0.4f) LIGHT_PAGE else 1f
    drawRoundRect(
        color = Color.Black.copy(alpha = strength * part),
        topLeft = Offset(inset, inset),
        size = Size(size.width - 2 * inset, size.height - 2 * inset),
        cornerRadius = CornerRadius(if (inset > 0f) 6.dp.toPx() else 0f),
    )
}

/** How strongly a light page is darkened. */
private const val LIGHT_PAGE = 0.08f

/** Draws [below] under the control with how far the press of [source] has come, from 0 to 1. */
private class PressNode(private val source: InteractionSource, private val below: DrawScope.(Float) -> Unit) : Modifier.Node(), DrawModifierNode {
    private val shown = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            // A row that is used again for another song begins at rest.
            shown.snapTo(0f)
            shown.follow(source)
        }
    }

    override fun ContentDrawScope.draw() {
        val part = shown.value
        if (part > 0f) below(part)
        drawContent()
    }
}
