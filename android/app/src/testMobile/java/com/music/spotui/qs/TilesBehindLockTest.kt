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
package com.music.spotui.qs

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.TileService
import com.music.spotui.MainActivity
import com.music.spotui.ui.widget.WidgetCommands
import com.music.spotui.ui.widget.WidgetControl
import com.music.spotui.ui.widget.WidgetLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowService

/**
 * Checks that a tap on a tile of a locked phone hands its activity to the system at once. The system
 * then asks for the unlock and opens it; what a tile leaves for later is lost with the closed panel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = Application::class, shadows = [TilesBehindLockTest.LockedPhone::class])
class TilesBehindLockTest {
    /** A phone whose panel closes with the unlock, as on Android 15: the tile is gone before its action runs. */
    @Implements(TileService::class)
    class LockedPhone : ShadowService() {
        @RealObject
        private lateinit var tile: TileService

        @Implementation
        fun isLocked(): Boolean = true

        @Implementation
        fun unlockAndRun(@Suppress("UNUSED_PARAMETER") action: Runnable?) = Unit

        @Implementation
        fun startActivityAndCollapse(intent: Intent) = tile.startActivity(intent)

        @Implementation(minSdk = 34)
        fun startActivityAndCollapse(intent: PendingIntent) = intent.send()
    }

    @Before
    fun setUp() {
        WidgetCommands.handler = null
    }

    private fun tap(tile: Class<out TileService>) =
        Robolectric.buildService(tile).create().get().let { service ->
            service.onClick()
            shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        }

    @Test
    fun thePlaybackTileStartsTheMusic() {
        val started = tap(PlaybackTileService::class.java)
        assertEquals(WidgetControl::class.java.name, started?.component?.className)
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
    }

    @Test
    fun theRecognitionTileOpensItsPage() {
        val started = tap(RecognizeTileService::class.java)
        assertEquals(MainActivity::class.java.name, started?.component?.className)
        assertEquals(WidgetLinks.KIND_RECOGNIZE, started?.getStringExtra(WidgetLinks.EXTRA_KIND))
    }
}
