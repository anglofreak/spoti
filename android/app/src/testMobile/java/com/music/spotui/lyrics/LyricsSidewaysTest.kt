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

package com.music.spotui.lyrics

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.music.spotui.lyrics.studio.StudioLyricsView
import com.music.spotui.lyrics.studio.besideWidth
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.faults
import com.music.spotui.ui.open
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** The full screen lyrics of both styles on a phone that lies on its side. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class LyricsSidewaysTest {
    private val windows = listOf(PhoneWindow(914, 411), PhoneWindow(780, 360), PhoneWindow(667, 375), PhoneWindow(780, 360, rightToLeft = true))

    @Before
    fun prepare() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        runLeftoverComposeWork()
        SpicyPerformance.foreground(true)
    }

    @After
    fun leave() = SpicyPerformance.foreground(false)

    private val song = JSONObject().put("mode", "Line").put("lines", JSONArray().apply {
        repeat(20) { put(JSONObject().put("text", "Line number $it of this song").put("start", it * 4_000L).put("end", it * 4_000L + 3_500L)) }
    })

    /** Shows [lyrics] with a cutout of 40 pixels at the left and gives them, laid out, to [use]. */
    private fun <T> PhoneWindow.show(lyrics: (Context, SpicyLyrics.Bridge) -> LyricsSurface, header: Int = 0, song: JSONObject = this@LyricsSidewaysTest.song, use: (View, com.music.spotui.ui.ShownPage) -> T): T {
        var shown: View? = null
        return open({ activity ->
            androidx.compose.ui.viewinterop.AndroidView({
                // Unit tests run without the manifest, which says so for the app.
                activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
                val page = SpicyLyrics.build(activity, false, null, "", "", "") as SpicyLyrics
                lyrics(activity, page.Bridge()).also { surface ->
                    surface.configure(JSONObject().put("studio", JSONObject().put("header", header)).put("header", header))
                    surface.setNavigationButtons(40, 0, 0)
                    surface.setLyrics("A title that is much longer than the room below the cover", "An artist", "id", song, false, "")
                    surface.setActive(true)
                    surface.view().layoutDirection = if (rightToLeft) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    shown = surface.view()
                }.view()
            })
        }) {
            repeat(4) { pass(100) }
            use(checkNotNull(shown), this)
        }
    }

    @Test
    fun theControlsStandBesideTheLines() {
        for (window in windows) window.show({ context, bridge -> StudioLyricsView(context, false, bridge) }) { _, page ->
            val names = listOf("Lyrics settings", "Previous track", "Play", "Next track", "Return to player")
            val found = page.controls().filter { it.name in names }
            assertEquals("$window", "", window.copy(status = 0).faults(found, names).joinToString("\n"))
            val column = besideWidth(window.width.toFloat())
            val (from, to) = if (window.rightToLeft) window.width - column to window.width.toFloat() else 40f to 40f + column
            found.forEach { assertTrue("$window: ${it.name} at ${it.seen}", it.seen.left >= from - 1f && it.seen.right <= to + 1f) }
            // The line that is sung is seen, and so is the title.
            assertTrue("$window", page.texts().any { it.startsWith("A title") })
        }
    }

    /** The words that end a sentence behind the singer are there as long as the sentence is. */
    @Test
    fun aBackingVocalOpensWithItsLine() {
        fun word(text: String, start: Long) = JSONObject().put("text", text).put("start", start).put("end", start + 400)
        fun line(first: Long, behind: String) = JSONObject().put("text", "Tell me why").put("start", first).put("end", first + 9_000)
            .put("words", JSONArray().put(word("Tell", first)).put(word("me", first + 500)).put(word("why", first + 1_000)))
            .put("background", JSONArray().put(JSONObject().put("text", behind).put("start", first + 8_000).put("end", first + 8_800)
                .put("words", JSONArray().put(word(behind, first + 8_000)))))
        val words = JSONObject().put("mode", "Syllable")
            .put("lines", JSONArray().put(line(0, "tonight")).put(line(10_000, "tomorrow")).put(line(20_000, "never")))
        for (window in listOf(PhoneWindow(780, 360), PhoneWindow(360, 780))) {
            window.show({ context, bridge -> StudioLyricsView(context, false, bridge) }, song = words) { _, page ->
                val lines = page.tops("Tell me why")
                assertEquals("$window: ${page.texts()}", 3, lines.size)
                // Only the line that is being sung has room for its small words below it.
                assertTrue("$window: $lines", lines[1] - lines[0] > lines[2] - lines[1] + 8f)
            }
        }
    }

    @Test
    fun theClassicStyleHasTheSamePlaces() {
        for (window in windows) window.show({ context, bridge -> SpicyNativeLyricsView(context, false, false, bridge) }) { lyrics, _ ->
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            lyrics.measure(exactly(window.width), exactly(window.height))
            lyrics.layout(0, 0, window.width, window.height)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            lyrics.measure(exactly(window.width), exactly(window.height))
            lyrics.layout(0, 0, window.width, window.height)
            val views = all(lyrics)
            fun place(view: View) = Rect(0, 0, view.width, view.height).also { (lyrics as ViewGroup).offsetDescendantRectToMyCoords(view, it) }
            val column = besideWidth(window.width.toFloat())
            val room = if (window.rightToLeft) window.width - column..window.width.toFloat() else 40f..40f + column
            val parts = listOf("Lyrics settings", "Previous track", "Play", "Next track", "Return to player", "Track artwork")
                .map { name -> views.first { it.contentDescription == name } } + views.filterIsInstance<TextView>().first { it.text.startsWith("A title") }
            for (part in parts) {
                val at = place(part)
                assertTrue("$window: ${part.contentDescription} at $at", at.left >= room.start - 1 && at.right <= room.endInclusive + 1 && at.top >= 0 && at.bottom <= window.height)
                assertTrue("$window: ${part.contentDescription} at $at", at.width() >= 40 && at.height() >= if (part is TextView) 15 else 40)
            }
            val cover = place(parts[5])
            assertEquals(cover.width(), cover.height())
            assertTrue("$window: the cover is $cover", cover.width() >= 100)
            assertTrue(cover.bottom <= place(parts[6]).top && place(parts[6]).bottom <= place(parts[1]).top)
        }
    }

    private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

    private fun all(view: View): List<View> = listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { all(group.getChildAt(it)) } }.orEmpty())
}
