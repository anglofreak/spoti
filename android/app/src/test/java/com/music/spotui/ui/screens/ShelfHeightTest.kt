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
package com.music.spotui.ui.screens

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every card of a shelf is equally high, so the page below stands still while the shelf is scrolled. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class ShelfHeightTest {

    private fun heights(items: List<FacetItem>, fontScale: Float, steady: Boolean = true): List<Int> {
        runLeftoverComposeWork()
        val found = IntArray(items.size)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val view = ComposeView(activity)
        view.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2.625f, fontScale)) {
                val textHeight = facetTextHeight(items)
                Column {
                    items.forEachIndexed { index, item ->
                        Box(Modifier.onSizeChanged { found[index] = it.height }) {
                            if (steady) FacetCard(item, textHeight = textHeight) {} else FacetCard(item) {}
                        }
                    }
                }
            }
        }
        activity.setContentView(view)
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, 1080, view.measuredHeight)
        return found.toList()
    }

    private fun playlist(name: String, subtitle: String) = FacetItem.Playlist(name, name, subtitle, "")

    @Test
    fun `cards with short and long texts of any script are equally high`() {
        val items = listOf(
            playlist("Rap", "Spotify"),
            playlist("A rather long name that needs a second line", "Drake, Travis Scott, Playboi Carti and many more"),
            playlist("🔥🔥 Fire 🔥", "ฟังเพลงใหม่ทุกวันศุกร์กับเพลย์ลิสต์นี้"),
            playlist("गाने जो आपको पसंद हैं और भी बहुत कुछ", "일간 믹스 한국어 노래 모음집"),
            playlist("أغاني عربية جديدة لكل يوم من أيام الأسبوع", ""),
        )
        for (scale in listOf(0.85f, 1f, 1.3f, 2f)) {
            val steady = heights(items, scale)
            assertEquals("at $scale: $steady", 1, steady.toSet().size)
            val own = heights(items, scale, steady = false)
            assertTrue("the test has cards of several heights", own.toSet().size > 1)
            assertTrue("no more than the tallest needs: $own", steady.first() <= own.max() + 2)
        }
    }

    @Test
    fun `a shelf with short texts keeps no empty line`() {
        val items = listOf(playlist("Rap", "Spotify"), playlist("Pop", "Spotify"))
        assertEquals(heights(items, 1f, steady = false), heights(items, 1f))
    }
}
