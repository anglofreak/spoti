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

package com.music.spotui.vibes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.music.spotui.lyrics.studio.StudioPrefs
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.accentOnDark
import com.music.spotui.ui.components.songLight
import com.music.spotui.ui.theme.ZiroAccent
import com.music.spotui.ui.theme.ZiroRed

/**
 * The colour the listener gives one part of the player: the song title, the lyrics under the cover,
 * the buttons, and the title and controls of the full screen lyrics. A choice is one number. Opaque
 * colours are negative as Android writes them, so the few numbers from zero on stand for the part's
 * own colour and for colours that follow the song or the theme.
 */
internal object PartColour {
    /** The colour the part has without a choice. */
    const val OWN = 0

    /** The colour of the cover, light enough for the player's dark page. */
    const val COVER = 1

    /** The accent colour of the theme. */
    const val ACCENT = 2

    /** The highlight colour of the theme. */
    const val HIGHLIGHT = 3

    /** All values a choice can have. */
    val RANGE = 0xFF000000.toInt()..HIGHLIGHT

    /** The ready colours, the same ones the words of the lyrics can have, with their names. */
    val READY: List<Pair<String, Int>> = StudioPrefs.HIGHLIGHT_NAMES.zip(StudioPrefs.HIGHLIGHT_COLORS.toList()).drop(StudioPrefs.HIGHLIGHT_COVER + 1)

    /** True for a colour the listener made in the picker. */
    fun picked(choice: Int): Boolean = choice < OWN && READY.none { it.second == choice }

    /** The colour to draw for [choice]; [cover] is asked only when the choice follows the song. */
    fun resolve(choice: Int, accent: Color, highlight: Color, own: Color = Color.White, cover: () -> Color?): Color = when {
        choice < OWN -> Color(choice)
        choice == COVER -> cover()?.let { accentOnDark(songLight(it)) } ?: own
        choice == ACCENT -> accent
        choice == HIGHLIGHT -> highlight
        else -> own
    }

    /** Black or white, whichever is seen better on [colour]. */
    fun on(colour: Color): Color = if (VibeField.luminance(colour.toArgb()) > 0.55f) Color.Black else Color.White
}

/** The colour of a part of the player for the listener's [choice], white without one. */
@Composable
internal fun partColour(choice: Int, cover: () -> Color?): Color =
    PartColour.resolve(choice, accentOnDark(ZiroAccent), accentOnDark(ZiroRed), cover = cover)

/**
 * The colours for one part of the player as round tiles, ending in one that opens the colour
 * picker. [own] names the colour the part has without a choice. [onTry] is called while a finger
 * moves on the picker, and with null when the panel closes before it lifts; [onPick] runs once the
 * listener has chosen.
 */
@Composable
internal fun PartColourRow(
    choice: Int,
    cover: Color?,
    onTry: (Int?) -> Unit,
    onPick: (Int) -> Unit,
    own: String = "White",
    fill: Color = Kit.Raised,
    /** What the field for the colour's code needs from its window; the editor's makes room for the keyboard. */
    typing: Modifier = Modifier.roomForKeyboard(),
) {
    val picked = PartColour.picked(choice)
    var open by remember { mutableStateOf(picked) }
    var asked by remember { mutableIntStateOf(0) }
    val leave by rememberUpdatedState(onTry)
    DisposableEffect(Unit) { onDispose { leave(null) } }
    val follows = listOf(own to PartColour.OWN, "Cover color" to PartColour.COVER, "Accent" to PartColour.ACCENT, "Highlight" to PartColour.HIGHLIGHT)
    // The last tile has no colour of its own.
    val tiles: List<Pair<String, Int>?> = follows + PartColour.READY + null
    val chosen = if (picked) tiles.lastIndex else tiles.indexOfFirst { it?.second == choice }
    ChoiceRow(tiles, initial = chosen.coerceAtLeast(0)) { tile ->
        if (tile == null) {
            ChoiceTile(Lang.t(if (picked) "Yours" else "Pick"), picked, onClick = {
                open = true
                asked++
            }, width = SIDE, height = SIDE, circle = true, fill = fill) {
                Canvas(Modifier.fillMaxSize()) { drawColourWheel() }
            }
        } else {
            val (name, value) = tile
            ChoiceTile(Lang.t(name), value == choice, onClick = {
                open = false
                if (value != choice) onPick(value)
            }, width = SIDE, height = SIDE, circle = true, fill = fill) {
                val colour = partColour(value) { cover }
                Box(Modifier.fillMaxSize().then(if (value == PartColour.COVER) Modifier.background(coverSwatch(colour)) else Modifier.background(colour)))
            }
        }
    }
    if (open || picked) {
        val place = remember { BringIntoViewRequester() }
        // The picker opens below the tiles, which is often under the edge of the panel.
        LaunchedEffect(asked) {
            if (asked == 0) return@LaunchedEffect
            withFrameNanos { }
            place.bringIntoView()
        }
        Box(Modifier.bringIntoViewRequester(place)) {
            ColourPicker(partColour(choice) { cover }.toArgb(), key = 0, onMove = { onTry(it) }, onPick = onPick, typing = typing)
        }
    }
}

/** The song's colour going around in lighter and darker steps, so its tile differs from a fixed colour. */
private fun coverSwatch(colour: Color): Brush {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(colour.toArgb(), hsv)
    val deep = Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], hsv[2] * 0.55f)))
    return Brush.sweepGradient(listOf(colour, deep, colour, deep, colour))
}

private val SIDE = 56.dp
