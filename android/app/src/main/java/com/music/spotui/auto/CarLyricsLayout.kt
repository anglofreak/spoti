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

package com.music.spotui.auto

import kotlin.math.min

/**
 * Where the parts of the car's lyrics page go: a header with the song, the line being sung and a row
 * of controls. All sizes follow the room the car gives, from a narrow split screen to a wide one.
 * Without any Android types, for unit tests.
 */
internal class CarLyricsLayout private constructor(
    /** Side of the header's cover and of the controls' touch areas, in pixels. */
    val header: Box,
    val back: Box,
    val cover: Box,
    val title: Box,
    /** The area of the lyrics, with the text size in dp and the rows that fit. */
    val lyrics: Box,
    val textDp: Int,
    val rows: Int,
    /** The controls that fit, from left to right. */
    val controls: List<Control>,
) {
    class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
        fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom
    }

    /** What a touch does. An [EXTRA] is one of the session's own buttons, such as Like or Shuffle. */
    enum class Kind { TOGGLE, PREVIOUS, NEXT, EXTRA }

    /** One control; [index] is the place of an [Kind.EXTRA] among the session's buttons. */
    class Control(val kind: Kind, val index: Int, val box: Box)

    /** The control under a touch, or null. */
    fun controlAt(x: Float, y: Float): Control? = controls.firstOrNull { it.box.contains(x, y) }

    companion object {
        private const val MARGIN_DP = 12f
        private const val HEADER_DP = 64f
        private const val BUTTON_DP = 64f
        private const val PLAY_DP = 116f
        private const val MIN_PLAY_DP = 48f
        private const val COVER_DP = 48f

        /** The room the car's own buttons take at the right of the header. */
        private const val HOST_BUTTONS_DP = 88f

        /** The room of a second button, which cars without a touchscreen show for Back. */
        private const val HOST_BACK_DP = 76f

        /** The height of the car's own row of buttons, which it leaves out of the free area, and the least of it. */
        private const val HOST_ROW_DP = 84f
        private const val HOST_ROW_LEAST_DP = 76f

        /**
         * The layout for a surface of which the car keeps [free] clear of its own buttons.
         * [density] is pixels per dp. [extras] is the number of session buttons. Without [drawControls]
         * the car shows the controls itself, and the lyrics take their place.
         */
        fun of(free: Box, density: Float, extras: Int, drawControls: Boolean): CarLyricsLayout {
            fun px(dp: Float) = dp * density
            val margin = px(MARGIN_DP)
            // The car's row of buttons lies beside the header, not above it.
            val top = maxOf(margin, if (free.top >= px(HOST_ROW_LEAST_DP)) free.top - px(HOST_ROW_DP) else free.top)
            val left = maxOf(free.left, margin)
            val right = free.right
            val bottom = free.bottom
            val beside = if (drawControls) HOST_BUTTONS_DP else HOST_BUTTONS_DP + HOST_BACK_DP
            val header = Box(left, top, maxOf(left, right - px(beside)), top + px(HEADER_DP))
            val back = if (drawControls) Box(left, header.top, left + px(HEADER_DP), header.bottom) else Box(left, header.top, left, header.bottom)
            val coverLeft = back.right + if (drawControls) 0f else margin
            val coverTop = header.centerY - px(COVER_DP) / 2f
            val cover = Box(coverLeft, coverTop, coverLeft + px(COVER_DP), coverTop + px(COVER_DP))
            val title = Box(cover.right + margin, header.top, maxOf(cover.right + margin, header.right), header.bottom)

            val controls = ArrayList<Control>()
            val rowTop = bottom - px(BUTTON_DP)
            if (drawControls) {
                var x = left
                fun add(kind: Kind, width: Float) {
                    controls += Control(kind, -1, Box(x, rowTop, x + width, bottom))
                    x += width
                }
                // On the narrowest screens the play button gives way, so that all three stay in view.
                add(Kind.TOGGLE, min(px(PLAY_DP), right - left - margin - 2f * px(BUTTON_DP)).coerceAtLeast(px(MIN_PLAY_DP)))
                x += margin
                add(Kind.PREVIOUS, px(BUTTON_DP))
                add(Kind.NEXT, px(BUTTON_DP))
                val fitting = min(extras, ((right - x) / px(BUTTON_DP)).toInt()).coerceAtLeast(0)
                x = right - fitting * px(BUTTON_DP)
                for (index in 0 until fitting) {
                    controls += Control(Kind.EXTRA, index, Box(x, rowTop, x + px(BUTTON_DP), bottom))
                    x += px(BUTTON_DP)
                }
            }

            val lyricsTop = header.bottom + margin / 2f
            val lyricsBottom = maxOf(lyricsTop + 1f, if (drawControls) rowTop - margin / 2f else bottom)
            val lyrics = Box(left + margin, lyricsTop, maxOf(left + margin + 1f, right - margin), lyricsBottom)
            val textDp = min(lyrics.width / density * 0.085f, lyrics.height / density * 0.34f).toInt().coerceIn(24, 72)
            val rows = (lyrics.height / density / (textDp * 1.3f)).toInt().coerceIn(1, 4)
            return CarLyricsLayout(header, back, cover, title, lyrics, textDp, rows, controls)
        }
    }
}
