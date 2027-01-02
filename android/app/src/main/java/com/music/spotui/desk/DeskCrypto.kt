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

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The keys and proofs of the link between this phone and a computer that runs the Spotishit
 * extension for Spicetify. The extension holds the same functions in `src/link/crypto.ts`.
 *
 * Linking: both sides make an EC key pair on P-256. The computer first sends a commitment to its own
 * public key, so neither side can choose a key to fit the other one's. Both then show a six digit
 * number that depends on both keys; the listener compares it and confirms here. With a code that the
 * phone has read from the computer's screen, both prove its random bytes over the same values instead,
 * and nobody has to compare. The shared secret becomes the pair key, which is kept on both devices.
 *
 * Each connection: both sides prove the pair key with an HMAC over two fresh random values, which
 * also give the keys of that connection, one for each direction.
 */
internal object DeskCrypto {
    /** The length of a public key as it is sent: the byte 4, then both coordinates. */
    const val KEY_BYTES = 65
    const val NONCE_BYTES = 32

    private const val COORDINATE_BYTES = 32
    private const val CURVE = "secp256r1"
    private val random = SecureRandom()

    fun random(bytes: Int): ByteArray = ByteArray(bytes).also(random::nextBytes)

    fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** The bytes of [text], or null when it is no Base64 or not [length] bytes long. */
    fun decode(text: String?, length: Int): ByteArray? =
        runCatching { Base64.getUrlDecoder().decode(text.orEmpty()) }.getOrNull()?.takeIf { it.size == length }

    fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run {
        parts.forEach(::update)
        digest()
    }

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach(::update)
        doFinal()
    }

    /** HKDF with SHA-256 for one key of 32 bytes. */
    fun hkdf(secret: ByteArray, salt: ByteArray, info: String): ByteArray =
        hmac(hmac(salt, secret), info.toByteArray(), byteArrayOf(1))

    fun same(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    /** The proof that [side] ("phone" or "computer") knows [pairKey], for the random values of one connection. */
    fun proof(pairKey: ByteArray, side: String, computer: ByteArray, phone: ByteArray): ByteArray =
        hmac(pairKey, "spotishit-link-$side-v1".toByteArray(), computer, phone)

    /**
     * The proof of a computer that it shows the code with the random bytes [secret], which the phone's
     * camera has read. It holds for the [commitment] of one attempt to link.
     */
    fun scanProof(secret: ByteArray, commitment: ByteArray): ByteArray =
        hmac(secret, "spotishit-link-scan-v1".toByteArray(), commitment)

    /** The phone's proof that it has read that code, for the public key and the random value it sends. */
    fun offerProof(secret: ByteArray, commitment: ByteArray, phoneKey: ByteArray, phone: ByteArray): ByteArray =
        hmac(secret, "spotishit-link-offer-v1".toByteArray(), commitment, phoneKey, phone)

    /** The six digits that both devices show while they are being linked. */
    fun code(computerKey: ByteArray, phoneKey: ByteArray, computer: ByteArray, phone: ByteArray): String {
        val digest = sha256("spotishit-link-code-v1".toByteArray(), computerKey, phoneKey, computer, phone)
        val number = ByteBuffer.wrap(digest).int and Int.MAX_VALUE
        return (number % 1_000_000).toString().padStart(6, '0')
    }

    /** The phone's half of linking with one computer. */
    class Offer(private val pair: KeyPair = freshPair(), val nonce: ByteArray = random(NONCE_BYTES)) {
        val publicKey: ByteArray = encodePoint((pair.public as ECPublicKey).w)

        /** The key to keep, from the computer's public key and random value. Fails for a key that is not on the curve. */
        fun pairKey(computerKey: ByteArray, computer: ByteArray): ByteArray =
            hkdf(secret(computerKey), computer + nonce, "spotishit-link-pair-v1")

        internal fun secret(theirKey: ByteArray): ByteArray = KeyAgreement.getInstance("ECDH").run {
            init(pair.private)
            doPhase(decodePoint(theirKey), true)
            generateSecret()
        }
    }

    private fun freshPair(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec(CURVE))
        generateKeyPair()
    }

    private fun encodePoint(point: ECPoint): ByteArray =
        byteArrayOf(4) + coordinate(point.affineX) + coordinate(point.affineY)

    private fun coordinate(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        val from = (bytes.size - COORDINATE_BYTES).coerceAtLeast(0)
        return ByteArray(COORDINATE_BYTES).also { bytes.copyInto(it, COORDINATE_BYTES - (bytes.size - from), from) }
    }

    internal fun decodePoint(raw: ByteArray): ECPublicKey {
        if (raw.size != KEY_BYTES || raw[0].toInt() != 4) throw GeneralSecurityException("not a public key")
        val x = BigInteger(1, raw.copyOfRange(1, 1 + COORDINATE_BYTES))
        val y = BigInteger(1, raw.copyOfRange(1 + COORDINATE_BYTES, KEY_BYTES))
        val curve = AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec(CURVE))
            getParameterSpec(ECParameterSpec::class.java)
        }
        // A point beside the curve could give parts of the private key away.
        val p = (curve.curve.field as ECFieldFp).p
        val right = x.pow(3).add(curve.curve.a.multiply(x)).add(curve.curve.b).mod(p)
        if (x >= p || y >= p || y.multiply(y).mod(p) != right) throw GeneralSecurityException("not on the curve")
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), curve)) as ECPublicKey
    }
}

/**
 * Seals or opens the messages of one direction with AES-256-GCM. The number of a message is its
 * nonce and is not sent, so a message that was changed, repeated or left out cannot be opened.
 */
internal class DeskCipher(key: ByteArray) {
    private val key = SecretKeySpec(key, "AES")
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private var count = 0L

    fun seal(plain: ByteArray): ByteArray = run(Cipher.ENCRYPT_MODE, plain)

    fun open(sealed: ByteArray): ByteArray = run(Cipher.DECRYPT_MODE, sealed)

    private fun run(mode: Int, bytes: ByteArray): ByteArray {
        val nonce = ByteBuffer.allocate(12).putInt(0).putLong(count++).array()
        cipher.init(mode, key, GCMParameterSpec(128, nonce))
        return cipher.doFinal(bytes)
    }
}
