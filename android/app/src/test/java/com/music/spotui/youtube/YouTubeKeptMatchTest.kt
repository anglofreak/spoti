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
package com.music.spotui.youtube

import android.app.Application
import com.music.spotui.youtube.YouTubeTrackMatch.RecordingResult
import com.music.spotui.youtube.YouTubeTrackMatch.Target
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Which kept answers about a song's YouTube upload count for the clean and the explicit version of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class YouTubeKeptMatchTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val file = File(app.filesDir, "youtube-matches.json")
    private val unmarked = Target("7KXjTSCq5nL1LoYtL7XAwS", "HUMBLE.", "Kendrick Lamar", 177_000L)
    private val explicit = unmarked.copy(explicit = true)
    private val clean = unmarked.copy(explicit = false)

    @Before
    @After
    fun forget() {
        file.delete()
        ReflectionHelpers.setField(YouTubeTrackMatch, "file", null)
        ReflectionHelpers.getField<MutableMap<String, Any>>(YouTubeTrackMatch, "stored").clear()
    }

    private fun upload(id: String, explicit: Boolean?) = JSONObject()
        .put("id", id).put("title", "HUMBLE.").put("artists", "Kendrick Lamar").put("duration", 177_000L).put("kind", "SONG")
        .apply { if (explicit != null) put("explicit", explicit) }

    /** Writes the answer [song] about the song upload, and that no video of the song's length was found. */
    private fun kept(rules: Int, song: JSONObject) {
        val now = System.currentTimeMillis()
        file.writeText(
            JSONObject().put("rules", rules)
                .put("song:${unmarked.trackId}", song.put("at", now).put("explicitChecked", true))
                .put("copy:${unmarked.trackId}", JSONObject().put("id", "").put("at", now).put("explicitChecked", true))
                .toString(),
        )
    }

    private fun result(target: Target, allow: Boolean = false) = runBlocking {
        when (val result = YouTubeTrackMatch.recordingResult(app, target, allow)) {
            is RecordingResult.Found -> result.candidate.videoId
            else -> result.javaClass.simpleName
        }
    }

    /** The song played once from a list that does not say that it is explicit, and its clean upload was kept. */
    @Test
    fun aKeptUploadOfTheOtherVersionIsLookedUpAgain() {
        kept(rules = 5, upload("clean", explicit = false))
        assertEquals("clean", result(unmarked))
        assertEquals("clean", result(clean))
        assertNull(YouTubeTrackMatch.knownSong(explicit))
    }

    /** Matches of the version before are still right; only an explicit song has to be looked up once more. */
    @Test
    fun matchesOfTheVersionBeforeAreKept() {
        kept(rules = 4, upload("song", explicit = null))
        assertEquals("song", result(unmarked))
        assertEquals("song", result(clean))
        assertNull(YouTubeTrackMatch.knownSong(explicit))
    }

    /** The clean upload plays when nothing else is found, also after the app was started again. */
    @Test
    fun theOtherVersionStaysKnownAsTheLastResort() {
        kept(rules = 5, JSONObject().put("id", "").put("fallback", upload("clean", explicit = false)))
        assertEquals("ExplicitMismatch", result(explicit))
        assertEquals("clean", result(explicit, allow = true))
        assertEquals("clean", result(unmarked))
        assertEquals("clean", result(clean))
    }
}
