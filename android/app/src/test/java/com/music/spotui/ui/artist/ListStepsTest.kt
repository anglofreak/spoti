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

import android.app.Application
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

/** The steps in which the lists of an artist's page change after "See more" and after a chip. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListStepsTest {
    private var all by mutableStateOf(false)
    private var shown: Boolean? = null
    private lateinit var steps: ListSteps

    private fun start() {
        runLeftoverComposeWork()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContentView(
            ComposeView(activity).apply {
                setContent {
                    steps = rememberListSteps(all)
                    Exchanged(all) { shown = it }
                }
            },
        )
        pass(100)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** The steps end by the real clock, unlike the frames, which follow the looper. */
    private fun waitForTheEnd() {
        pass(2000)
        val last = System.currentTimeMillis() + 5000
        while (steps.running && System.currentTimeMillis() < last) {
            Thread.sleep(20)
            pass(20)
        }
        pass(2000)
    }

    @After
    fun framesAsUsual() {
        ShadowChoreographer.setPaused(false)
    }

    @Test
    fun aChangeShowsAfterTheFormerPartHasFadedOut() {
        start()
        steps.begin { all = true }
        pass(60)
        assertEquals(false, shown)
        assertTrue(steps.running)
        waitForTheEnd()
        assertEquals(true, shown)
        assertFalse(steps.running)
    }

    @Test
    fun aChangeThatIsTakenBackAtOnceLeavesThePart() {
        start()
        steps.begin { all = true }
        pass(60)
        steps.begin { all = false }
        waitForTheEnd()
        assertEquals(false, shown)
        assertFalse(steps.running)
    }

    /** The chip that is chosen already changes nothing, and the steps end all the same. */
    @Test
    fun theStepsEndWithoutAChange() {
        start()
        steps.begin { }
        waitForTheEnd()
        assertFalse(steps.running)
    }
}
