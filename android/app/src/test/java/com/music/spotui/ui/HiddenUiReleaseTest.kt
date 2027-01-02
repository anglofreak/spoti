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

package com.music.spotui.ui

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.Dialog
import android.content.ComponentName
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.lifecycle.SavedStateHandle
import com.music.spotui.lyrics.BackgroundMemory
import com.music.spotui.stream.SettingsHome
import com.music.spotui.ui.HiddenUiRelease.started
import com.music.spotui.ui.HiddenUiRelease.stopped
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAppTask
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLog
import org.robolectric.util.ReflectionHelpers

/** Checks when the screens of the hidden app are given up, with nothing, Settings or another window over them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HiddenUiReleaseTest {
    /** Counts how often the system is asked to end it. */
    class Screen : Activity() {
        var releases = 0

        override fun releaseInstance(): Boolean {
            releases++
            return true
        }
    }

    private lateinit var screen: Screen
    private lateinit var memoryWork: AtomicBoolean
    private var worked = false

    @Before
    fun setUp() {
        screen = Robolectric.buildActivity(Screen::class.java).setup().get()
        val task = Shadow.newInstanceOf(ActivityManager.AppTask::class.java)
        val info = ActivityManager.RecentTaskInfo().apply {
            taskId = screen.taskId
            topActivity = ComponentName(screen, Screen::class.java)
        }
        Shadow.extract<ShadowAppTask>(task).setTaskInfo(info)
        shadowOf(screen.getSystemService(ActivityManager::class.java)).setAppTasks(listOf(task))
        // Memory work of its own counts as running, so none starts during a test.
        memoryWork = ReflectionHelpers.getStaticField(BackgroundMemory::class.java, "RUNNING")
        worked = memoryWork.getAndSet(true)
    }

    @After
    fun tearDown() {
        started(screen)
        screen.finish()
        BackgroundMemory.cancel()
        memoryWork.set(worked)
    }

    @Test
    fun theScreensGoAfterHalfAMinute() {
        stopped(screen)
        pass(29)
        assertEquals(0, screen.releases)
        pass(2)
        assertEquals(1, screen.releases)
    }

    @Test
    fun settingsGoesWithThemAfterTenMinutes() {
        openSettings("Playback")
        stopped(screen)
        pass(599)
        assertEquals(0, screen.releases)
        assertTrue(log().any { "Settings is open" in it })
        pass(2)
        assertEquals(1, screen.releases)
    }

    /** Coming back in between starts the ten minutes again. */
    @Test
    fun aShortVisitStartsTheTimeAgain() {
        openSettings("Playback")
        stopped(screen)
        pass(500)
        started(screen)
        pass(200)
        stopped(screen)
        pass(500)
        assertEquals(0, screen.releases)
    }

    @Test
    fun aDialogOverSettingsKeepsBoth() {
        openSettings("Playback")
        Dialog(screen).show()
        stopped(screen)
        pass(3600)
        assertEquals(0, screen.releases)
        // The log says which window it was, and never what stands in it.
        assertTrue(log().any { "a screen shown as a dialog is open (DecorView" in it && "over no page" in it })
    }

    /** A size that is being typed is saved nowhere. */
    @Test
    fun typedTextKeepsSettings() {
        openSettings("Data and storage")
        // The size is a field of the page "Storage limit", which needs what its parent measured.
        val field = EditText(screen)
        val content = ShadowDialog.getLatestDialog().findViewById<FrameLayout>(android.R.id.content)
        (content.getChildAt(0) as ViewGroup).addView(field)
        field.requestFocus()
        stopped(screen)
        pass(3600)
        assertEquals(0, screen.releases)
    }

    /** The system ends the screen and takes its windows away; Settings then opens where it was scrolled to. */
    @Test
    fun settingsOpensAtTheSamePlace() {
        val place = SavedStateHandle()
        for (page in listOf("Playback", "Settings")) {
            place["page"] = page
            openSettings(place)
            page().scrollTo(0, 120)
            val window = ShadowDialog.getLatestDialog().window!!.decorView
            screen.windowManager.removeViewImmediate(window)
            openSettings(place)
            assertEquals(page, 120, page().scrollY)
            assertNotSame(window, ShadowDialog.getLatestDialog().window!!.decorView)
            screen.setContentView(View(screen))
        }
    }

    /** A row that is worked out in the background comes after the page; the place is found again all the same. */
    @Test
    fun rowsThatComeLaterDoNotLoseThePlace() {
        val place = SavedStateHandle(mapOf("page" to "Playback"))
        openSettings(place)
        val far = page().getChildAt(0).height + 100
        lateRow()
        page().scrollTo(0, far)
        assertEquals(far, page().scrollY)
        screen.windowManager.removeViewImmediate(ShadowDialog.getLatestDialog().window!!.decorView)

        openSettings(place, millis = 300)
        assertTrue(page().scrollY < far)
        lateRow()
        assertEquals(far, page().scrollY)

        // Once the page was moved, a row that comes later leaves it where it is.
        screen.windowManager.removeViewImmediate(ShadowDialog.getLatestDialog().window!!.decorView)
        openSettings(place, millis = 300)
        page().scrollTo(0, 10)
        lateRow()
        assertEquals(10, page().scrollY)
    }

    private fun lateRow() {
        (page().getChildAt(0) as ViewGroup).addView(View(screen), ViewGroup.LayoutParams(-1, 2000))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    /** The part of Settings that scrolls. */
    private fun page(): ScrollView {
        val content = ShadowDialog.getLatestDialog().findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        return (0 until content.childCount).map(content::getChildAt).filterIsInstance<ScrollView>().single()
    }

    private fun openSettings(page: String) = openSettings(SavedStateHandle(mapOf("page" to page)))

    private fun openSettings(place: SavedStateHandle, millis: Long = 3000) {
        screen.setContentView(SettingsHome.build(screen, {}, null, place))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    }

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun log() = ShadowLog.getLogsForTag("SpotishitHiddenUi").map { it.msg }
}
