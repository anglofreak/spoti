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

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/**
 * The marks of the app's option menus (the playlist, Library and song sheets) and of the tools
 * that perform the same actions elsewhere, so one action has one mark throughout the app.
 *
 * Each mark is drawn on a 24-unit grid with a 2-unit line, sized and proportioned after the marks
 * of the official app's option sheets as they appear on a phone: outlined circles 22 units across,
 * flat ends on bars and rounded ends on short strokes. Shown at 24 dp, one unit is one dp.
 */
object MenuGlyphs {
    /** One path of a mark: a 2-unit line unless [fill] is set; [clip] limits where it is drawn. */
    private class Layer(
        val path: String,
        val fill: Boolean = false,
        val cap: StrokeCap = StrokeCap.Round,
        val join: StrokeJoin = StrokeJoin.Round,
        val clip: String? = null,
        val evenOdd: Boolean = false,
    )

    private fun line(path: String, cap: StrokeCap = StrokeCap.Round, join: StrokeJoin = StrokeJoin.Round, clip: String? = null) =
        Layer(path, cap = cap, join = join, clip = clip)

    private fun solid(path: String, evenOdd: Boolean = false) = Layer(path, fill = true, evenOdd = evenOdd)

    private val White = SolidColor(Color.White)

    private fun glyph(name: String, vararg layers: Layer): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            for (layer in layers) {
                val draw: ImageVector.Builder.() -> Unit = {
                    addPath(
                        pathData = svgPathNodes(layer.path),
                        pathFillType = if (layer.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
                        fill = if (layer.fill) White else null,
                        stroke = if (layer.fill) null else White,
                        strokeLineWidth = if (layer.fill) 0f else 2f,
                        strokeLineCap = layer.cap,
                        strokeLineJoin = layer.join,
                        strokeLineMiter = 4f,
                    )
                }
                val clip = layer.clip
                if (clip != null) group(clipPathData = svgPathNodes(clip)) { draw() } else draw()
            }
        }.build()

    /** The outlined circle most marks are drawn in: 20 units across at the centre of the line. */
    private const val RING = "M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12Z"

    /** Battery: with two of its bars. */
    val Battery: ImageVector by lazy {
        glyph("Battery", line("M4 7H17A2 2 0 0 1 19 9V15A2 2 0 0 1 17 17H4A2 2 0 0 1 2 15V9A2 2 0 0 1 4 7Z"), line("M22 11V13M6 11V13M10 11V13"))
    }

    /** Microphone: on its stand. */
    val Microphone: ImageVector by lazy {
        glyph("Microphone", line(MICROPHONE_HEAD), line(MICROPHONE_STAND))
    }

    const val MICROPHONE_HEAD = "M12 2A3 3 0 0 1 15 5V11A3 3 0 0 1 9 11V5A3 3 0 0 1 12 2Z"
    const val MICROPHONE_STAND = "M5 11A7 7 0 0 0 19 11M12 18V22"

    /** Tablet: a wide screen with two pages side by side. */
    val Tablet: ImageVector by lazy {
        glyph("Tablet", line("M4 4H20A2 2 0 0 1 22 6V18A2 2 0 0 1 20 20H4A2 2 0 0 1 2 18V6A2 2 0 0 1 4 4Z"), line("M14 4V20", cap = StrokeCap.Butt))
    }

    /** Watch: a round case with its strap. */
    val Watch: ImageVector by lazy {
        glyph("Watch", line("M18 12A6 6 0 1 1 6 12A6 6 0 1 1 18 12Z"), line("M9 6L9.6 2H14.4L15 6M9 18L9.6 22H14.4L15 18M12 9V12L14 13"))
    }

    /** Share: three hollow nodes, the left one joined to the two on the right. */
    val Share: ImageVector by lazy {
        glyph(
            "Share",
            line("M21.05 5.5A2.55 2.55 0 1 1 15.95 5.5A2.55 2.55 0 1 1 21.05 5.5Z"),
            line("M8.05 12A2.55 2.55 0 1 1 2.95 12A2.55 2.55 0 1 1 8.05 12Z"),
            line("M21.05 18.5A2.55 2.55 0 1 1 15.95 18.5A2.55 2.55 0 1 1 21.05 18.5Z"),
            line("M7.78 11.54L16.22 6.64M7.78 12.46L16.22 17.36", cap = StrokeCap.Butt),
        )
    }

