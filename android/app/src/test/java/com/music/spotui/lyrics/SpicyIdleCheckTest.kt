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
package com.music.spotui.lyrics

import android.app.Application
import android.os.Looper
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.BooleanSupplier

/**
 * The rule that decides whether the web player idle check in [SpicyIdle] runs again in 2 s. It
 * stops only when nothing plays, no page is open and nothing asks for one; the playback service
 * starts it again when the play state or the track changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpicyIdleCheckTest {

    /**
     * Everything the rule looks at is static and may hold what an earlier test class of the same process
     * left there: a player that plays, or a scheduled check whose message went with that test's queue.
     */
    @Before
    fun nothingPlaysAndNoPageIsOpen() {
        put(SongPlayer::class.java, "player" to null, "boundState" to null, "awaitingStart" to false)
        put(
            SpotifyWebPlayer::class.java,
            "ownsPlaybackState" to false, "rawBrowserPlaying" to false, "playbackRequestedState" to false,
            "browserVisible" to false, "browserShownForLogin" to false, "geckoSession" to null,
            "pendingResumeSeekArmed" to false, "shuffleTransportTransitionPending" to false, "pendingCommand" to null,
        )
        put(SpicyIdle::class.java, "started" to false, "ticking" to false, "closed" to true, "waking" to false)
        (read("requests") as AtomicInteger).set(0)
        (read("queue") as ArrayDeque<*>).clear()
    }

    private fun put(owner: Class<*>, vararg values: Pair<String, Any?>) {
        for ((name, value) in values) owner.getDeclaredField(name).apply { isAccessible = true }.set(null, value)
    }

    private fun read(name: String): Any? = SpicyIdle::class.java.getDeclaredField(name).run { isAccessible = true; get(null) }

    @Test
    fun checkStopsOnlyWhenNothingPlaysAndNoPageIsOpenOrAskedFor() {
        assertFalse("paused, no page, no demand", SpicyIdle.keepChecking(false, false, false))
        assertTrue("playing", SpicyIdle.keepChecking(true, false, false))
        assertTrue("a page is open, so it can be closed once idle", SpicyIdle.keepChecking(false, true, false))
        assertTrue("a page is asked for, so it can be opened", SpicyIdle.keepChecking(false, false, true))
        assertTrue(SpicyIdle.keepChecking(true, true, true))
    }

    private fun ticking(): Boolean = read("ticking") as Boolean

    /** With nothing playing and no page, the check runs once and is not scheduled again until playback changes. */
    @Test
    fun idleCheckStopsAndPlaybackChangeRunsItAgain() {
        val main = shadowOf(Looper.getMainLooper())
        SpicyIdle.attach()
        main.idleFor(Duration.ofMillis(2_600))
        assertFalse("the check stopped after one run", ticking())

        SpicyIdle.playbackChanged()
        assertTrue("a play state change schedules it", ticking())
        main.idleFor(Duration.ofMillis(100))
        assertFalse("and it stops again while nothing plays", ticking())
    }

    /**
     * F2: a start the listener asked for (the play state set, or the stream still being resolved)
     * keeps the check running before the player itself plays, and the check stops once paused.
     */
    @Test
    fun requestedStartKeepsTheCheckRunningUntilPaused() {
        val main = shadowOf(Looper.getMainLooper())
        val original = SpicyIdle.startRequested
        var requested = true
        SpicyIdle.startRequested = BooleanSupplier { requested }
        try {
            SpicyIdle.attach()
            SpicyIdle.foreground(false)
            main.idleFor(Duration.ofMillis(600))
            assertTrue("a requested start counts as playing", ticking())
            main.idleFor(Duration.ofMillis(4_100))
            assertTrue("the check keeps running while the stream is resolved", ticking())

            requested = false
            main.idleFor(Duration.ofMillis(2_100))
            assertFalse("paused, so the check stops", ticking())
        } finally {
            SpicyIdle.startRequested = original
        }
    }
}
