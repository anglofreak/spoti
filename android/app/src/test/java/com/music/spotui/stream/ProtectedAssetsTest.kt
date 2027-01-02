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

package com.music.spotui.stream

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which files of Spotify's answer the player takes for the track it asked for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ProtectedAssetsTest {
    private val asked = "1111111111111111111111"
    private val other = "2222222222222222222222"
    private val low = "a".repeat(40)
    private val high = "b".repeat(40)

    private fun uri(id: String) = "spotify:track:$id"

    /** An answer under [key] about the track [id], which stands in for [linkedFrom] when that is given. */
    private fun answer(key: String, id: String, linkedFrom: String? = null, durationMs: Long = 200_000): JSONObject {
        val files = JSONArray()
            .put(JSONObject().put("file_id", high).put("format", "11"))
            .put(JSONObject().put("file_id", low).put("format", "10"))
        val metadata = JSONObject().put("uri", uri(id)).put("duration", durationMs)
            .put("linked_from_uri", linkedFrom?.let(::uri) ?: JSONObject.NULL)
        val item = JSONObject().put("metadata", metadata).put("manifest", JSONObject().put("file_ids_mp4", files))
        return JSONObject().put("media", JSONObject().put(uri(key), JSONObject().put("item", item)))
    }

    private fun files(answer: JSONObject) = ProtectedAssets.manifest(answer, asked, Drmare.gid(asked), 200_000).map { it.id }

    @Test
    fun theTrackItselfIsTaken() = assertEquals(listOf(low, high), files(answer(asked, asked)))

    @Test
    fun aTrackThatSpotifyPlaysInItsPlaceIsTaken() {
        assertEquals(listOf(low, high), files(answer(other, other, linkedFrom = asked)))
        assertEquals(listOf(low, high), files(answer(asked, other, linkedFrom = asked)))
    }

    @Test
    fun anotherTrackIsNot() {
        assertTrue(files(answer(other, other)).isEmpty())
        assertTrue(files(answer(other, other, linkedFrom = "3333333333333333333333")).isEmpty())
        assertThrows(IllegalStateException::class.java) { files(answer(asked, other)) }
    }

    @Test
    fun aReplacementOfAnotherLengthIsNot() {
        assertThrows(IllegalStateException::class.java) { files(answer(other, other, linkedFrom = asked, durationMs = 260_000)) }
    }
}
