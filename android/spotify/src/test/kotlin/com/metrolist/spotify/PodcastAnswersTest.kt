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

package com.metrolist.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Reads what the catalog says of podcasts: pictures of chapters, trailers and the videos of episodes. */
class PodcastAnswersTest {
    private fun m(build: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(build).toByteArray()
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    private val square = "https://i.scdn.co/image/ab6766630000703b6a8c9e2d3c4b5a6978e1f203"
    private val wide = "https://i.scdn.co/image/ab6772ab000015be6a8c9e2d3c4b5a6978e1f203"

    @Test
    fun aChapterShowsItsOwnPictureAndNotThatOfTheShow() {
        fun picture(url: String) = m { bytes(1, m { string(1, url); varint(2, 640) }) }
        fun chapter(id: String, pictures: ProtoWriter.() -> Unit) = m {
            string(2, "spotify:podcast-chapter:$id")
            bytes(3, m { string(1, "type.googleapis.com/x"); bytes(2, m(pictures)) })
        }
        val answer = m {
            bytes(2, m {
                varint(2, ExtendedMetadata.VISUALS)
                bytes(3, chapter("a") { bytes(1, picture(square)); bytes(2, picture(wide)) })
                bytes(3, chapter("b") { bytes(1, picture(square)) })
            })
        }
        assertEquals(mapOf("spotify:podcast-chapter:a" to wide), PodcastCatalog.picturesIn(answer))
    }

    @Test
    fun aShowNamesItsTrailer() {
        val show = parseGqlShow(json("""{"uri":"spotify:show:s","name":"Show","trailerV2":{"data":{
            "__typename":"Episode","uri":"spotify:episode:t","name":"Meet the show","duration":{"totalMilliseconds":34000},"mediaTypes":["AUDIO"]}}}"""))!!
        assertEquals("t", show.trailer?.id)
        assertEquals(34_000L, show.trailer?.durationMs)
        assertNull(parseGqlShow(json("""{"uri":"spotify:show:s","name":"Show","trailerV2":{"data":null}}"""))!!.trailer)
    }

    private fun video(encrypted: String = "[]") = json("""{"contents":[{"segment_length":4,"encryption_infos":$encrypted,"profiles":[
        {"id":13,"file_type":"mp4","audio_codec":"mp4a.40.2","audio_bitrate":96000,"max_bitrate":97000},
        {"id":2,"file_type":"mp4","video_codec":"avc1.4d401f","video_width":1280,"video_height":720,"video_bitrate":1500000},
        {"id":9,"file_type":"ts","video_codec":"avc1.4d401f","video_width":1280,"video_height":720,"video_bitrate":1500000}]}],
        "start_time_millis":0,"end_time_millis":2152000,"base_urls":["https://video.example/"],
        "initialization_template":"i/{{profile_id}}.mp4","segment_template":"s/{{profile_id}}/{{segment_timestamp}}.mp4"}""")

    @Test
    fun theSizesAndTheSoundOfAVideoAreRead() {
        val video = parseEpisodeVideo(video())!!
        assertEquals(listOf(2), video.sizes.map { it.id })
        assertEquals(720, video.sizes.single().height)
        assertEquals(listOf(13), video.sounds.map { it.id })
        assertEquals(4, video.partSeconds)
        assertEquals(2_152_000L, video.endMs)
    }

    @Test
    fun aVideoWithEncryptedPartsIsNotPlayed() {
        assertNotNull(parseEpisodeVideo(video()))
        assertNull(parseEpisodeVideo(video(encrypted = """[{"key_system":"x"}]""")))
    }

    @Test
    fun picturesInTheShapeOfAVideoComeFromEitherPlace() {
        val identity = """{"visualIdentity":{"sixteenByNineCoverImage":{"image":{"data":{"sources":[{"url":"https://a/1","maxWidth":1280,"maxHeight":720}]}}}}}"""
        val preview = """{"videoPreviewThumbnail":{"imagePreview":{"data":{"sources":[{"url":"https://a/2","width":640,"height":360},{"url":"http://a/3"}]}}}}"""
        assertEquals(listOf(1280), wideImages(json(identity)).map { it.width })
        assertEquals(listOf("https://a/2"), wideImages(json(preview)).map { it.url })
        assertEquals(emptyList<Any>(), wideImages(json("{}")))
    }

    @Test
    fun episodesWithAVideoArePickedOutOfDecoratedItems() {
        val data = json("""{"episodes":[
            {"uri":"spotify:episode:v1","mediaTypes":["AUDIO","VIDEO"]},
            {"uri":"spotify:episode:a1","mediaTypes":["AUDIO"]},
            {"uri":"spotify:chapter:c1","mediaTypes":["VIDEO"]},
            {"uri":"spotify:episode:v2","mediaTypes":["VIDEO"]},
            {"mediaTypes":["VIDEO"]}
        ]}""")
        assertEquals(listOf("v1", "v2"), PodcastCatalog.videosIn(data))
        assertEquals(emptyList<String>(), PodcastCatalog.videosIn(json("{}")))
    }
}