    /** Download: a downward arrow in a circle. */
    val Download: ImageVector by lazy {
        glyph("Download", line(RING), line("M12 7V17"), line("M8.3 13.3L12 17L15.7 13.3"))
    }

    /** Downloaded: a filled circle with the arrow cut out of it. */
    val Downloaded: ImageVector by lazy {
        glyph(
            "Downloaded",
            solid(
                "M23 12A11 11 0 1 1 1 12A11 11 0 1 1 23 12Z" +
                    "M11 6.5V14.1L8.7 11.8L7.3 13.2L12 17.9L16.7 13.2L15.3 11.8L13 14.1V6.5Z",
                evenOdd = true,
            ),
        )
    }

    /** Play now: a triangle. */
    val Play: ImageVector by lazy { glyph("Play", line("M6 3.5L20 12L6 20.5Z")) }

    /** Add (to this playlist, to another playlist, to Liked Songs): a plus in a circle. */
    val PlusCircle: ImageVector by lazy { glyph("PlusCircle", line(RING), line("M12 7V17M7 12H17")) }

    /** Remove from this playlist: a minus in a circle. */
    val MinusCircle: ImageVector by lazy {
        glyph("MinusCircle", line(RING), line("M7 12H17", cap = StrokeCap.Butt))
    }

    /** Exclude or dismiss: a cross in a circle. */
    val CrossCircle: ImageVector by lazy {
        glyph("CrossCircle", line(RING), line("M8.46 8.46L15.54 15.54M15.54 8.46L8.46 15.54"))
    }

    /** Show in this playlist: an eye. */
    val Eye: ImageVector by lazy {
        glyph(
            "Eye",
            line("M1.8 12C4 7.6 7.7 5.3 12 5.3C16.3 5.3 20 7.6 22.2 12C20 16.4 16.3 18.7 12 18.7C7.7 18.7 4 16.4 1.8 12Z", join = StrokeJoin.Miter),
            line("M15.2 12A3.2 3.2 0 1 1 8.8 12A3.2 3.2 0 1 1 15.2 12Z"),
        )
    }

    /** Not interested: a thumb that points down. */
    val ThumbDown: ImageVector by lazy {
        glyph("ThumbDown", line("M22 3.5V14.5H16.3L12.9 20.6A1.8 1.8 0 0 1 9.6 19.4L10.4 14.5H3.9A2 2 0 0 1 2 12L4.1 5A2 2 0 0 1 6 3.5Z"))
    }

    /** Stop following, or hide in this playlist: a cross on its own. */
    val Cross: ImageVector by lazy { glyph("Cross", line("M4 4L20 20M20 4L4 20")) }

