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
package com.music.spotui.audio.dac

import android.app.Activity
import android.os.Looper
import android.widget.FrameLayout
import android.widget.TextView
import com.music.spotui.audio.dac.usb.UsbVolume
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The words for the DAC on the settings page, and that the page follows what the DAC does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DacStatusTextTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val page = FrameLayout(activity).also(activity::setContentView)
    private var updates = 0

    @After
    fun forget() = DacVolume.onSnapshot(null)

    private fun change(db: Double) {
        updates = 0
        DacVolume.onSnapshot(UsbVolume.Snapshot(true, currentDb = db, minDb = -60.0, maxDb = 0.0))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `rates are written as on a DAC`() {
        assertEquals(listOf("44.1 kHz", "48 kHz", "192 kHz"), listOf(44_100, 48_000, 192_000).map(DacStatusText::rate))
        assertEquals("96 kHz · 24-bit", DacStatusText.format(DacOutput.Status("DAC", 96_000, 24)))
    }

    @Test
    fun `a row follows the DAC when its page is shown before or after it is asked to`() {
        for (isShownFirst in listOf(true, false)) {
            val row = TextView(activity)
            if (isShownFirst) page.addView(row)
            DacStatusText.follow(row) { updates++ }
            if (!isShownFirst) page.addView(row)
            change(-20.0)
            assertTrue("shown first: $isShownFirst", updates > 0)
            page.removeView(row)
            change(-30.0)
            assertEquals("after the page was closed", 0, updates)
        }
    }
}
