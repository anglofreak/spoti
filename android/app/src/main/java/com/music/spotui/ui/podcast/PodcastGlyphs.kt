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

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.components.svgPathNodes

/** The marks of the podcast pages and of an episode's player, drawn on a grid of 24. */
internal object PodcastGlyphs {
    private val White = SolidColor(Color.White)

    private fun glyph(name: String, directed: Boolean = false, build: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = directed).apply(build).build()

    private fun ImageVector.Builder.line(path: String, width: Float = 2f, cap: StrokeCap = StrokeCap.Round, join: StrokeJoin = StrokeJoin.Round) {
        addPath(svgPathNodes(path), stroke = White, strokeLineWidth = width, strokeLineCap = cap, strokeLineJoin = join)
    }

    private fun ImageVector.Builder.solid(path: String, rule: PathFillType = PathFillType.NonZero) {
        addPath(svgPathNodes(path), pathFillType = rule, fill = White)
    }

    /** A podcast, and the switch to its sound: a microphone in an open ring. */
    val Podcast: ImageVector by lazy {
        glyph("Podcast") {
            line("M7.2 19.7A9 9 0 1 1 16.8 19.7", cap = StrokeCap.Butt)
            solid("M12 6.4A3.1 3.1 0 0 1 15.1 9.5V12.1A3.1 3.1 0 0 1 13 15.05V21.6H11V15.05A3.1 3.1 0 0 1 8.9 12.1V9.5A3.1 3.1 0 0 1 12 6.4ZM12 8.4A1.1 1.1 0 0 0 10.9 9.5V12.1A1.1 1.1 0 0 0 13.1 12.1V9.5A1.1 1.1 0 0 0 12 8.4Z", PathFillType.EvenOdd)
        }
    }

    /** The switch to the video of an episode: a screen with a play mark. */
    val Video: ImageVector by lazy {
        glyph("Video") {
            line("M4.5 4H19.5A2.5 2.5 0 0 1 22 6.5V17.5A2.5 2.5 0 0 1 19.5 20H4.5A2.5 2.5 0 0 1 2 17.5V6.5A2.5 2.5 0 0 1 4.5 4Z")
            solid("M9.5 8.35A0.6 0.6 0 0 1 10.4 7.83L16.1 11.48A0.6 0.6 0 0 1 16.1 12.52L10.4 16.17A0.6 0.6 0 0 1 9.5 15.65Z")
        }
    }

    /** The chapters of an episode: three lines with a dot before each. */
    val Chapters: ImageVector by lazy {
        glyph("Chapters", directed = true) {
            line("M8 5H21M8 12H21M8 19H21", cap = StrokeCap.Butt)
            solid(
                "M4.6 5A1.3 1.3 0 1 1 2 5A1.3 1.3 0 1 1 4.6 5ZM4.6 12A1.3 1.3 0 1 1 2 12A1.3 1.3 0 1 1 4.6 12Z" +
                    "M4.6 19A1.3 1.3 0 1 1 2 19A1.3 1.3 0 1 1 4.6 19Z",
            )
        }
    }

    /** A list: four lines, of which the second is a wide box. */
    val Rows: ImageVector by lazy {
        glyph("Rows") {
            line("M3 5H21M3 19H21", cap = StrokeCap.Butt)
            line("M4 9.5H20V14.5H4Z", join = StrokeJoin.Miter)
        }
    }

    /** The countries: a flag at its pole. */
    val Flag: ImageVector by lazy {
        glyph("Flag", directed = true) { line("M5 22V3.5H18.5L15.5 8.75L18.5 14H5", join = StrokeJoin.Miter, cap = StrokeCap.Butt) }
    }

