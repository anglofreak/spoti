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
package com.music.spotui.recognize

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.SideEffect
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The ways out of the page, each of which turns the microphone off before the page or the app is gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = Application::class)
class LeavingTest {
    private var left = 0
    private var listened = 0
    private var shown = false
    private lateinit var nav: NavHostController
    private val activity by lazy { Robolectric.buildActivity(ComponentActivity::class.java).setup() }

    @After
    fun close() {
        activity.close()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

    private fun openPage() {
        runLeftoverComposeWork()
        activity.get().setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = "home") {
                composable("home") { BasicText("home") }
                composable("player") { BasicText("player") }
                composable(Recognition.ROUTE) {
                    WhileInFront(nav, listen = { listened++ }, stop = { left++ })
                    SideEffect { shown = true }
                }
            }
        }
        idle()
        nav.navigate(Recognition.ROUTE)
        idle()
        assertTrue("the page is open", shown)
        left = 0
    }

    @Test
    fun `going back or to another page counts at once`() {
        openPage()
        nav.navigateUp()
        assertEquals("before anything was drawn again", 1, left)
        nav.navigate(Recognition.ROUTE)
        idle()
        left = 0
        nav.navigate("player")
        assertEquals(1, left)
    }

    @Test
    fun `leaving the app counts when it is paused, not only when it is stopped`() {
        openPage()
        activity.pause()
        assertEquals(1, left)
    }

    @Test
    fun `the recent apps and the shade count, the other half of a split screen does not`() {
        openPage()
        focus(true)
        focus(false, ms = 100)
        focus(true)
        assertEquals("the shade that closes after a tap on the tile", 0, left)
        focus(false)
        assertEquals(1, left)
        shadowOf(activity.get()).setInMultiWindowMode(true)
        focus(true)
        focus(false)
        assertEquals(1, left)
    }

    @Test
    fun `it listens when the page is in front, once for each time it is asked for`() {
        openPage()
        focus(false)
        Recognition.ask()
        idle()
        assertEquals("a window of the app or the shade lies over the page", 0, listened)
        focus(true)
        assertEquals(1, listened)
        focus(false)
        focus(true)
        assertEquals("coming back is no request", 1, listened)
        Recognition.ask()
        idle()
        assertEquals("the tile was tapped while the page was open", 2, listened)
    }

    private fun focus(on: Boolean, ms: Long = 900) {
        activity.windowFocusChanged(on)
        activity.get().window.decorView.dispatchWindowFocusChanged(on)
        idle()
        // The delay of a composition runs in real time.
        Thread.sleep(ms)
        idle()
    }

    @Test
    fun `nothing is heard of a page that is gone`() {
        openPage()
        nav.navigateUp()
        idle()
        left = 0
        activity.pause()
        assertEquals(0, left)
    }
}
