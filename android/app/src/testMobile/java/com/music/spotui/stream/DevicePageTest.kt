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
package com.music.spotui.stream

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.music.spotui.device.DeviceChoices
import com.music.spotui.device.OnConnect
import com.music.spotui.play.ChosenList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The page of one device in the equalizer's settings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DevicePageTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val buds = DeviceChoices.Device("bt:Buds", "Buds", SoundRoute.BLUETOOTH)
    private val usb = DeviceChoices.Device("usb:DAC", "DAC", SoundRoute.USB)
    private lateinit var content: LinearLayout
    private lateinit var activity: Activity

    @Before
    fun open() {
        clear()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        activity.setContentView(content)
    }

    @After
    fun clear() {
        app.getSharedPreferences(DeviceChoices.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        DeviceChoices.follow(app)
    }

    private fun show() = SavedEqualizerPages.devices(activity, object : SoundSettings.Host {
        override fun open(title: String?, parent: String?, build: Runnable) {
            content.removeAllViews()
            build.run()
        }
        override fun content() = content
    })

    private fun views(root: ViewGroup = content): List<View> = (0 until root.childCount).map(root::getChildAt)
        .flatMap { listOf(it) + if (it is ViewGroup) views(it) else emptyList() }

    private fun texts() = views().filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun press(text: String) {
        var view: View? = views().filterIsInstance<TextView>().first { it.text.toString() == text }
        while (view != null && !view.hasOnClickListeners()) view = view.parent as? View
        view!!.performClick()
    }

    @Test
    fun `a device without a choice shows Nothing and no limit`() {
        DeviceChoices.setLimit(app, buds, 60)
        show()
        press("Buds")
        assertTrue("${texts()}", texts().containsAll(listOf("Nothing", "Continue playing", "Choose music", "Forget")))
        assertFalse("Allow access" in texts())
        assertNull(DeviceChoices.onConnect(app, buds.key))
        assertTrue("${texts()}", "60%" in texts())
        assertEquals(10, views().filterIsInstance<SeekBar>().single().progress)
    }

    @Test
    fun `a choice is kept and taken back`() {
        DeviceChoices.setLimit(app, buds, 60)
        show()
        press("Buds")
        press("Continue playing")
        assertEquals(OnConnect(null), DeviceChoices.onConnect(app, buds.key))
        press("Nothing")
        assertNull(DeviceChoices.onConnect(app, buds.key))
        assertEquals(60, DeviceChoices.limit(app, buds.key))
    }

    @Test
    fun `the chosen list is named`() {
        DeviceChoices.setOnConnect(app, buds, OnConnect(ChosenList(ChosenList.Kind.PLAYLIST, "1", "Morning run")))
        show()
        press("Buds")
        assertTrue("${texts()}", "Morning run" in texts() && "Choose music" !in texts())
    }

    @Test
    fun `a choice that Android no longer allows says so`() {
        DeviceChoices.setOnConnect(app, buds, OnConnect(null))
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        show()
        press("Buds")
        assertTrue("${texts()}", "Allow access" in texts())
    }

    @Test
    fun `only Bluetooth can start music`() {
        DeviceChoices.setLimit(app, usb, 60)
        show()
        press("DAC")
        assertFalse("${texts()}", "Continue playing" in texts())
    }
}
