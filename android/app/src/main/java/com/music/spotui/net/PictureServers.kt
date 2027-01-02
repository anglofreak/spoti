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
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Asks another server for a picture of the catalog when the first one does not answer.
 *
 * The service names one of three servers in the address of a picture, and each of them has every picture
 * under the same path. They belong to two networks, and some connections reach only one of these. The
 * server that answered in place of another is asked first from then on. A picture that is not there
 * (404) is on none of them.
 */
internal class PictureServers : Interceptor {
    @Volatile
    private var answering: String? = null

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (url.host !in SERVERS || request.method != "GET" || !url.encodedPath.startsWith("/image/")) return chain.proceed(request)
        val first = answering ?: url.host
        var failure: IOException? = null
        var refusal: Response? = null
        for (server in listOf(first) + (SERVERS - first)) {
            try {
                val answer = chain.proceed(request.newBuilder().url(url.newBuilder().host(server).build()).build())
                // A connection can also stop in the middle of a picture, so it is read to its end here.
                val whole = answer.newBuilder().body(answer.body.use { it.bytes().toResponseBody(it.contentType()) }).build()
                if (whole.isSuccessful || whole.code == 404) {
                    if (server != first) answering = server
                    return whole
                }
                refusal = whole
            } catch (error: IOException) {
                if (chain.call().isCanceled()) throw error
                failure = failure ?: error
            }
        }
        return refusal ?: throw failure!!
    }

    private companion object {
        val SERVERS = listOf("i.scdn.co", "image-cdn-ak.spotifycdn.com", "image-cdn-fa.spotifycdn.com")
    }
}
