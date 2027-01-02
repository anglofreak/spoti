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
package com.music.spotui.drive

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.plugin.api.PluginContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests Google Drive pre-upload size estimates across quality tiers, saved songs, downloads, and free space. */
class DriveSizeEstimateTest {

    private fun song(id: String, durationMs: Int) = SongsModel(
        id = id.hashCode() and Int.MAX_VALUE,
        title = "Song $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "https://open.spotify.com/track/$id",
        spotifyTrackId = id,
        durationMs = durationMs,
    )

    @Test
    fun estimatesFromDurationsAndQualitySkippingAlreadyInDrive() {
        val a = song("1111111111111111111111", 200_000) // 200 s
        val b = song("2222222222222222222222", 240_000) // 240 s (already in Drive)
        val c = song("3333333333333333333333", 160_000) // 160 s
        val dupA = song("1111111111111111111111", 200_000)

        // At 320 kbps: 360 s * 320_000 / 8 = 14,400,000 bytes.
        val result320 = DriveSizeEstimate.compute(
            songs = listOf(a, b, c, dupA),
            tier = "320",
            alreadyInDrive = setOf(b.spotifyTrackId),
            realSizes = emptyMap(),
            freeBytes = 10L * DriveStore.GB,
        )
        assertEquals(2, result320.songCount)
        assertEquals(14_400_000L, result320.bytes)
        assertEquals(10L * DriveStore.GB, result320.freeBytes)

        // At Lossless (900 kbps): 360 s * 900_000 / 8 = 40,500,000 bytes.
        val resultLossless = DriveSizeEstimate.compute(
            songs = listOf(a, b, c),
            tier = PluginContract.Quality.LOSSLESS,
            alreadyInDrive = setOf(b.spotifyTrackId),
            realSizes = emptyMap(),
            freeBytes = null,
        )
        assertEquals(40_500_000L, resultLossless.bytes)
    }

    @Test
    fun usesRealDownloadFileSizeWhenKnown() {
        val a = song("aaaaaaaaaaaaaaaaaaaaaa", 200_000)
        val b = song("bbbbbbbbbbbbbbbbbbbbbb", 200_000)
        val realBytes = 31_457_280L // 30 MB actual FLAC download

        val result = DriveSizeEstimate.compute(
            songs = listOf(a, b),
            tier = "320",
            alreadyInDrive = emptySet(),
            realSizes = mapOf(a.spotifyTrackId to realBytes),
            freeBytes = null,
        )
        val expectedB = DriveCopy.usualBytes("320", 200_000)
        assertEquals(realBytes + expectedB, result.bytes)
    }

    @Test
    fun labelsFormatEstimateAndOptionalFreeSpace() {
        val fourPointTwoGb = (4.2 * DriveStore.GB).toLong()
        val elevenPointThreeGb = (11.3 * DriveStore.GB).toLong()

        val withFree = DriveSizeEstimate.Result(bytes = fourPointTwoGb, songCount = 400, freeBytes = elevenPointThreeGb)
        assertEquals("About 4.2 GB", DriveSizeEstimate.shortLabel(withFree))
        assertEquals("About 4.2 GB · 11.3 GB free", DriveSizeEstimate.fullLabel(withFree))

        val withoutFree = DriveSizeEstimate.Result(bytes = fourPointTwoGb, songCount = 400, freeBytes = null)
        assertEquals("About 4.2 GB", DriveSizeEstimate.fullLabel(withoutFree))

        val nothingLeft = DriveSizeEstimate.Result(bytes = 0L, songCount = 0, freeBytes = elevenPointThreeGb)
        assertNull(DriveSizeEstimate.shortLabel(nothingLeft))
        assertNull(DriveSizeEstimate.fullLabel(nothingLeft))
        assertTrue(DriveSizeEstimate.shortLabel(null) == null)
    }
}
