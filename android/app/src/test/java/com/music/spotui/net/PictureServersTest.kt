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
package com.music.spotui.net

import java.io.IOException
import java.net.SocketTimeoutException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Which server a picture is asked from when one of them cannot be reached. */
class PictureServersTest {
    private val asked = ArrayList<String>()
    private var answer: (String) -> Int = { 200 }

    /** Whether the connection of a server stops before the picture is complete. */
    private var stops: (String) -> Boolean = { false }

    private val client = OkHttpClient.Builder().addInterceptor(PictureServers()).addInterceptor(
        Interceptor { chain ->
            val host = chain.request().url.host
            asked += host
            val code = answer(host)
            if (code == 0) throw SocketTimeoutException(host)
            val source = object : ForwardingSource(Buffer().writeUtf8(host)) {
                override fun read(sink: Buffer, byteCount: Long): Long =
                    if (stops(host)) throw SocketTimeoutException(host) else super.read(sink, byteCount)
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_2).code(code).message("")
                .body(source.buffer().asResponseBody()).build()
        },
    ).build()

    private fun ask(address: String) = client.newCall(Request.Builder().url(address).build()).execute().use { it.code to it.body.string() }

    @Test
    fun anotherServerAnswersAndIsAskedFirstFromThenOn() {
        answer = { if (it == FASTLY) 200 else 0 }
        assertEquals(200 to FASTLY, ask("https://i.scdn.co/image/one"))
        assertEquals(listOf("i.scdn.co", AKAMAI, FASTLY), asked)
        asked.clear()
        assertEquals(200 to FASTLY, ask("https://i.scdn.co/image/two"))
        assertEquals(listOf(FASTLY), asked)
    }

    @Test
    fun aPictureThatStopsHalfwayComesFromAnotherServer() {
        stops = { it == "i.scdn.co" }
        assertEquals(200 to AKAMAI, ask("https://i.scdn.co/image/one"))
    }

    @Test
    fun aMissingPictureAndOtherAddressesAreAskedForOnce() {
        answer = { 404 }
        assertEquals(404, ask("https://i.scdn.co/image/gone").first)
        answer = { 0 }
        assertThrows(IOException::class.java) { ask("https://example.com/image/one") }
        assertEquals(listOf("i.scdn.co", "example.com"), asked)
    }

    @Test
    fun withoutAnyServerTheFirstErrorIsReported() {
        answer = { 0 }
        assertEquals("i.scdn.co", assertThrows(IOException::class.java) { ask("https://i.scdn.co/image/one") }.message)
        answer = { 503 }
        assertEquals(503, ask("https://i.scdn.co/image/one").first)
    }

    private companion object {
        const val AKAMAI = "image-cdn-ak.spotifycdn.com"
        const val FASTLY = "image-cdn-fa.spotifycdn.com"
    }
}
