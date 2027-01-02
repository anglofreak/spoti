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

package com.music.spotui.dj

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.faults
import com.music.spotui.ui.open
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The DJ's page on a phone that lies on its side. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class DjSidewaysTest {
    @Before
    fun prepare() {
        val shell = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(shell, RuntimeEnvironment.getApplication() as Context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, shell)
    }

    @Test
    fun theStartButtonStandsBesideTheVibes() {
        // The title bar of the test's window takes 56 dp of the height.
        for (window in listOf(PhoneWindow(780, 416), PhoneWindow(914, 467), PhoneWindow(640, 416, 1.3f, buttons = 48))) {
            window.open({ DjHomeScreen(it, DjEngine.get(it)) {} }) {
                val controls = controls()
                val start = controls.first { it.name == "Start DJ" }
                assertEquals("$window", emptyList<String>(), window.faults(listOf(start), listOf("Start DJ")))
                val vibe = controls.first { it.name == "For you" }
                assertEquals("$window", emptyList<String>(), window.faults(listOf(vibe), listOf("For you"), least = 24f))
                assertTrue("$window ${start.whole} ${vibe.whole}", start.whole.right < vibe.whole.left)
            }
        }
    }
}
