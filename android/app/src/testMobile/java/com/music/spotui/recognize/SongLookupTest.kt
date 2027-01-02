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
package com.music.spotui.recognize

import android.app.Application
import com.music.spotui.recognize.LookupAnswer.Why
import com.music.spotui.wear.SongRecognition
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What is read from the service's answer, and what the watch is told of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SongLookupTest {
    private val fingerprint = "data:audio/vnd.shazam.sig;base64,AAAA"

    @Test
    fun `the answer of the service`() {
        val text = """{"matches":[{"id":"1"}],"track":{"title":"Toxic","subtitle":"Britney Spears","isrc":"USJI10301017",
            "images":{"coverart":"https://a/400.jpg","coverarthq":"https://a/800.jpg"},
            "sections":[{"type":"LYRICS"},{"type":"SONG","metadata":[{"title":"Album","text":"In The Zone"},{"title":"Label","text":"Jive"}]}]}}"""
        assertEquals(LookupAnswer.Match(NamedSong("Toxic", "Britney Spears", "In The Zone", "USJI10301017", "https://a/800.jpg")), TagService.parse(text))
        assertEquals(LookupAnswer.Match(NamedSong("Toxic", "")), TagService.parse("""{"track":{"title":"Toxic"}}"""))
        assertEquals(LookupAnswer.NoMatch, TagService.parse("""{"matches":[]}"""))
        assertEquals(LookupAnswer.NoMatch, TagService.parse("""{"track":{"subtitle":"x"}}"""))
    }

    @Test
    fun `an answer that is no song and no refusal is the service's fault, not the connection's`() {
        for (text in listOf("<!DOCTYPE html><html><body>Sign in</body></html>", "", "[]")) assertEquals(text, LookupAnswer.Failed(Why.SERVICE), TagService.parse(text))
        val nulls = """{"track":{"title":"Toxic","subtitle":null,"isrc":null,"images":{"coverart":null,"coverarthq":null},"sections":null}}"""
        assertEquals(LookupAnswer.Match(NamedSong("Toxic", "")), TagService.parse(nulls))
        assertEquals(LookupAnswer.NoMatch, TagService.parse("""{"track":null}"""))
        assertEquals(LookupAnswer.NoMatch, TagService.parse("""{"track":{"title":null}}"""))
    }

    @Test
    fun `the watch gets the replies that it knows`() {
        fun reply(answer: LookupAnswer) = SongRecognition.recognize(fingerprint, 5_000, { uri, ms -> answer.also { assertEquals(fingerprint to 5_000L, uri to ms) } })
        assertEquals("""{"match":false}""", reply(LookupAnswer.NoMatch).toString())
        val found = reply(LookupAnswer.Match(NamedSong("T", "A", "B", "I", "")))
        assertEquals("""{"match":true,"title":"T","artist":"A","album":"B","isrc":"I","cover":""}""", found.toString())
        assertEquals("Too many tries. Wait a minute and try again.", reply(LookupAnswer.Failed(Why.TOO_MANY)).getString("error"))
        assertEquals("The recognition service is not answering", reply(LookupAnswer.Failed(Why.SERVICE)).getString("error"))
        assertEquals("Your phone could not reach the recognition service", reply(LookupAnswer.Failed(Why.UNREACHABLE)).getString("error"))
        assertEquals("Not a fingerprint", SongRecognition.recognize("https://x", 5_000, { _, _ -> error("asked") }).getString("error"))
    }
}
