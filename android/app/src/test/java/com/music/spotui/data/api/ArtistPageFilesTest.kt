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
package com.music.spotui.data.api

import android.app.Application
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistEvent
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.SongsModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks the artist pages kept in files for a visit without a connection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArtistPageFilesTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val folder = File(context.cacheDir, "artist-pages")

    @Before
    fun empty() {
        folder.deleteRecursively()
    }

    private fun page(id: String) = ArtistOverviewModel(
        id = id,
        name = "Artist",
        monthlyListeners = 5,
        topTracks = listOf(ArtistTrackUi(SongsModel(1, "Song", "Album", "Artist", "", "", "track"), 12)),
        discography = listOf(AlbumsModel(1, "Artist", "", "Release", "2024")),
        events = listOf(ArtistEvent("e", "Title", "2027-04-11T17:00+10:00", "City", "Venue")),
    )

    @Test
    fun aKeptPageComesBackWhole() {
        ArtistPageFiles.write(context, page("3YQKmKGau1PzlVlkL1iodx"))
        assertEquals(page("3YQKmKGau1PzlVlkL1iodx"), ArtistPageFiles.read(context, "3YQKmKGau1PzlVlkL1iodx"))
        assertNull(ArtistPageFiles.read(context, "6XYvaoDGE0VmRt83Jss9Sn"))
    }

    @Test
    fun aDamagedFileIsRemoved() {
        folder.mkdirs()
        val file = File(folder, "3YQKmKGau1PzlVlkL1iodx").apply { writeText("not a page") }
        assertNull(ArtistPageFiles.read(context, file.name))
        assertTrue(!file.exists())
    }

    @Test
    fun onlySixtyPagesAreKept() {
        repeat(63) { ArtistPageFiles.write(context, page("artist%06d".format(it))) }
        assertEquals(60, folder.listFiles()?.size)
    }

    @Test
    fun aNameThatIsNoIdIsNotAFile() {
        ArtistPageFiles.write(context, page("../../outside"))
        assertNull(folder.listFiles())
        assertNull(ArtistPageFiles.read(context, "../../outside"))
    }
}
