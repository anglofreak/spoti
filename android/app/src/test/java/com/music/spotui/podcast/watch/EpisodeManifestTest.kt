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

package com.music.spotui.podcast.watch

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.metrolist.spotify.models.SpotifyEpisodeVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks size selection, URL escaping and DASH manifest generation in [EpisodeManifest]. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodeManifestTest {
    private fun size(id: Int, height: Int, type: String = "mp4", codec: String = "avc1.4d401f", bitrate: Int = height * 1_000) =
        SpotifyEpisodeVideo.Size(id = id, codec = codec, type = type, width = height * 16 / 9, height = height, bitrate = bitrate, frameRate = 30.0)

    private fun sound(id: Int, type: String = "mp4", codec: String = "mp4a.40.2", bitrate: Int = 96_000) =
        SpotifyEpisodeVideo.Sound(id = id, codec = codec, type = type, bitrate = bitrate)

    private fun video(
        sizes: List<SpotifyEpisodeVideo.Size> = listOf(size(1, 360), size(2, 720), size(3, 1080)),
        sounds: List<SpotifyEpisodeVideo.Sound> = listOf(sound(10, bitrate = 64_000), sound(11, bitrate = 128_000)),
        baseUrl: String = "https://video.example/path/",
        opening: String = "init/{{profile_id}}.{{file_type}}",
        part: String = "seg/{{profile_id}}/{{segment_timestamp}}.{{file_type}}",
    ) = SpotifyEpisodeVideo(
        sizes = sizes,
        sounds = sounds,
        partSeconds = 4,
        startMs = 0L,
        endMs = 120_500L,
        baseUrl = baseUrl,
        opening = opening,
        part = part,
    )

    @Test
    fun sizesPrefersH264Mp4FallsBackToWebmAndKeepsSmallestWhenAllExceedLimit() {
        val mixed = video(
            sizes = listOf(
                size(1, 360, "mp4", "avc1.4d401e"),
                size(2, 720, "mp4", "avc1.4d401f"),
                size(3, 1080, "webm", "vp9"),
                size(4, 1080, "mp4", "av01.0.08M.08"),
            ),
        )
        assertEquals(listOf(2, 1), EpisodeManifest.sizes(mixed).map { it.id })
        assertEquals(listOf(1), EpisodeManifest.sizes(mixed, atMost = 480).map { it.id })
        assertEquals("smallest kept when all exceed cap", listOf(1), EpisodeManifest.sizes(mixed, atMost = 240).map { it.id })

        val webmOnly = video(sizes = listOf(size(5, 480, "webm", "vp9"), size(6, 720, "webm", "vp9")))
        assertEquals(listOf(6, 5), EpisodeManifest.sizes(webmOnly).map { it.id })
        assertEquals(listOf(5), EpisodeManifest.sizes(webmOnly, atMost = 360).map { it.id })

        val unsupported = video(sizes = listOf(size(7, 720, "ts", "avc1.4d401f")))
        assertTrue(EpisodeManifest.sizes(unsupported).isEmpty())
    }

    @Test
    fun textEscapesDollarsAndXmlCharactersAndIncludesBestAudioWhenAsked() {
        val v = video(
            baseUrl = "https://cdn.example/\$tok/?a=1&b=2",
            opening = "https://abs.example/i/{{profile_id}}.{{file_type}}?x=1&y=2",
            part = "/seg/{{profile_id}}/{{segment_timestamp}}.{{file_type}}?k=a&m=b",
            sounds = listOf(sound(10, "webm", "opus", 160_000), sound(11, "mp4", "mp4a.40.2", 96_000), sound(12, "mp4", "mp4a.40.2", 128_000)),
        )
        val withoutSound = EpisodeManifest.text(v, EpisodeManifest.sizes(v), sound = false)
        assertTrue(withoutSound.contains("mediaPresentationDuration=\"PT120.500S\""))
        assertTrue(withoutSound.contains("initialization=\"https://abs.example/i/\$RepresentationID\$.mp4?x=1&amp;y=2\""))
        assertTrue(withoutSound.contains("media=\"https://cdn.example/\$\$tok/?a=1&amp;b=2/seg/\$RepresentationID\$/\$Time\$.mp4?k=a&amp;m=b\""))
        assertTrue(!withoutSound.contains("contentType=\"audio\""))

        val withSound = EpisodeManifest.text(v, EpisodeManifest.sizes(v), sound = true)
        assertTrue(withSound.contains("contentType=\"audio\""))
        // Prefers highest-bitrate mp4 sound (id 12) over webm sound (id 10).
        assertTrue(withSound.contains("<Representation id=\"12\" codecs=\"mp4a.40.2\" bandwidth=\"128000\"/>"))
    }

    @Test
    fun ofProducesAParsableDashManifest() {
        val v = video()
        val sizes = EpisodeManifest.sizes(v, atMost = 720)
        val manifest = EpisodeManifest.of(v, sizes, sound = true)
        assertNotNull(manifest)
        assertEquals(120_500L, manifest!!.durationMs)
        val sets = manifest.getPeriod(0).adaptationSets
        assertEquals(2, sets.size)
        val videoSet = sets.first { it.type == C.TRACK_TYPE_VIDEO }
        val audioSet = sets.first { it.type == C.TRACK_TYPE_AUDIO }
        assertEquals(listOf(720, 360), videoSet.representations.map { it.format.height })
        assertEquals(1, audioSet.representations.size)
        assertEquals(128_000, audioSet.representations.single().format.bitrate)

        val videoOnly = EpisodeManifest.of(v, sizes, sound = false)
        assertNotNull(videoOnly)
        assertEquals(1, videoOnly!!.getPeriod(0).adaptationSets.size)
    }
}
