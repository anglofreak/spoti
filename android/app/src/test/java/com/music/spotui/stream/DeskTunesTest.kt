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

import android.content.Context
import android.os.Looper
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskTunesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val song = "4uLU6hMCjMI75M1A2tKUQC"
    private val artist = "0TnOYISbd1XYRBk9myaseg"

    private fun answer() = DeskTunes.answer(context)

    private fun take(event: String, body: String) = DeskTunes.take(context, event, JSONObject(body))

    @Test
    fun whatIsSetHereIsAnswered() {
        Tune.setGain(context, song, -4.5f)
        Tune.setTrim(context, song, 12_000, 90_000)
        Tune.blockTrack(context, song, "Title", true)
        Tune.blockArtist(context, "Some One", true)
        val answer = answer()
        assertEquals("""{"db":-4.5,"start":12000,"end":90000}""", answer.getJSONObject("songs").getJSONObject(song).toString())
        assertEquals("""{"songs":{"$song":"Title"},"artists":{"name=some one":"Some One"}}""", answer.getJSONObject("never").toString())
    }

    @Test
    fun aSongWithoutACatalogIdAndTheSourceStayHere() {
        Tune.setGain(context, "x:title|someone", 3f)
        Tune.setPin(context, song, "direct")
        assertEquals("""{"songs":{},"never":{"songs":{},"artists":{}}}""", answer().toString())
        assertFalse(take("tune", """{"id":"x:title|someone","tune":{"db":3}}"""))
    }

    @Test
    fun aComputersChoiceIsKeptAndTakenBack() {
        assertTrue(take("tune", """{"id":"$song","tune":{"db":20,"start":5000}}"""))
        assertEquals("""{"db":12,"start":5000}""", answer().getJSONObject("songs").getJSONObject(song).toString().replace("12.0", "12"))
        assertTrue(take("tune", """{"id":"$song","tune":null}"""))
        assertEquals(0, answer().getJSONObject("songs").length())
        assertTrue(take("never", """{"kind":"songs","id":"$song","name":"Title"}"""))
        assertTrue(Tune.blockedTrack(context, song))
        assertTrue(take("never", """{"kind":"songs","id":"$song","name":null}"""))
        assertFalse(Tune.blockedTrack(context, song))
        assertFalse(take("never", """{"kind":"albums","id":"$song","name":"x"}"""))
    }

    @Test
    fun anArtistIsKnownByNameHereAndByIdThere() {
        assertTrue(take("never", """{"kind":"artists","id":"$artist","name":"Some One"}"""))
        assertTrue(Tune.blockedArtist(context, "Another, Some One"))
        assertEquals("""{"$artist":"Some One"}""", answer().getJSONObject("never").getJSONObject("artists").toString())
        assertTrue(take("never", """{"kind":"artists","id":"$artist","name":null}"""))
        assertFalse(Tune.blockedArtist(context, "Some One"))
        // The id is remembered for the next time, also when the choice is made on this phone.
        Tune.blockArtist(context, "Some One", true)
        assertEquals("""{"$artist":"Some One"}""", answer().getJSONObject("never").getJSONObject("artists").toString())
        assertTrue(take("never", """{"kind":"artists","id":"name=some one","name":null}"""))
        assertFalse(Tune.blockedArtist(context, "Some One"))
        shadowOf(Looper.getMainLooper()).idle()
    }
}