    /** Subtitles that are off: a box with two short lines at its lower edge. */
    val Subtitles: ImageVector by lazy {
        glyph("Subtitles") {
            line("M5 3.5H19A2 2 0 0 1 21 5.5V18.5A2 2 0 0 1 19 20.5H5A2 2 0 0 1 3 18.5V5.5A2 2 0 0 1 5 3.5Z")
            line("M7 16H11.2M13.6 16H17", cap = StrokeCap.Butt)
        }
    }

    /** Subtitles that are shown: the same box, filled. */
    val SubtitlesOn: ImageVector by lazy {
        glyph("SubtitlesOn") {
            solid("M5 2.5H19A3 3 0 0 1 22 5.5V18.5A3 3 0 0 1 19 21.5H5A3 3 0 0 1 2 18.5V5.5A3 3 0 0 1 5 2.5ZM7 15V17H11.2V15ZM13.6 15V17H17V15Z", PathFillType.EvenOdd)
        }
    }

    /** Settings: a wheel with eight teeth around a ring. */
    val Gear: ImageVector by lazy {
        glyph("Gear") {
            line(
                "M10.35 2.9H13.65L14.2 5.55L15.95 6.28L18.21 4.79L20.54 7.12L19.05 9.38L19.78 11.13L22.1 11.6V12.4L19.78 12.87L19.05 14.62L20.54 16.88" +
                    "L18.21 19.21L15.95 17.72L14.2 18.45L13.65 21.1H10.35L9.8 18.45L8.05 17.72L5.79 19.21L3.46 16.88L4.95 14.62L4.22 12.87L1.9 12.4V11.6" +
                    "L4.22 11.13L4.95 9.38L3.46 7.12L5.79 4.79L8.05 6.28L9.8 5.55Z",
                width = 1.8f,
            )
            line("M15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12Z", width = 1.8f)
        }
    }

    /** Sound that is off: a loudspeaker with a cross beside it. */
    val Mute: ImageVector by lazy {
        glyph("Mute") {
            solid("M12.6 3.9A0.75 0.75 0 0 1 13.8 4.5V19.5A0.75 0.75 0 0 1 12.6 20.1L6.2 15.3L2.9 13.4A1.6 1.6 0 0 1 2.9 10.6L6.2 8.7Z")
            line("M17.4 9.6L22.2 14.4M22.2 9.6L17.4 14.4", width = 1.8f)
        }
    }

    /** Sound that is on: the loudspeaker with two waves. */
    val Sound: ImageVector by lazy {
        glyph("Sound") {
            solid("M12.6 3.9A0.75 0.75 0 0 1 13.8 4.5V19.5A0.75 0.75 0 0 1 12.6 20.1L6.2 15.3L2.9 13.4A1.6 1.6 0 0 1 2.9 10.6L6.2 8.7Z")
            line("M16.6 8.6A4.6 4.6 0 0 1 16.6 15.4M18.9 5.8A8.6 8.6 0 0 1 18.9 18.2", width = 1.8f)
        }
    }

    private const val BELL = "M12 2.9A6.1 6.1 0 0 1 18.1 9V13.2L20.4 17.4H3.6L5.9 13.2V9A6.1 6.1 0 0 1 12 2.9Z"

    /** New episodes are not announced. */
    val Bell: ImageVector by lazy {
        glyph("Bell") {
            line(BELL, join = StrokeJoin.Miter)
            solid("M9 19.4H15A3 3 0 0 1 9 19.4Z")
        }
    }

    /** New episodes are announced. */
    val BellOn: ImageVector by lazy {
        glyph("BellOn") {
            solid("M12 1.9A7.1 7.1 0 0 1 19.1 9V12.95L22.1 18.4H1.9L4.9 12.95V9A7.1 7.1 0 0 1 12 1.9ZM9 19.6H15A3 3 0 0 1 9 19.6Z")
        }
    }

    /** The picture on the whole screen: two arrows that point apart. */
    val Expand: ImageVector by lazy {
        glyph("Expand") {
            line("M14.3 3.6H20.4V9.7M20.4 3.6L14 10M9.7 20.4H3.6V14.3M3.6 20.4L10 14", cap = StrokeCap.Butt, join = StrokeJoin.Miter)
        }
    }

