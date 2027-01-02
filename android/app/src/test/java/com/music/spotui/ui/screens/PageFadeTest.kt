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
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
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

/** Checks that a page of Home is seen again after its filter was chosen, also when none of its rows is loaded late. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PageFadeTest {
    private var page by mutableStateOf("All")

    @Test
    fun aPageThatIsAtHandIsSeenAfterTheFade() {
        runLeftoverComposeWork()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible().get()
        val view = ComposeView(activity)
        activity.setContentView(view)
        view.setContent {
            Box(Modifier.fillMaxSize()) {
                val list = rememberLazyListState()
                LazyColumn(Modifier.fillMaxSize().then(rememberPageFade(page, list)), list) {
                    item(key = "home-filters") { Box(Modifier.fillMaxWidth().height(40.dp).background(Color.Blue)) }
                    item(key = "row") { Box(Modifier.fillMaxWidth().height(200.dp).background(Color.Red)) }
                }
            }
        }
        passASecond()
        // What stays on the screen is the last frame that Android was asked for, so only those are drawn.
        val screen = Bitmap.createBitmap(320, 470, Bitmap.Config.ARGB_8888)
        var frames = 0
        view.viewTreeObserver.addOnPreDrawListener {
            view.draw(Canvas(screen.apply { eraseColor(0) }))
            frames++
            true
        }
        view.draw(Canvas(screen))
        for (next in listOf("Podcasts", "Following", "All")) {
            frames = 0
            page = next
            passASecond()
            assertEquals(next, Color.Red.toArgb(), screen.getPixel(160, 140))
            assertTrue("$frames frames", frames > 5)
        }
    }

    /** Longer than the fade takes. */
    private fun passASecond() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
}
