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

import com.music.spotui.tvsync.TvLanHttp
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64

/**
 * The phone's end of a WebSocket (RFC 6455), over the streams of a request that asked for one. Only
 * what the Spotishit extension uses is supported: text and binary messages without extensions.
 *
 * One thread reads; any thread may send.
 */
internal class DeskWire(input: InputStream, private val output: OutputStream) {
    private val input = DataInputStream(input)

    /** One message, either [text] or [bytes]. */
    class Message(val text: String?, val bytes: ByteArray?)

    /** The next message, or null when the other side closed the connection. */
    fun read(): Message? {
        val whole = ByteArrayOutputStream()
        var kind = 0
        while (true) {
            val first = input.read()
            if (first < 0) return null
            val second = input.readUnsignedByte()
            val length = when (val short = second and 0x7f) {
                126 -> input.readUnsignedShort().toLong()
                127 -> input.readLong()
                else -> short.toLong()
            }
            // Browsers mask everything they send; anything else is no browser.
            if (second and MASKED == 0) throw IOException("unmasked frame")
            if (length < 0 || length + whole.size() > MAX_MESSAGE_BYTES) throw IOException("message too long")
            val mask = ByteArray(4).also(input::readFully)
            val part = ByteArray(length.toInt()).also(input::readFully)
            for (i in part.indices) part[i] = (part[i].toInt() xor mask[i and 3].toInt()).toByte()
            when (val code = first and 0x0f) {
                CLOSE -> {
                    runCatching { send(CLOSE, part.copyOf(minOf(part.size, 2))) }
                    return null
                }
                PING -> send(PONG, part)
                PONG -> Unit
                else -> {
                    if (code != 0) kind = code
                    whole.write(part)
                    if (first and LAST != 0) {
                        val bytes = whole.toByteArray()
                        return if (kind == TEXT) Message(String(bytes, Charsets.UTF_8), null) else Message(null, bytes)
                    }
                }
            }
        }
    }

    fun send(text: String) = send(TEXT, text.toByteArray(Charsets.UTF_8))

    fun send(bytes: ByteArray) = send(BINARY, bytes)

    fun close() = send(CLOSE, byteArrayOf(0x03, 0xe8.toByte()))

    @Synchronized
    private fun send(code: Int, bytes: ByteArray) {
        val size = bytes.size
        val head = when {
            size < 126 -> byteArrayOf((LAST or code).toByte(), size.toByte())
            size < 1 shl 16 -> byteArrayOf((LAST or code).toByte(), 126, (size shr 8).toByte(), size.toByte())
            else -> byteArrayOf(
                (LAST or code).toByte(), 127, 0, 0, 0, 0,
                (size ushr 24).toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte(),
            )
        }
        // In one write, so a short message leaves in one packet.
        output.write(head + bytes)
        output.flush()
    }

    companion object {
        private const val TEXT = 1
        private const val BINARY = 2
        private const val CLOSE = 8
        private const val PING = 9
        private const val PONG = 10
        private const val LAST = 0x80
        private const val MASKED = 0x80
        private const val MAX_MESSAGE_BYTES = 8L * 1024 * 1024
        private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        /** Whether [request] asks to become a WebSocket. */
        fun asked(request: TvLanHttp.Request): Boolean =
            request.header("upgrade").equals("websocket", ignoreCase = true) && request.header("sec-websocket-key") != null

        /** Answers [request] and goes on as a WebSocket. */
        fun accept(request: TvLanHttp.Request, input: InputStream, output: OutputStream): DeskWire {
            val key = request.header("sec-websocket-key").orEmpty() + GUID
            val answer = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(key.toByteArray()))
            output.write(
                ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: $answer\r\n\r\n").toByteArray(),
            )
            output.flush()
            return DeskWire(input, output)
        }
    }
}
