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
import com.music.spotui.hide.TasteProfile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The DJ does not choose by plays that are left out of the taste profile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DjTasteTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = DjStore(context)

    @Before
    fun setUp() {
        store.history.parentFile?.mkdirs()
        store.history.delete()
        store.file("djplays.tsv").delete()
        TasteProfile.set(context, "spotify:track:three", false)
    }

    @After
    fun tearDown() = setUp()

    private fun line(n: Int, id: String, end: String = "") = "${n}000\t$id\t$n\t200000\t190000\tTitle\tArtist\tAlbum$end\n"

    @Test
    fun playsThatAreLeftOutAreNotRead() {
        store.history.writeText(line(1, "one") + line(2, "two", "\tx") + line(3, "three"))
        assertEquals(listOf("one", "three"), store.plays().map { it.sid })
        // The DJ keeps its own note of the same play, which does not bring it back.
        store.recordDjPlay(DjPlay(2_000, "two", 200_000, 190_000, "Title", "Artist", "Album", DjPlay.SOURCE_DJ, DjPlanner.LANE_KEYS[0]))
        assertEquals(listOf("one", "three"), store.plays().map { it.sid })
        TasteProfile.set(context, "spotify:track:three", true)
        assertEquals(listOf("one"), store.plays().map { it.sid })
    }
}
