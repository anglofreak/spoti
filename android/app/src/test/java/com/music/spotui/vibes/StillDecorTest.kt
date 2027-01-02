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
package com.music.spotui.vibes

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import com.music.spotui.power.PowerMode
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** What the effects show on a phone without animations, or in the app's Battery saver. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-mdpi")
class StillDecorTest {
    private val app = RuntimeEnvironment.getApplication()

    @Before
    fun moving() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(40))
        animations(1f)
        PowerMode.set(app, PowerMode.STANDARD)
    }

    @After
    fun reset() {
        moving()
        Vibes.save(app, VibeSettings())
    }

    @Test
    fun whatHangsIsThereWithoutAnimations() {
        animations(0f)
        assertEquals("Animations are off", Vibes.stillReason(app))
        for (decor in listOf(Decor.NOTES, Decor.LIGHTS, Decor.WISTERIA)) assertTrue("$decor is missing", shows(VibeSettings(decor = decor)))
    }

    @Test
    fun whatHangsIsThereInBatterySaver() {
        PowerMode.set(app, PowerMode.SAVER)
        assertEquals("Battery saver is on", Vibes.stillReason(app))
        assertTrue(shows(VibeSettings(decor = Decor.NOTES)))
    }

    @Test
    fun nothingFallsThen() {
        val snow = VibeSettings(decor = Decor.NONE, particles = Particles.SNOW)
        assertNull(Vibes.stillReason(app))
        assertTrue(shows(snow))
        animations(0f)
        assertFalse(shows(snow))
    }

    private fun animations(scale: Float) = Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)

    /** Whether the layer over the app draws anything with [settings]. */
    private fun shows(settings: VibeSettings): Boolean {
        Vibes.save(app, settings)
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val view = ComposeView(activity).apply { setContent { VibeLayer(onPlayer = true) } }
        activity.setContentView(view)
        repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300)) }
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        val pixels = IntArray(picture.width * picture.height)
        picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
        controller.pause().stop().destroy()
        return pixels.any { it ushr 24 != 0 }
    }
}
