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
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.SleepTimer
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Timer button of the open queue, when the timer is set somewhere else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TimerTileTest {
    @Before
    fun timerIsOff() = SleepTimer.off(RuntimeEnvironment.getApplication())

    @After
    fun turnOff() = SleepTimer.off(RuntimeEnvironment.getApplication())

    @Test
    fun theButtonFollowsATimerSetInTheMenuOfASong() {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val view = ComposeView(controller.get())
        view.setContent { TimerTile(Color.Green) }
        controller.get().setContentView(view)
        settle()
        assertEquals(listOf("Timer"), texts(view))

        SleepTimer.endOfSong(controller.get())
        SleepTimerChanges.count++
        settle()
        assertEquals(listOf("End of song"), texts(view))

        SleepTimer.off(controller.get())
        SleepTimerChanges.count++
        settle()
        assertEquals(listOf("Timer"), texts(view))
        controller.pause().stop().destroy()
    }

    private fun settle() = repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }

    private fun texts(view: View): List<String> = roots(view)
        .flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
        .map { it.text }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())
}
