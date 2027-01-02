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

package com.music.spotui.desk

import android.os.SystemClock
import com.music.spotui.tvsync.TvLanHttp
import java.io.OutputStream
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap

/**
 * Files that a linked computer may read. Each has an address with a random part of 128 bits, which
 * the computer gets over the encrypted link, so other devices on the network cannot name it. The
 * file itself goes over plain HTTP, because the player inside Spotify's desktop app reads it.
 */
internal object DeskMedia {
    const val PATH = "/v1/m/"

    /** Writes the wanted part of a file, headers included, in answer to a request with [range]. */
    fun interface Source {
        fun write(range: String?, headOnly: Boolean, output: OutputStream)
    }

    private class Entry(val pairId: String, val source: Source) {
        var usedAtMs = SystemClock.elapsedRealtime()
    }

    private const val MAX = 200
    private const val KEPT_MS = 6 * 3_600_000L
    private const val READ_MS = 90_000

    // In the order of use, the oldest first.
    private val entries = LinkedHashMap<String, Entry>(64, 0.75f, true)

    /** The path under which the computer of [pairId] can read [source]. */
    fun offer(pairId: String, source: Source): String = synchronized(entries) {
        val now = SystemClock.elapsedRealtime()
        val old = entries.values.iterator()
        while (old.hasNext()) if (now - old.next().usedAtMs > KEPT_MS || entries.size >= MAX) old.remove() else break
        val token = DeskCrypto.encode(DeskCrypto.random(16))
        entries[token] = Entry(pairId, source)
        PATH + token
    }

    /** Takes back every address that the computer of [pairId] was given. */
    fun forget(pairId: String) = synchronized(entries) {
        entries.values.removeAll { it.pairId == pairId }
        Unit
    }

    fun serve(socket: Socket, request: TvLanHttp.Request, output: OutputStream) {
        val open = Shared(output)
        if (request.method == "OPTIONS") return TvLanHttp.writeResponse(open, 204, reason = "No Content", extraHeaders = ASKED_FIRST)
        val entry = synchronized(entries) {
            entries[request.path.removePrefix(PATH)]?.also { it.usedAtMs = SystemClock.elapsedRealtime() }
        }
        if (entry == null || request.method != "GET" && request.method != "HEAD") {
            return TvLanHttp.writeResponse(open, 404, contentType = "text/plain")
        }
        socket.soTimeout = READ_MS
        entry.source.write(request.header("range"), request.method == "HEAD", open)
        open.flush()
    }

    private val ASKED_FIRST = mapOf(
        "Access-Control-Allow-Methods" to "GET, HEAD",
        "Access-Control-Allow-Headers" to "Range",
        "Access-Control-Allow-Private-Network" to "true",
        "Access-Control-Max-Age" to "86400",
    )

    /** Adds the headers with which only Spotify's desktop app may read the answer. Headers of an answer come in one piece. */
    internal class Shared(private val output: OutputStream) : OutputStream() {
        private var started = false

        override fun write(value: Int) = output.write(value)

        override fun write(bytes: ByteArray, from: Int, length: Int) {
            if (started) return output.write(bytes, from, length)
            started = true
            val lineEnd = (from until from + length).firstOrNull { bytes[it] == '\n'.code.toByte() } ?: return output.write(bytes, from, length)
            output.write(bytes, from, lineEnd + 1 - from)
            output.write(HEADERS)
            output.write(bytes, lineEnd + 1, from + length - lineEnd - 1)
        }

        override fun flush() = output.flush()

        override fun close() = output.close()
    }

    private val HEADERS = (
        "Access-Control-Allow-Origin: ${DeskLink.ORIGIN}\r\n" +
            "Access-Control-Expose-Headers: Content-Length, Content-Range\r\n" +
            "Vary: Origin\r\n"
        ).toByteArray(StandardCharsets.ISO_8859_1)
}
