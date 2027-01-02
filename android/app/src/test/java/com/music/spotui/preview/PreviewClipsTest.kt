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
package com.music.spotui.preview

import android.app.Application
import com.music.spotui.net.DataMode
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests what is kept of a clip lookup that got no answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PreviewClipsTest {
    private val context = RuntimeEnvironment.getApplication()
    private var before = DataMode.NORMAL

    /**
     * Fails every request before it is sent, so each lookup ends as without a connection. A proxy that
     * does not answer is not enough: a connection that an earlier test left open goes on without it.
     */
    @Before
    fun cutTheConnection() {
        before = DataMode.mode()
        DataMode.set(context, DataMode.OFFLINE)
    }

    @After
    fun restoreTheConnection() = DataMode.set(context, before)

    @Test
    fun aLookupWithoutAConnectionIsNotKeptAsASongWithoutAClip() = runBlocking {
        // An id that no other test looks up: the tests of a process share the results kept in memory.
        val song = ReelItem("previewClipsTestSong01", "Title", "Artist", "Album", "", 200_000, false)
        assertNull(PreviewClips.find(context, song))
        PreviewClips.flush(context)
        val kept = File(context.filesDir, "preview-clips.json").takeIf { it.isFile }?.readText().orEmpty()
        assertFalse(kept.contains(song.id))
    }
}