    /** Back from the whole screen: two arrows that point at each other. */
    val Collapse: ImageVector by lazy {
        glyph("Collapse") {
            line("M20.1 10H14V3.9M14 10L20.8 3.2M3.9 14H10V20.1M10 14L3.2 20.8", cap = StrokeCap.Butt, join = StrokeJoin.Miter)
        }
    }

    /** Which episodes are listed and in which order: two sliders. */
    val Choice: ImageVector by lazy {
        glyph("Choice") {
            line("M3 7.5H12M18.5 7.5H21M3 16.5H5.5M12 16.5H21", cap = StrokeCap.Butt)
            line("M18 7.5A2.75 2.75 0 1 1 12.5 7.5A2.75 2.75 0 1 1 18 7.5ZM11.5 16.5A2.75 2.75 0 1 1 6 16.5A2.75 2.75 0 1 1 11.5 16.5Z")
        }
    }

    /** What listeners think of a show: an open star. */
    val Star: ImageVector by lazy {
        glyph("Star") {
            line("M12 3L14.75 8.95L21.2 9.75L16.45 14.2L17.7 20.6L12 17.45L6.3 20.6L7.55 14.2L2.8 9.75L9.25 8.95Z", width = 1.8f, join = StrokeJoin.Miter)
        }
    }

    /** Add a reaction: a smiling face with a plus beside it. */
    val React: ImageVector by lazy {
        glyph("React") {
            line("M13.2 4.1A8.7 8.7 0 1 0 19.9 10.8", width = 1.7f)
            line("M18.8 1.8V8.2M15.6 5H22", width = 1.7f)
            line("M7.6 14.2A4.4 4.4 0 0 0 15 14.2", width = 1.7f)
            solid("M9.6 10.4A1.2 1.2 0 1 1 7.2 10.4A1.2 1.2 0 1 1 9.6 10.4ZM15.4 10.4A1.2 1.2 0 1 1 13 10.4A1.2 1.2 0 1 1 15.4 10.4Z")
        }
    }

    /** Back within an episode: a ring that opens where its length stands, with an arrow against the clock. */
    val SkipBack: ImageVector by lazy {
        glyph("SkipBack") {
            line("M3.26 7.4A10 10 0 1 1 17.2 20.9")
            line("M2.9 2.6V7.4H7.7", join = StrokeJoin.Miter)
        }
    }

    /** Forward within an episode: the same ring with an arrow along the clock. */
    val SkipForward: ImageVector by lazy {
        glyph("SkipForward") {
            line("M20.74 7.4A10 10 0 1 0 6.8 20.9")
            line("M21.1 2.6V7.4H16.3", join = StrokeJoin.Miter)
        }
    }

    /** The sleep timer: a stopwatch. */
    val Timer: ImageVector by lazy {
        glyph("Timer") {
            line("M21 13.9A9 9 0 1 1 3 13.9A9 9 0 1 1 21 13.9Z")
            line("M12 9V14.2M9.2 1.4H14.8")
            solid("M10.6 1.6H13.4L12 3.4Z")
        }
    }

    /** How fast a podcast plays: "1×". */
    val Speed: ImageVector by lazy {
        glyph("Speed") {
            line("M4.4 8.3L8.2 5.6V18.6", join = StrokeJoin.Miter, cap = StrokeCap.Butt)
            line("M13 9.6L20.4 17M20.4 9.6L13 17", cap = StrokeCap.Butt)
        }
    }

    /** Find a word: a magnifier. */
    val Find: ImageVector by lazy {
        glyph("Find") {
            line("M17 10.5A6.5 6.5 0 1 1 4 10.5A6.5 6.5 0 1 1 17 10.5ZM15.2 15.2L20.6 20.6", cap = StrokeCap.Butt)
        }
    }
}
