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

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.Socket
import java.util.zip.InflaterInputStream
import org.json.JSONObject

/** A computer for tests: the extension's side of the link over a real connection to this machine. */
internal class TestComputer(port: Int, origin: String? = DeskLink.ORIGIN) : AutoCloseable {
    private val socket = Socket("127.0.0.1", port).apply { soTimeout = 10_000 }
    private val input = DataInputStream(socket.getInputStream().buffered())
    private lateinit var outgoing: DeskCipher
    private lateinit var incoming: DeskCipher
    val status: Int

    init {
        val asked = "GET /v1/link HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" + (origin?.let { "Origin: $it\r\n" } ?: "") + "\r\n"
        socket.getOutputStream().write(asked.toByteArray())
        var line = readLine()
        status = line.split(' ')[1].toInt()
        while (line.isNotEmpty()) line = readLine()
    }

    private fun readLine(): String {
        val line = StringBuilder()
        while (true) when (val char = input.read()) {
            '\r'.code -> Unit
            '\n'.code, -1 -> return line.toString()
            else -> line.append(char.toChar())
        }
    }

    fun send(body: ByteArray, code: Int = 2) {
        val out = ByteArrayOutputStream()
        out.write(0x80 or code)
        if (body.size < 126) out.write(0x80 or body.size) else out.write(byteArrayOf(0xfe.toByte(), (body.size shr 8).toByte(), body.size.toByte()))
        out.write(ByteArray(4))
        out.write(body)
        socket.getOutputStream().write(out.toByteArray())
    }

    /** The next message, or null when the phone closed the connection. */
    private fun read(): ByteArray? {
        val first = input.read()
        if (first < 0 || first and 0x0f == 8) return null
        val size = when (val short = input.readUnsignedByte()) {
            126 -> input.readUnsignedShort()
            127 -> input.readLong().toInt()
            else -> short
        }
        return ByteArray(size).also(input::readFully)
    }

    fun say(message: JSONObject) = send(message.toString().toByteArray(), 1)

    fun hear(): JSONObject? = read()?.let { JSONObject(String(it)) }

    /**
     * Links with the phone. [compare] gets the number shown here once the phone knows it too. With the [secret] of
     * a code this computer proves that it shows it, and [ask]s for the number when the phone has not read it.
     */
    fun link(id: String = "computer", name: String = "Desk", secret: ByteArray? = null, ask: Boolean = false, compare: (String) -> Unit): Pair<String, ByteArray>? {
        val ours = DeskCrypto.Offer()
        val commitment = DeskCrypto.sha256(ours.publicKey, ours.nonce)
        val first = JSONObject().put("t", "pair").put("id", id).put("name", name).put("commit", DeskCrypto.encode(commitment))
        if (secret != null) first.put("scan", DeskCrypto.encode(DeskCrypto.scanProof(secret, commitment)))
        say(if (ask) first.put("ask", true) else first)
        val offer = hear() ?: return null
        check(!offer.has("e")) { offer.getString("e") }
        val theirKey = DeskCrypto.decode(offer.getString("pub"), 65)!!
        val theirNonce = DeskCrypto.decode(offer.getString("nonce"), 32)!!
        say(JSONObject().put("t", "reveal").put("pub", DeskCrypto.encode(ours.publicKey)).put("nonce", DeskCrypto.encode(ours.nonce)))
        if (offer.has("scan")) check(offer.getString("scan") == DeskCrypto.encode(DeskCrypto.offerProof(secret!!, commitment, theirKey, theirNonce)))
        else compare(DeskCrypto.code(ours.publicKey, theirKey, ours.nonce, theirNonce))
        val answer = hear() ?: return null
        check(!answer.has("e")) { answer.getString("e") }
        // The computer's own value comes first in the key, which the phone's half of the same function puts last.
        val key = sharedKey(ours, theirKey, theirNonce)
        check(answer.getString("mac") == DeskCrypto.encode(DeskCrypto.proof(key, "phone", ours.nonce, theirNonce)))
        return answer.getString("pairId") to key
    }

    private fun sharedKey(ours: DeskCrypto.Offer, theirKey: ByteArray, theirNonce: ByteArray): ByteArray =
        DeskCrypto.hkdf(ours.secret(theirKey), ours.nonce + theirNonce, "spotishit-link-pair-v1")

    /** Proves the key and goes on with sealed messages. Returns what the phone refused it with, or null. */
    fun connect(pairId: String, key: ByteArray): String? {
        val ours = DeskCrypto.random(32)
        say(JSONObject().put("t", "hello").put("pairId", pairId).put("nonce", DeskCrypto.encode(ours)))
        val hello = hear() ?: return "closed"
        if (hello.has("e")) return hello.getString("e")
        val theirs = DeskCrypto.decode(hello.getString("nonce"), 32)!!
        if (hello.getString("mac") != DeskCrypto.encode(DeskCrypto.proof(key, "phone", ours, theirs))) return "another phone"
        outgoing = DeskCipher(DeskCrypto.hkdf(key, ours + theirs, "spotishit-link-c2p-v1"))
        incoming = DeskCipher(DeskCrypto.hkdf(key, ours + theirs, "spotishit-link-p2c-v1"))
        say(JSONObject().put("t", "auth").put("mac", DeskCrypto.encode(DeskCrypto.proof(key, "computer", ours, theirs))))
        return null
    }

    fun tell(message: JSONObject) = send(outgoing.seal(byteArrayOf(0) + message.toString().toByteArray()))

    fun piece(id: Int, bytes: ByteArray) =
        send(outgoing.seal(byteArrayOf(2, (id ushr 24).toByte(), (id shr 16).toByte(), (id shr 8).toByte(), id.toByte()) + bytes))

    fun told(): JSONObject? {
        val frame = incoming.open(read() ?: return null)
        val body = frame.copyOfRange(1, frame.size)
        val plain = if (frame[0].toInt() == 1) InflaterInputStream(ByteArrayInputStream(body), java.util.zip.Inflater(true)).readBytes() else body
        return JSONObject(String(plain))
    }

    /** Asks and passes over everything that is told meanwhile. The phone's own questions get an empty answer. */
    fun ask(question: String, body: JSONObject = JSONObject(), id: Int = 900): JSONObject {
        tell(body.put("q", question).put("id", id))
        while (true) {
            val message = told() ?: error("the connection ended")
            if (message.has("q")) tell(JSONObject().put("id", message.getInt("id")).put("r", JSONObject()))
            else if (message.optInt("id") == id && !message.has("ev")) return message
        }
    }

    override fun close() = socket.close()
}
