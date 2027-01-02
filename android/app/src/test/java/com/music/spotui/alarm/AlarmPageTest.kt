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
package com.music.spotui.alarm

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.graphics.Rect
import android.media.AudioManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.music.spotui.PagePictures
import com.music.spotui.ui.bedtime.AlarmObstacle
import com.music.spotui.ui.bedtime.daysText
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager

/** The page of the ringing alarm and what the Bedtime page says about it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class AlarmPageTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.of("Europe/Berlin")
    private var page: ActivityController<AlarmPage>? = null

    @Before
    fun prepare() {
        Locale.setDefault(Locale.US)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        AlarmSettings.resetForTest()
        AlarmStore.forgetForTest(context)
    }

    @After
    fun clear() {
        page?.close()
        RuntimeEnvironment.setFontScale(1f)
        AlarmStore.forgetForTest(context)
        AlarmSettings.resetForTest()
    }

    private fun rings(words: AlarmWords = AlarmWords()) {
        AlarmStore.save(context, AlarmPlan(on = true, days = AlarmPlan.EVERY_DAY, setAt = 1L), words)
        AlarmStore.change(context) { AlarmStep(AlarmState(plan = 1L, ringing = System.currentTimeMillis() - 1000)) }
    }

    private fun open(): AlarmPage = Robolectric.buildActivity(AlarmPage::class.java).also { page = it }.setup().get()

    private fun texts(view: View): List<TextView> =
        if (view is ViewGroup) (0 until view.childCount).flatMap { texts(view.getChildAt(it)) } else listOfNotNull(view as? TextView)

    private fun AlarmPage.texts() = texts(window.decorView)

    private fun AlarmPage.button(text: String) = texts().single { it.text.toString() == text }

    @Test
    fun `stop ends the alarm and closes the page`() {
        rings()
        val open = open()
        open.button("Stop").performClick()
        assertEquals(0L, AlarmStore.state(context).ringing)
        assertEquals(0L, AlarmStore.state(context).snoozed)
        assertTrue(open.isFinishing)
    }

    @Test
    fun `snooze puts it off and says until when`() {
        rings()
        val open = open()
        open.button("Snooze").performClick()
        val state = AlarmStore.state(context)
        assertEquals(0L, state.ringing)
        assertTrue(state.snoozed - System.currentTimeMillis() in 9 * 60_000L..10 * 60_000L)
        assertTrue(open.isFinishing)
        val notices = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications
        assertTrue(notices.any { it.extras.getCharSequence("android.title").toString().startsWith("Snoozed until") || it.extras.getCharSequence("android.text").toString().startsWith("Snoozed until") })
    }

    @Test
    fun `without a ringing alarm the page closes at once`() {
        assertTrue(open().isFinishing)
    }

    @Test
    fun `the page starts a service that Android refused before`() {
        rings()
        open()
        assertEquals(AlarmService.RING, shadowOf(context as Application).nextStartedService.action)
    }

    @Test
    fun `it stands above the lock screen`() {
        rings()
        val open = open()
        assertTrue(shadowOf(open).showWhenLocked)
        assertTrue(shadowOf(open).turnScreenOn)
        assertEquals(AudioManager.STREAM_ALARM, open.volumeControlStream)
    }

    @Test
    fun `everything fits with the largest text and long words`() {
        RuntimeEnvironment.setFontScale(2f)
        rings(AlarmWords(alarm = "Nhắc báo thức", snooze = "Walang limitasyon", stop = "Interrompi"))
        fits(open(), "alarm-large")
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-420dpi")
    fun `everything fits sideways`() {
        rings()
        fits(open(), "alarm-sideways")
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land-hdpi")
    fun `everything fits sideways on a small phone with the largest text`() {
        RuntimeEnvironment.setFontScale(2f)
        rings(AlarmWords(snooze = "Répéter", stop = "Arrêter"))
        fits(open(), "alarm-small")
    }

    @Test
    @Config(qualifiers = "w300dp-h220dp-land-hdpi")
    fun `both buttons can be pressed in a very small window`() {
        RuntimeEnvironment.setFontScale(2f)
        rings(AlarmWords(snooze = "Posticipa", stop = "Interrompi"))
        val page = open()
        PagePictures.save("alarm-smallest", PagePictures.of(page.window.decorView))
        val whole = Rect(0, 0, page.window.decorView.width, page.window.decorView.height)
        for (name in listOf("Posticipa", "Interrompi")) {
            val view = page.button(name)
            val at = IntArray(2).also(view::getLocationInWindow)
            assertTrue("$name $whole ${at.toList()} ${view.height}", whole.contains(Rect(at[0], at[1], at[0] + view.width, at[1] + view.height)))
            assertTrue("$name is cut", view.layout.height <= view.height)
        }
    }

    private fun fits(page: AlarmPage, name: String) {
        val root = page.window.decorView
        PagePictures.save(name, PagePictures.of(root))
        val whole = Rect(0, 0, root.width, root.height)
        val places = page.texts().filter { it.text.isNotEmpty() }.map { view ->
            val at = IntArray(2).also(view::getLocationInWindow)
            assertFalse("${view.text} is cut", view.layout.run { getEllipsisCount(lineCount - 1) > 0 })
            assertTrue("${view.text} is cut", view.layout.height <= view.height)
            Rect(at[0], at[1], at[0] + view.width, at[1] + view.height).also { assertTrue("${view.text} $it", whole.contains(it)) }
        }
        for ((at, one) in places.withIndex()) for (other in places.drop(at + 1)) assertFalse("$one $other", Rect.intersects(one, other))
    }

    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `the days are named in a word where there is one`() {
        fun days(days: Int, on: Boolean = true, now: String = "2026-12-30T22:00") = daysText(AlarmPlan(on, 7 * 60, days), at(now), zone)
        assertEquals("Every day", days(AlarmPlan.EVERY_DAY))
        assertEquals("Weekdays", days(AlarmPlan.WORKDAYS))
        assertEquals("Weekends", days(AlarmPlan.WEEKEND))
        assertEquals("Mon, Wed", days(0b0000101))
        assertEquals("Sun, Mon", days(0b1000001))
        assertEquals("Tomorrow", days(0))
        assertEquals("Today", days(0, now = "2026-12-30T05:00"))
        assertEquals("", days(0, on = false))
    }

    @Test
    fun `what keeps the alarm from being heard or seen is named`() {
        val audio = context.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 5, 0)
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.USE_FULL_SCREEN_INTENT)
        assertTrue(AlarmObstacle.first(context) in listOf(null, AlarmObstacle.LOCK_SCREEN))
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 0, 0)
        assertEquals(AlarmObstacle.VOLUME, AlarmObstacle.first(context))
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        assertEquals(AlarmObstacle.NOTIFICATIONS, AlarmObstacle.first(context))
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertEquals(AlarmObstacle.EXACT, AlarmObstacle.first(context))
    }
}
