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
import com.music.spotui.play.PrivateSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests that DJ learning and play storage stop while Private session is active. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PrivateSessionDjTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    @After
    fun clean() {
        PrivateSession.resetForTest(context)
    }

    @Test
    fun pausesDjLearningThumbAndStore() {
        val bandit = DjBandit(DjPlanner.LANES * 5)
        val alphaBefore = bandit.alpha.copyOf()
        val betaBefore = bandit.beta.copyOf()
        val session = DjPlanner.Session()
        val outcome = DjPlay(
            System.currentTimeMillis(), "4cOdK2wGLETKBW3PvgPWqT", 200_000, 190_000,
            "Title", "Artist", "Album", DjPlay.SOURCE_DJ, DjPlanner.LANE_KEYS[0],
        )
        val track = DjTrack("4cOdK2wGLETKBW3PvgPWqT", "Title", "Artist", "Album", "", 200_000, false)

        PrivateSession.set(context, true)
        DjPlanner.learn(session, bandit, 0, 0, outcome, null, null)
        DjPlanner.thumb(session, bandit, 0, 0, track, true, null, null)
        assertEquals(alphaBefore.toList(), bandit.alpha.toList())
        assertEquals(betaBefore.toList(), bandit.beta.toList())
        assertEquals(0, session.laneWins[0])

        val store = DjStore(context)
        val playsFile = store.file("djplays.tsv")
        playsFile.delete()
        store.recordDjPlay(outcome)
        assertFalse(playsFile.exists())

        // With Private session off, learning works again.
        PrivateSession.set(context, false)
        DjPlanner.learn(session, bandit, 0, 0, outcome, null, null)
        assertEquals(1, session.laneWins[0])
    }
}
