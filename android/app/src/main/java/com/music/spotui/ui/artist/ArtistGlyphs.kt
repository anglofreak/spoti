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

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.components.svgPathNodes

/**
 * The marks of the artist pages, drawn for this app on a 24-unit grid. Their shapes, line widths
 * and places in the grid follow what a listener sees on the same page of the official app.
 */
object ArtistGlyphs {
    private val White = SolidColor(Color.White)

    /** [directed] marks point the other way in languages that are read from the right. */
    private fun glyph(name: String, directed: Boolean = false, build: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = directed).apply(build).build()

    private fun ImageVector.Builder.line(
        path: String,
        width: Float = 2f,
        cap: StrokeCap = StrokeCap.Round,
        join: StrokeJoin = StrokeJoin.Miter,
    ) {
        addPath(
            pathData = svgPathNodes(path),
            stroke = White,
            strokeLineWidth = width,
            strokeLineCap = cap,
            strokeLineJoin = join,
            strokeLineMiter = 4f,
        )
    }

    private fun ImageVector.Builder.solid(path: String) {
        addPath(pathData = svgPathNodes(path), fill = White)
    }

    /** Back: an arrow with a sharp tip. */
    val Back: ImageVector by lazy {
        glyph("Back", directed = true) {
            line("M12.7 3.7L4.4 12L12.7 20.3")
            line("M5 12H20.75", cap = StrokeCap.Butt)
        }
    }

    /** More options: three dots above each other. */
    val Dots: ImageVector by lazy {
        glyph("Dots") {
            solid(
                "M13.5 4.6A1.5 1.5 0 1 1 10.5 4.6A1.5 1.5 0 1 1 13.5 4.6Z" +
                    "M13.5 12A1.5 1.5 0 1 1 10.5 12A1.5 1.5 0 1 1 13.5 12Z" +
                    "M13.5 19.4A1.5 1.5 0 1 1 10.5 19.4A1.5 1.5 0 1 1 13.5 19.4Z",
            )
        }
    }

    /** Shuffle: two lines that cross, the lower one on top, each with an arrow head. */
    val Shuffle: ImageVector by lazy {
        glyph("Shuffle") {
            line("M0.6 5H1.7C3.9 5 5.3 5.8 6.5 7.3L8.4 9.6", cap = StrokeCap.Butt)
            line("M0.6 18.95H1.8C4 18.95 5.5 18 6.9 16.3L13.4 8.6C14.9 6.8 16.4 5.9 18.7 5.9H21.2", cap = StrokeCap.Butt)
            line("M12.4 14.35L13.5 15.6C15 17.3 16.4 18.1 18.7 18.1H21.2", cap = StrokeCap.Butt)
            line("M19.1 2.85L22.15 5.9L19.1 8.95")
            line("M19.1 15.05L22.15 18.1L19.1 21.15")
        }
    }

    /** Play, as it stands in its circle: a little to the right of the middle. */
    val Play: ImageVector by lazy {
        glyph("Play") {
            solid("M6.3 4.2A0.75 0.75 0 0 1 7.42 3.55L20.75 11.35A0.75 0.75 0 0 1 20.75 12.65L7.42 20.45A0.75 0.75 0 0 1 6.3 19.8Z")
        }
    }

    /** Pause: two bars. */
    val Pause: ImageVector by lazy {
        glyph("Pause") {
            solid(
                "M5.7 3H8.6A0.5 0.5 0 0 1 9.1 3.5V20.5A0.5 0.5 0 0 1 8.6 21H5.7A0.5 0.5 0 0 1 5.2 20.5V3.5A0.5 0.5 0 0 1 5.7 3Z" +
                    "M15.8 3H18.7A0.5 0.5 0 0 1 19.2 3.5V20.5A0.5 0.5 0 0 1 18.7 21H15.8A0.5 0.5 0 0 1 15.3 20.5V3.5A0.5 0.5 0 0 1 15.8 3Z",
            )
        }
    }

    /** A blocked artist: a ring with a bar across it. */
    val Blocked: ImageVector by lazy {
        glyph("Blocked") {
            line("M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12Z")
            line("M4.93 4.93L19.07 19.07", cap = StrokeCap.Butt)
        }
    }

    /** Goes on to another page: an angle that points to the right. */
    val Forward: ImageVector by lazy { glyph("Forward", directed = true) { line("M8.5 5L15.5 12L8.5 19", width = 1.7f) } }

    /** Opens a list below: an angle that points down. */
    val Down: ImageVector by lazy { glyph("Down") { line("M1.43 8.63L12 19.2L22.57 8.63", width = SMALL) } }

    /** Closes the list below: an angle that points up. */
    val Up: ImageVector by lazy { glyph("Up") { line("M1.43 15.37L12 4.8L22.57 15.37", width = SMALL) } }

    /** Opens a choice, beside a large title: the same angle with a heavier line. */
    val DownLarge: ImageVector by lazy { glyph("DownLarge") { line("M3.5 7.9L12 16.4L20.5 7.9") } }

    /** The choice that is made in a list. */
    val Check: ImageVector by lazy { glyph("Check") { line("M2.5 13.15L7.6 18.25L20.75 5.1") } }

    // The marks from here on stand at 16 dp, where their lines are 1.5 to 2 dp wide.

    /** The same choice at 16 dp. */
    val CheckSmall: ImageVector by lazy { glyph("CheckSmall") { line("M1.5 13.65L7.35 19.55L22.4 4.35", width = SMALL) } }

    /** Songs: one note with an open head. */
    val Note: ImageVector by lazy {
        glyph("Note") { line("M14.02 2.95V17.3A3.08 3.08 0 1 1 10.94 14.22H14.02", width = SMALL, cap = StrokeCap.Butt) }
    }

    /** Releases: a record. */
    val Record: ImageVector by lazy {
        glyph("Record") {
            line("M22.88 12A10.88 10.88 0 1 1 1.12 12A10.88 10.88 0 1 1 22.88 12Z", width = SMALL)
            line("M15.47 12A3.47 3.47 0 1 1 8.53 12A3.47 3.47 0 1 1 15.47 12Z", width = SMALL)
        }
    }

    /** The order of a list: a line with an angle above and one below it. */
    val Order: ImageVector by lazy {
        glyph("Order") {
            line("M0 12H24", width = 3f, cap = StrokeCap.Butt)
            line("M8.3 6.1L12 2.4L15.7 6.1", width = 3f)
            line("M8.3 17.9L12 21.6L15.7 17.9", width = 3f)
        }
    }

    /** The kinds a list shows: two sliders. */
    val Filter: ImageVector by lazy {
        glyph("Filter") {
            line("M1.1 6.33H4.3M11.2 6.33H22.9M1.1 17.67H12.8M19.7 17.67H22.9", width = SMALL)
            line("M11.2 6.33A3.45 3.45 0 1 1 4.3 6.33A3.45 3.45 0 1 1 11.2 6.33Z", width = SMALL)
            line("M19.7 17.67A3.45 3.45 0 1 1 12.8 17.67A3.45 3.45 0 1 1 19.7 17.67Z", width = SMALL)
        }
    }

    /** A line of 1.5 dp in a mark that is shown at 16 dp. */
    private const val SMALL = 2.25f

    /** The direction of an order: an arrow that points down. */
    val ArrowDown: ImageVector by lazy { glyph("ArrowDown") { line("M12 3.5V20M4.5 12.8L12 20.3L19.5 12.8") } }
}
