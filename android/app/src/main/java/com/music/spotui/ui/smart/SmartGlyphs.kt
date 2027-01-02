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
package com.music.spotui.ui.smart

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.components.svgPathNodes

/** The marks of the smart playlists, drawn as those of the menus are: a 24-unit grid with a 2-unit line. */
internal object SmartGlyphs {
    private val White = SolidColor(Color.White)

    private fun glyph(name: String, vararg lines: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            for (line in lines) {
                addPath(svgPathNodes(line), stroke = White, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            }
        }.build()

    /** Smart playlist: a gear wheel in front of the lines of a list. */
    val Smart: ImageVector by lazy {
        glyph(
            "Smart",
            "M3 5H21M3 11H11M3 17H8.5",
            "M19.6 16.5A2.6 2.6 0 1 1 14.4 16.5A2.6 2.6 0 1 1 19.6 16.5Z",
            "M17 11.6V13.4M17 19.6V21.4M12.1 16.5H13.9M20.1 16.5H21.9M13.5 13L14.8 14.3M19.2 18.7L20.5 20M13.5 20L14.8 18.7M19.2 14.3L20.5 13",
        )
    }

    /** Top Played: three bars of a chart. */
    val Bars: ImageVector by lazy { glyph("Bars", "M5 20V13M12 20V4M19 20V9") }

    /** Recently Played: a clock. */
    val Clock: ImageVector by lazy { glyph("Clock", "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12Z", "M12 7V12L15.5 14") }

    /** Forgotten Favorites: a heart. */
    val HeartAgain: ImageVector by lazy {
        glyph("HeartAgain", "M12 20.2C7 16.6 3 13.2 3 8.9A4.6 4.6 0 0 1 12 7.2A4.6 4.6 0 0 1 21 8.9C21 13.2 17 16.6 12 20.2Z")
    }

    /** New Gems: a cut stone. */
    val Gem: ImageVector by lazy { glyph("Gem", "M7 4H17L21.5 9.5L12 20.5L2.5 9.5Z", "M2.5 9.5H21.5M12 20.5L8.5 9.5L10 4M12 20.5L15.5 9.5L14 4") }

    /** Refresh: an arrow that runs in a circle. */
    val Refresh: ImageVector by lazy { glyph("Refresh", "M20.5 12A8.5 8.5 0 1 1 17.6 5.6L20.5 8", "M20.5 3.2V8H15.7") }
}
