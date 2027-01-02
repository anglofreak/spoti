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
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** The phone's clock as the link uses it: milliseconds since the phone started, with fractions. */
internal fun linkNow(): Double = SystemClock.elapsedRealtimeNanos() / 1_000_000.0

/**
 * One running connection to a linked computer. Messages are JSON; the first byte of the plain text
 * tells how the rest is to be read. Either side can ask a question (`q` with `id`), answered with
 * `r` or `e` for the same `id`, or tell something (`ev`). Pieces of a file come as they are.
 */
internal class DeskSession(
    val pairId: String,
    private val wire: DeskWire,
    pairKey: ByteArray,
    computer: ByteArray,
    phone: ByteArray,
    private val hangUp: () -> Unit = {},
) {
    /** What the phone answers and takes. Called on the thread that reads, in the order of arrival. */
    interface Peer {
        /** Answers [question] with [reply], now or later. */
        fun asked(session: DeskSession, question: String, body: JSONObject, reply: (Result<JSONObject>) -> Unit)

        fun told(session: DeskSession, event: String, body: JSONObject)
    }

    private val outgoing = DeskCipher(DeskCrypto.hkdf(pairKey, computer + phone, "spotishit-link-p2c-v1"))
    private val incoming = DeskCipher(DeskCrypto.hkdf(pairKey, computer + phone, "spotishit-link-c2p-v1"))
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Any>>()
    private val count = AtomicInteger()

    // What is told leaves in the order in which it happened, and never on the thread of the player,
    // where the system refuses to use the network.
    private val teller = Executors.newSingleThreadExecutor { work -> Thread(work, "SpotishitDeskTell").apply { isDaemon = true } }

    @Volatile
    var open = true
        private set

    /** Whether the computer has asked for the smart playlists. An earlier version does not know them. */
    @Volatile
    var knowsSmart = false

    /** The thread that reads. */
    private var reader: Thread? = null

    /** Reads until the connection ends. */
    fun run(peer: Peer) {
        reader = Thread.currentThread()
        try {
            while (open) {
                val message = wire.read() ?: break
                read(incoming.open(message.bytes ?: break), peer)
            }
        } finally {
            close()
        }
    }

    fun close() {
        if (!open) return
        open = false
        teller.shutdown()
        runCatching { wire.close() }
        runCatching(hangUp)
        val ended = IOException("closed")
        for (id in waiting.keys) waiting.remove(id)?.completeExceptionally(ended)
    }

    private fun read(frame: ByteArray, peer: Peer) {
        if (frame.isEmpty()) return
        val message = when (frame[0].toInt()) {
            CHUNK -> {
                val id = ByteBuffer.wrap(frame, 1, 4).int
                waiting.remove(id)?.complete(frame.copyOfRange(5, frame.size))
                return
            }
            DEFLATED -> JSONObject(String(inflate(frame, 1), Charsets.UTF_8))
            else -> JSONObject(String(frame, 1, frame.size - 1, Charsets.UTF_8))
        }
        val event = message.optString("ev")
        val question = message.optString("q")
        val id = message.optInt("id")
        when {
            event.isNotEmpty() -> peer.told(this, event, message)
            question.isNotEmpty() -> peer.asked(this, question, message) { answer ->
                val reply = JSONObject().put("id", id)
                answer.fold({ reply.put("r", it) }, { reply.put("e", it.message ?: it.javaClass.simpleName) })
                val text = reply.toString()
                // An answer that is ready at once goes back at once, because clocks are set by it.
                if (Thread.currentThread() === reader) write(text) else runCatching { teller.execute { write(text) } }
            }
            message.has("e") -> waiting.remove(id)?.completeExceptionally(IOException(message.optString("e")))
            else -> waiting.remove(id)?.complete(message.optJSONObject("r") ?: JSONObject())
        }
    }

    /** Tells the computer that [event] happened. Any thread; events arrive in the order of these calls. */
    fun post(event: String, body: JSONObject = JSONObject()) {
        val text = body.put("ev", event).toString()
        runCatching { teller.execute { write(text) } }
    }

    /** The same at once, on this thread. */
    fun tell(event: String) = write(JSONObject().put("ev", event).toString())

    private fun write(text: String) {
        if (open) runCatching { send(text) }.onFailure { close() }
    }

    /** Asks the computer [question] and gives its answer. */
    suspend fun ask(question: String, body: JSONObject = JSONObject(), timeoutMs: Long = 6_000L): JSONObject =
        question(question, body, timeoutMs) as? JSONObject ?: throw IOException("not an answer")

    /** Asks for a piece of a file. */
    suspend fun piece(question: String, body: JSONObject, timeoutMs: Long): ByteArray =
        question(question, body, timeoutMs) as? ByteArray ?: throw IOException("not a file")

    private suspend fun question(question: String, body: JSONObject, timeoutMs: Long): Any {
        if (!open) throw IOException("closed")
        val id = count.incrementAndGet()
        val answer = CompletableDeferred<Any>()
        waiting[id] = answer
        try {
            send(body.put("q", question).put("id", id).toString())
            return withTimeoutOrNull(timeoutMs) { answer.await() } ?: throw IOException("no answer")
        } finally {
            waiting.remove(id)
        }
    }

    private fun send(message: String) {
        val plain = message.toByteArray(Charsets.UTF_8)
        val frame = if (plain.size < PACK_FROM) byteArrayOf(PLAIN.toByte()) + plain else byteArrayOf(DEFLATED.toByte()) + deflate(plain)
        // Sealed and sent in one step, because the number of a message is part of its seal.
        synchronized(outgoing) { wire.send(outgoing.seal(frame)) }
    }

    companion object {
        private const val TAG = "DeskSession"
        private const val PLAIN = 0
        private const val DEFLATED = 1
        private const val CHUNK = 2
        private const val PACK_FROM = 1400
        private const val MAX_TEXT_BYTES = 32 * 1024 * 1024

        private fun deflate(plain: ByteArray): ByteArray {
            val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
            try {
                val out = ByteArrayOutputStream(plain.size / 3)
                DeflaterOutputStream(out, deflater).use { it.write(plain) }
                return out.toByteArray()
            } finally {
                deflater.end()
            }
        }

        private fun inflate(frame: ByteArray, from: Int): ByteArray {
            val inflater = Inflater(true)
            try {
                val out = ByteArrayOutputStream(frame.size * 4)
                val buffer = ByteArray(16 * 1024)
                InflaterInputStream(ByteArrayInputStream(frame, from, frame.size - from), inflater).use { packed ->
                    while (true) {
                        val read = packed.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        if (out.size() > MAX_TEXT_BYTES) throw IOException("message too long")
                    }
                }
                return out.toByteArray()
            } finally {
                inflater.end()
            }
        }
    }
}
