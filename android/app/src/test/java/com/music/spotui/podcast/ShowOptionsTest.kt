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

package com.music.spotui.podcast

import android.app.Application
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks per-show notification, auto-download, replay and limit preferences in [ShowOptions]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShowOptionsTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun clearPrefs() {
        context.getSharedPreferences("spotishit_show_options", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Before
    fun setUp() = clearPrefs()

    @After
    fun tearDown() = clearPrefs()

    @Test
    fun defaultsAndTogglesTrackTimestampsRevisionsAndWatchedState() {
        assertFalse(ShowOptions.tells(context, "s1"))
        assertEquals(0L, ShowOptions.tellsSince(context, "s1"))
        assertFalse(ShowOptions.downloads(context, "s1"))
        assertEquals(0L, ShowOptions.downloadsSince(context, "s1"))
        assertTrue(ShowOptions.replays(context, "s1"))
        assertFalse(ShowOptions.watchesAny(context))
        assertEquals(emptySet<String>(), ShowOptions.downloading(context))
        assertEquals(3, ShowOptions.limit(context))
        assertEquals(emptyList<String>(), ShowOptions.loaded(context, "s1"))

        val rev0 = ShowOptions.revision.value
        ShowOptions.setTells(context, "s1", true)
        assertTrue(ShowOptions.tells(context, "s1"))
        assertTrue(ShowOptions.tellsSince(context, "s1") > 0L)
        assertTrue(ShowOptions.watchesAny(context))
        assertEquals(rev0 + 1, ShowOptions.revision.value)

        ShowOptions.setDownloads(context, "s1", true)
        ShowOptions.setDownloads(context, "s2", true)
        assertEquals(setOf("s1", "s2"), ShowOptions.downloading(context))

        ShowOptions.setReplays(context, "s1", false)
        assertFalse(ShowOptions.replays(context, "s1"))
        ShowOptions.setReplays(context, "s1", true)
        assertTrue(ShowOptions.replays(context, "s1"))

        ShowOptions.setTells(context, "s1", false)
        ShowOptions.setDownloads(context, "s1", false)
        ShowOptions.setDownloads(context, "s2", false)
        assertFalse(ShowOptions.watchesAny(context))
        assertEquals(emptySet<String>(), ShowOptions.downloading(context))
    }

    @Test
    fun unfollowedClearsWatchesOnlyForThatShowAndKeepsReplays() {
        ShowOptions.setTells(context, "s1", true)
        ShowOptions.setDownloads(context, "s1", true)
        ShowOptions.setReplays(context, "s1", false)
        ShowOptions.setDownloads(context, "s2", true)

        val revBefore = ShowOptions.revision.value
        ShowOptions.unfollowed(context, "s1")
        assertEquals(revBefore + 1, ShowOptions.revision.value)
        assertFalse(ShowOptions.tells(context, "s1"))
        assertFalse(ShowOptions.downloads(context, "s1"))
        assertFalse("replay choice stays", ShowOptions.replays(context, "s1"))
        assertTrue("other shows stay", ShowOptions.downloads(context, "s2"))

        // Calling unfollowed again when nothing is watched makes no revision bump.
        val revAfter = ShowOptions.revision.value
        ShowOptions.unfollowed(context, "s1")
        assertEquals(revAfter, ShowOptions.revision.value)
    }

    @Test
    fun limitAndLoadedListsRoundTripAndClear() {
        ShowOptions.setLimit(context, 0)
        assertEquals(0, ShowOptions.limit(context))
        ShowOptions.setLimit(context, 5)
        assertEquals(5, ShowOptions.limit(context))

        ShowOptions.setLoaded(context, "s1", listOf("e1", "e2", "e3"))
        assertEquals(listOf("e1", "e2", "e3"), ShowOptions.loaded(context, "s1"))
        ShowOptions.setLoaded(context, "s1", emptyList())
        assertEquals(emptyList<String>(), ShowOptions.loaded(context, "s1"))
    }
}
