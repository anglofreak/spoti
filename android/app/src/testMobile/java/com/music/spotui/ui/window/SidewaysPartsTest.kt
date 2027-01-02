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

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.preview.PreviewViewModel
import com.music.spotui.preview.ReelActions
import com.music.spotui.preview.ReelCard
import com.music.spotui.preview.ReelItem
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.faults
import com.music.spotui.ui.extensions.NoticeSheet
import com.music.spotui.ui.open
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Parts of single pages that stand elsewhere on a phone that lies on its side. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SidewaysPartsTest {
    @Test
    fun theShortcutsOfHomeStandFourInARowBesideThePanel() {
        // Window and page of a large phone, a usual one, a small one, and of phones and tablets that stand upright.
        val pages = listOf(
            Triple(914 to 411, 660, 4), Triple(780 to 360, 560, 4), Triple(640 to 360, 420, 2),
            Triple(411 to 914, 0, 2), Triple(800 to 1280, 800, 4), Triple(673 to 841, 673, 3),
        )
        for ((window, page, columns) in pages) WindowHost(window.first, window.second) {
            CompositionLocalProvider(LocalPageWidth provides page.dp) { assertEquals("$window", columns, shortcutColumns()) }
        }
    }

    @Test
    fun aPreviewShowsItsTextsBesideTheVideo() {
        val artist = SpotifyWatchFeed.Artist("a", "An artist with a rather long name", "", "")
        val tag = SpotifyWatchFeed.Tag("spotify:genre:1", "a genre with a long name")
        val item = ReelItem("1", "A title that is much longer than the card has room for", artist.name, "Album", "", 200_000, true, reason = "More like this")
        val details = SpotifyWatchFeed.Item("1", item.title, item.artist, "Album", "", "", "canvas", listOf(artist), listOf(tag, tag))
        val none = ReelActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        // The title bar of the test's window takes some of the height, so the card is as high as on a phone.
        for (canvas in listOf(true, false)) for (window in listOf(PhoneWindow(660, 411, status = 0), PhoneWindow(560, 366, status = 0), PhoneWindow(500, 366, 1.3f, status = 0))) {
            window.open({
                ReelCard(
                    item, details, PreviewViewModel.ClipState.Missing, liked = false, followed = false, active = false, playing = false,
                    waiting = false, full = null, hasCanvas = canvas, canvasUrl = null, still = null, video = null, living = null,
                    accent = Color.Red, beat = { _, _ -> 0f }, progressOf = { 0f }, actions = none,
                )
            }) {
                val controls = controls()
                assertTrue("$window", controls.size >= 4)
                assertEquals("$window $canvas", emptyList<String>(), window.faults(controls, emptyList(), least = 24f))
                // The video or the cover has the start of the card, as wide as it is high by four to five.
                val stage = (window.height - TITLE_BAR) * 0.8f
                assertTrue("$window ${controls.map { it.name to it.seen.left }}", controls.all { it.seen.left >= stage - 1f })
            }
        }
    }

    @Test
    fun aNoticeKeepsBothButtonsHoweverLongItIs() {
        val points = List(6) { "A point that explains one of the steps to take in a rather long sentence." }
        for (window in listOf(PhoneWindow(780, 416), PhoneWindow(640, 416, 1.3f, buttons = 48), PhoneWindow(360, 640, 1.3f, buttons = 48))) {
            window.open({
                NoticeSheet(
                    "A source needs setting up", "These sources play only after you set them up.", points, emptyList(),
                    "Set up", "Later", warning = false, closing = false, onChoose = {}, onClosed = {},
                )
            }) {
                val buttons = controls().filter { it.name in listOf("Set up", "Later") }
                assertEquals("$window", emptyList<String>(), window.faults(buttons, listOf("Set up", "Later")))
            }
        }
    }

    private companion object {
        const val TITLE_BAR = 56
    }
}