    /**
     * Liked Songs: a white heart on a tile that runs from violet to mint, as on the cover of that
     * list. It has its own colours and is shown without a tint, see [ownColours].
     */
    val LikedTile: ImageVector by lazy {
        ImageVector.Builder("LikedTile", 24.dp, 24.dp, 24f, 24f)
            .addPath(
                pathData = svgPathNodes("M2 0H22A2 2 0 0 1 24 2V22A2 2 0 0 1 22 24H2A2 2 0 0 1 0 22V2A2 2 0 0 1 2 0Z"),
                fill = Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFFC4EFD9)), Offset.Zero, Offset(24f, 24f)),
            )
            .addPath(
                pathData = svgPathNodes(
                    "M12 8.85C12.55 8.3 13.2 8 13.95 8C15.3 8 16.25 9.05 16.25 10.4C16.25 11.15 16 11.75 15.5 12.3L12.5 15.7" +
                        "C12.2 16.02 11.8 16.02 11.5 15.7L8.5 12.3C8 11.75 7.75 11.15 7.75 10.4C7.75 9.05 8.7 8 10.05 8C10.8 8 11.45 8.3 12 8.85Z",
                ),
                fill = White,
            )
            .build()
    }

    /** Your Episodes: a bookmark on a green tile, as on the cover of that list, in its own colours as well. */
    val EpisodesTile: ImageVector by lazy {
        ImageVector.Builder("EpisodesTile", 24.dp, 24.dp, 24f, 24f)
            .addPath(pathData = svgPathNodes("M1.5 0H22.5A1.5 1.5 0 0 1 24 1.5V22.5A1.5 1.5 0 0 1 22.5 24H1.5A1.5 1.5 0 0 1 0 22.5V1.5A1.5 1.5 0 0 1 1.5 0Z"), fill = SolidColor(Color(0xFF056952)))
            .addPath(pathData = svgPathNodes("M9.1 8H14.9A0.5 0.5 0 0 1 15.4 8.5V16.1L12 14.3L8.6 16.1V8.5A0.5 0.5 0 0 1 9.1 8Z"), fill = SolidColor(Color(0xFF1ED760)))
            .build()
    }

    /** Whether [mark] is drawn in its own colours instead of those of the row it stands in. */
    fun ownColours(mark: ImageVector): Boolean = mark.name == "LikedTile" || mark.name == "EpisodesTile"

    /** Added or saved: a filled circle with a check cut out of it. */
    val Checked: ImageVector by lazy {
        glyph(
            "Checked",
            solid(
                "M23 12A11 11 0 1 1 1 12A11 11 0 1 1 23 12Z" +
                    "M10.4 16.4L6.4 12.4L7.8 11L10.4 13.6L16.2 7.8L17.6 9.2Z",
                evenOdd = true,
            ),
        )
    }

    /** Plus on its own, for tool chips. */
    val Plus: ImageVector by lazy { glyph("Plus", line("M12 4V20M4 12H20")) }

    /** Edit playlist: three bars. */
    val Lines: ImageVector by lazy { glyph("Lines", line("M3 7H21M3 12H21M3 17H21", cap = StrokeCap.Butt)) }

    /** Name & details: an outlined pencil with a rounded end. */
    val Pencil: ImageVector by lazy {
        glyph("Pencil", line("M1.91 22.09L3.85 16.81L18.06 2.6A2.36 2.36 0 0 1 21.4 5.94L7.19 20.15Z"))
    }

    /** Copy link: two links of a chain, one end inside the other. */
    val Link: ImageVector by lazy {
        glyph(
            "Link",
            line("M10.92 5.86L12.92 3.86A5.1 5.1 0 0 1 20.14 11.08L17.47 13.75A5.1 5.1 0 0 1 9.33 12.3", cap = StrokeCap.Butt),
            line("M13.08 18.14L11.08 20.14A5.1 5.1 0 0 1 3.86 12.92L6.53 10.25A5.1 5.1 0 0 1 14.67 11.7", cap = StrokeCap.Butt),
        )
    }

    /** Copy a picture or a video: a sheet over the corner of another. */
    val Copy: ImageVector by lazy {
        glyph(
            "Copy",
            line("M9.5 8H20A1 1 0 0 1 21 9V20A1 1 0 0 1 20 21H9.5A1 1 0 0 1 8.5 20V9A1 1 0 0 1 9.5 8Z"),
            line("M4 16V4A1 1 0 0 1 5 3H16", cap = StrokeCap.Butt),
        )
    }

    /** SMS: a speech bubble with three dots. */
    val Sms: ImageVector by lazy {
        glyph(
            "Sms",
            line("M4 3.5H20A1 1 0 0 1 21 4.5V16.5A1 1 0 0 1 20 17.5H14.8L12 20.5L9.2 17.5H4A1 1 0 0 1 3 16.5V4.5A1 1 0 0 1 4 3.5Z"),
            solid(dot(7.6f, 10.5f, 1.3f) + dot(12f, 10.5f, 1.3f) + dot(16.4f, 10.5f, 1.3f)),
        )
    }

    /** More places to share to: three dots. */
    val Dots: ImageVector by lazy { glyph("Dots", solid(dot(4.5f, 12f, 1.5f) + dot(12f, 12f, 1.5f) + dot(19.5f, 12f, 1.5f))) }

    private fun dot(x: Float, y: Float, r: Float) = "M${x - r} ${y}A$r $r 0 1 1 ${x + r} ${y}A$r $r 0 1 1 ${x - r} ${y}Z"

    /** Create cover art: a frame open at one corner, a pen across it and a four-pointed spark. */
    val CoverArt: ImageVector by lazy {
        glyph(
            "CoverArt",
            line(
                "M2.76 1H21.24A1.76 1.76 0 0 1 23 2.76V21.24A1.76 1.76 0 0 1 21.24 23H2.76A1.76 1.76 0 0 1 1 21.24V2.76A1.76 1.76 0 0 1 2.76 1Z",
                clip = "M-2 -2H21.5L9.75 9.75L17.56 17.56L26 9.12V26H-2Z",
            ),
            solid(
                "M8.56 18.49C9.13 16.64 9.71 14.78 10.74 13.75L20.94 3.55A1.81 1.81 0 0 1 23.5 6.11L13.3 16.31C11.92 17.69 9.94 18.14 8.56 18.49Z",
            ),
            solid("M7.97 3.61Q9.04 6.89 12.32 7.96Q9.04 9.03 7.97 12.31Q6.9 9.03 3.62 7.96Q6.9 6.89 7.97 3.61Z"),
        )
    }

    /** Delete: a tapered bin under a lid with a handle. */
    val Trash: ImageVector by lazy {
        glyph(
            "Trash",
            line("M2 5H22", cap = StrokeCap.Butt),
            line("M8.95 4V3A2 2 0 0 1 10.95 1H13.05A2 2 0 0 1 15.05 3V4"),
            line("M3.9 6L5.8 20.2A0.8 0.8 0 0 0 6.6 21H17.4A0.8 0.8 0 0 0 18.2 20.2L20.1 6"),
        )
    }

    /** Pin: a push pin leaning to the right, its point at the lower left. */
    val Pin: ImageVector by lazy {
        glyph(
            "Pin",
            line(
                "M3.09 9.45C2.83 9.43 7.86 8.8 9.41 7.25L13.95 2.71C15 1.66 16.69 1.66 17.73 2.71L21.29 6.27" +
                    "C22.34 7.31 22.34 9 21.29 10.05L16.75 14.59C15.2 16.14 14.57 21.17 14.55 20.91Z",
                join = StrokeJoin.Miter,
            ),
            line("M8.82 15.18L1.93 22.07"),
        )
    }

    /** Invite collaborators: a person with a plus at the upper left. */
    val PersonPlus: ImageVector by lazy {
        glyph(
            "PersonPlus",
            line(
                "M5.93 21.05V19.45C5.93 16.92 10.9 15 12.42 13.8C12.82 13.2 10.2 10.02 10.2 9.02A4.56 4.56 0 1 1 18.8 9.02" +
                    "C18.8 10.02 16.22 13.2 16.62 13.8C18.14 15 23.05 16.92 23.05 19.45V21.05Z",
                cap = StrokeCap.Butt,
            ),
            line("M3.85 0V8M-0.15 4H7.85", cap = StrokeCap.Butt),
        )
    }

    /** Go to artist: a person with a note at the lower right. */
    val Artist: ImageVector by lazy {
        glyph(
            "Artist",
            line(ARTIST_PERSON, cap = StrokeCap.Butt),
            line(ARTIST_NOTE),
        )
    }

    /** The two lines of [Artist], also for pages made with views. */
    const val ARTIST_PERSON = "M13.83 21.06H1.94V19.46C1.94 16.46 7.05 14.73 8.85 13.53C9.25 12.93 6.38 9.14 6.38 8.14" +
        "A4.82 4.82 0 1 1 15.62 8.14C15.62 9.14 12.82 12.93 13.22 13.53"
    const val ARTIST_NOTE = "M21.06 18A2.04 2.04 0 1 1 16.98 18A2.04 2.04 0 1 1 21.06 18ZM21.06 18V10.27"

    /** Go to album: a disc. */
    val Album: ImageVector by lazy { glyph("Album", line(RING), line("M15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12Z")) }

    /** Bedtime: a crescent moon. */
    val Moon: ImageVector by lazy { glyph("Moon", line("M12 3A6.4 6.4 0 0 0 21 12A9 9 0 1 1 12 3Z")) }

    /** The music alarm: an alarm clock. */
    val AlarmClock: ImageVector by lazy { glyph("AlarmClock", line("M12 5.5A7.5 7.5 0 1 1 11.99 5.5M12 9V13L14.7 14.8M2.8 5.8L6 3M21.2 5.8L18 3")) }

    /** Move to folder: a folder with a tab at the upper left. */
    val Folder: ImageVector by lazy {
        glyph(
            "Folder",
            line(
                "M2 3.77A0.82 0.82 0 0 1 2.82 2.95H9.12L11.13 6H21.18A0.82 0.82 0 0 1 22 6.82V20.18" +
                    "A0.82 0.82 0 0 1 21.18 21H2.82A0.82 0.82 0 0 1 2 20.18Z",
            ),
        )
    }

    /** Make public: a globe with one meridian and the equator. */
    val Globe: ImageVector by lazy {
        glyph(
            "Globe",
            line(RING),
            line("M12 2A3.5 10 0 0 1 12 22A3.5 10 0 0 1 12 2Z"),
            line("M2 12H22", cap = StrokeCap.Butt),
        )
    }

    /** Make private: an outlined padlock. */
    val Lock: ImageVector by lazy {
        glyph(
            "Lock",
            line("M7 11V7A5 5 0 0 1 17 7V11", cap = StrokeCap.Butt),
            line("M5 11H19A1 1 0 0 1 20 12V20A1 1 0 0 1 19 21H5A1 1 0 0 1 4 20V12A1 1 0 0 1 5 11Z"),
        )
    }

    /** Incognito: a hat over a pair of glasses, by Pictogrammers (see NOTICE.md). */
    val Incognito: ImageVector by lazy {
        glyph(
            "Incognito",
            solid(
                "M17.06 13C15.2 13 13.64 14.33 13.24 16.1C12.29 15.69 11.42 15.8 10.76 16.09C10.35 14.31 8.79 13 6.94 13C4.77 13 3 14.79 3 17C3 19.21 4.77 21 6.94 21C9 21 10.68 19.38 10.84 17.32C11.18 17.08 12.07 16.63 13.16 17.34C13.34 19.39 15 21 17.06 21C19.23 21 21 19.21 21 17C21 14.79 19.23 13 17.06 13M6.94 19.86C5.38 19.86 4.13 18.58 4.13 17S5.39 14.14 6.94 14.14C8.5 14.14 9.75 15.42 9.75 17S8.5 19.86 6.94 19.86" +
                    "M17.06 19.86C15.5 19.86 14.25 18.58 14.25 17S15.5 14.14 17.06 14.14C18.62 14.14 19.88 15.42 19.88 17S18.61 19.86 17.06 19.86" +
                    "M22 10.5H2V12H22V10.5M15.53 2.63C15.31 2.14 14.75 1.88 14.22 2.05L12 2.79L9.77 2.05L9.72 2.04C9.19 1.89 8.63 2.17 8.43 2.68L6 9H18L15.56 2.68L15.53 2.63Z",
            ),
        )
    }

    /** Add to queue: a plus beside a rounded bar, above two bars. */
    val AddToQueue: ImageVector by lazy {
        glyph(
            "AddToQueue",
            line("M4 0V8M0 4H8", cap = StrokeCap.Butt),
            line("M11 4H18.5A2.5 2.5 0 0 1 18.5 9H10", cap = StrokeCap.Butt),
            solid("M9.8 8L7.8 10H10.2V8Z"),
            line("M3 15H21M3 21H21", cap = StrokeCap.Butt),
        )
    }

    /** The queue: a rounded bar above two bars of the same width. */
    val Queue: ImageVector by lazy {
        glyph(
            "Queue",
            line("M6.2 4H17.8A2.2 2.2 0 0 1 17.8 8.4H6.2A2.2 2.2 0 0 1 6.2 4Z"),
            line("M3 14.2H21M3 20H21", cap = StrokeCap.Butt),
        )
    }

    /** The sleep timer: a stopwatch. */
    val Timer: ImageVector by lazy {
        glyph(
            "Timer",
            line("M21 14A9 9 0 1 1 3 14A9 9 0 1 1 21 14Z"),
            line("M9 1H15M12 1V2M12 9V14"),
        )
    }

    /** Repeat: a loop with an arrow on each side, as the Repeat button has it. */
    val Repeat: ImageVector by lazy {
        glyph(
            "Repeat",
            line("M1.9 14.4V9.6A4.8 4.8 0 0 1 6.7 4.8H20.4M17.2 1.7L20.4 4.8L17.2 7.9"),
            line("M22.1 9.6V14.4A4.8 4.8 0 0 1 17.3 19.2H3.6M6.8 16.1L3.6 19.2L6.8 22.3"),
        )
    }

    /** Three thin lines at the end of a row that can be moved. */
    val Handle: ImageVector by lazy {
        glyph("Handle", solid("M4.5 7.5H19.5V9H4.5ZM4.5 11.25H19.5V12.75H4.5ZM4.5 15H19.5V16.5H4.5Z"))
    }

    /** Play next: a play mark above two bars, in the queue marks' layout. */
    val PlayNext: ImageVector by lazy {
        glyph(
            "PlayNext",
            line("M4.5 2.6L11.5 6.5L4.5 10.4Z"),
            line("M14 6.5H21M3 15H21M3 21H21", cap = StrokeCap.Butt),
        )
    }

    /** Song radio: a dot between two pairs of arcs. */
    val Radio: ImageVector by lazy {
        glyph(
            "Radio",
            solid("M14 12A2 2 0 1 1 10 12A2 2 0 1 1 14 12Z"),
            line(
                "M9.25 7.24A5.5 5.5 0 0 0 9.25 16.76M14.75 7.24A5.5 5.5 0 0 1 14.75 16.76" +
                    "M7 3.34A10 10 0 0 0 7 20.66M17 3.34A10 10 0 0 1 17 20.66",
                cap = StrokeCap.Butt,
            ),
        )
    }

    /** The listener's mix: three styles, drawn as circles, that meet in the middle. */
    val Mix: ImageVector by lazy {
        glyph(
            "Mix",
            line(
                "M12 2.75A5.5 5.5 0 1 1 12 13.75A5.5 5.5 0 1 1 12 2.75Z" +
                    "M8.25 9.75A5.5 5.5 0 1 1 8.25 20.75A5.5 5.5 0 1 1 8.25 9.75Z" +
                    "M15.75 9.75A5.5 5.5 0 1 1 15.75 20.75A5.5 5.5 0 1 1 15.75 9.75Z",
            ),
        )
    }

    /** Songs like this one: a tall card with a play mark, and the edge of the next card below it. */
    val Alike: ImageVector by lazy {
        glyph(
            "Alike",
            line("M8 2H16A2.5 2.5 0 0 1 18.5 4.5V15A2.5 2.5 0 0 1 16 17.5H8A2.5 2.5 0 0 1 5.5 15V4.5A2.5 2.5 0 0 1 8 2Z"),
            solid("M10 6.4L15 9.75L10 13.1Z"),
            line("M8 21.5H16"),
        )
    }

    /** Song credits: lines of text beside two notes. */
    val Credits: ImageVector by lazy {
        glyph(
            "Credits",
            line("M2 3H17M2 9H8M2 15H4M2 21H22", cap = StrokeCap.Butt),
            line("M12.05 14.65A2.05 2.05 0 1 1 7.95 14.65A2.05 2.05 0 1 1 12.05 14.65ZM12.05 14.65V6", cap = StrokeCap.Butt),
            line("M21.15 11.6A2.05 2.05 0 1 1 17.05 11.6A2.05 2.05 0 1 1 21.15 11.6ZM21.15 11.6V2", cap = StrokeCap.Butt),
        )
    }

    /** Scannable code: six rounded bars of different heights. */
    val Code: ImageVector by lazy { glyph("Code", line("M2 9V15M6 3V21M10 7V17M14 10V14M18 6V18M22 9V15")) }

    /** On and off: the sign of a power button. */
    val Power: ImageVector by lazy { glyph("Power", line("M12 2.5V12M6.9 5.8A8.5 8.5 0 1 0 17.1 5.8")) }

    /** Charts: three bars of different heights. */
    val Bars: ImageVector by lazy { glyph("Bars", line("M4 21V12M12 21V3M20 21V8")) }

    /** For developers: a pair of angle brackets. */
    val Brackets: ImageVector by lazy { glyph("Brackets", line("M8 5.5L1.5 12L8 18.5M16 5.5L22.5 12L16 18.5")) }

    /** Details: an "i" in a circle. */
    val Info: ImageVector by lazy {
        glyph("Info", line(RING), line("M12 11V17"), solid("M13.3 7.6A1.3 1.3 0 1 1 10.7 7.6A1.3 1.3 0 1 1 13.3 7.6Z"))
    }

    /** Filter by genre: two sliders. */
    val Sliders: ImageVector by lazy {
        glyph(
            "Sliders",
            line("M2.5 7.1H5.4M11.4 7.1H21.5M2.5 16.9H12.6M18.6 16.9H21.5"),
            line("M11.4 7.1A3 3 0 1 1 5.4 7.1A3 3 0 1 1 11.4 7.1ZM18.6 16.9A3 3 0 1 1 12.6 16.9A3 3 0 1 1 18.6 16.9Z"),
        )
    }

    /** Make a playlist: two notes under one bar. */
    val Notes: ImageVector by lazy {
        glyph(
            "Notes",
            line("M8.5 15.1V3.8H20.5V15.1", cap = StrokeCap.Butt, join = StrokeJoin.Miter),
            line("M6 15.1H8.5V17.6A2.5 2.5 0 1 1 6 15.1ZM18 15.1H20.5V17.6A2.5 2.5 0 1 1 18 15.1Z", join = StrokeJoin.Miter),
        )
    }

    /** Filter: three bars that narrow towards the bottom, as on a funnel. */
    val Filter: ImageVector by lazy { glyph("Filter", line("M3 6H21M6.5 12H17.5M10 18H14")) }

    /** Duplicates: two overlapping rounded squares. */
    val Copies: ImageVector by lazy {
        glyph(
            "Copies",
            line("M9 8H19A1 1 0 0 1 20 9V19A1 1 0 0 1 19 20H9A1 1 0 0 1 8 19V9A1 1 0 0 1 9 8Z"),
            line("M4 16V5A1 1 0 0 1 5 4H16"),
        )
    }

    /** Sort: arrows up and down on either side of a bar. */
    val Sort: ImageVector by lazy {
        glyph(
            "Sort",
            line("M3 12H21", cap = StrokeCap.Butt),
            line("M12 9V3.5M8.8 6.4L12 3.2L15.2 6.4M12 15V20.5M8.8 17.6L12 20.8L15.2 17.6"),
        )
    }

    /** Song tag: a tilted luggage tag with a hole in its corner. */
    val Tag: ImageVector by lazy {
        glyph(
            "Tag",
            line("M20.59 13.41L13.42 20.58A2 2 0 0 1 10.59 20.58L2 12V2H12L20.59 10.59A2 2 0 0 1 20.59 13.41Z"),
            solid("M8.2 7A1.2 1.2 0 1 1 5.8 7A1.2 1.2 0 1 1 8.2 7Z"),
        )
    }

    /** Merge playlists: two branches joining into one downward stem. */
    val Merge: ImageVector by lazy {
        glyph(
            "Merge",
            line("M6 4V9A4 4 0 0 0 10 13H12M18 4V9A4 4 0 0 1 14 13H12M12 13V20"),
            line("M8.8 16.8L12 20L15.2 16.8"),
        )
    }

    /** Export playlist: an upward arrow leaving a tray. */
    val Export: ImageVector by lazy {
        glyph(
            "Export",
            line("M12 15V3.5M8.3 7.2L12 3.5L15.7 7.2"),
            line("M4 14V18A2 2 0 0 0 6 20H18A2 2 0 0 0 20 18V14"),
        )
    }

    /** Vanished songs: a circle with an exclamation mark inside. */
    val Vanished: ImageVector by lazy {
        glyph(
            "Vanished",
            line(RING),
            line("M12 7.5V13"),
            solid("M13.2 16.4A1.2 1.2 0 1 1 10.8 16.4A1.2 1.2 0 1 1 13.2 16.4Z"),
        )
    }

    /** Listen together (Jam): two people listening side by side with subtle sound arcs. */
    val Jam: ImageVector by lazy {
        glyph(
            "Jam",
            line("M12 9.5A2.75 2.75 0 1 1 6.5 9.5A2.75 2.75 0 1 1 12 9.5Z"),
            line("M4.2 18.8A5.2 5.2 0 0 1 14.3 18.8"),
            line("M17.5 10.2A2.2 2.2 0 1 1 13.1 10.2A2.2 2.2 0 1 1 17.5 10.2Z"),
            line("M14.8 14.7A4.1 4.1 0 0 1 19.6 18.6"),
            line("M4.4 5.8A7.5 7.5 0 0 0 2.5 10.8M19.6 5.8A7.5 7.5 0 0 1 21.5 10.8"),
        )
    }
}
