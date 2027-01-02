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

import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.AEADBadTagException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The phone's half of the link against values that the extension's own `src/link/crypto.ts` computed
 * (`desklink/vectors.json`): the same number, the same keys and the same bytes in both directions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskCryptoTest {
    private val values = JSONObject(javaClass.classLoader!!.getResource("desklink/vectors.json")!!.readText())
    private val connection = values.getJSONObject("connection")

    private fun bytes(name: String, from: JSONObject = values): ByteArray = Base64.getUrlDecoder().decode(from.getString(name))

    private fun list(rows: JSONArray): List<ByteArray> = List(rows.length()) { Base64.getUrlDecoder().decode(rows.getString(it)) }

    private fun offer(): DeskCrypto.Offer {
        val keys = KeyFactory.getInstance("EC")
        val pair = KeyPair(DeskCrypto.decodePoint(bytes("phonePublic")), keys.generatePrivate(PKCS8EncodedKeySpec(bytes("phonePrivate"))))
        return DeskCrypto.Offer(pair, bytes("phoneNonce"))
    }

    @Test
    fun bothSidesShowTheSameNumberAndKeepTheSameKey() {
        val offer = offer()
        assertArrayEquals(bytes("phonePublic"), offer.publicKey)
        assertArrayEquals(bytes("commitment"), DeskCrypto.sha256(bytes("computerPublic"), bytes("computerNonce")))
        assertEquals(values.getString("code"), DeskCrypto.code(bytes("computerPublic"), offer.publicKey, bytes("computerNonce"), offer.nonce))
        val pairKey = offer.pairKey(bytes("computerPublic"), bytes("computerNonce"))
        assertArrayEquals(bytes("pairKey"), pairKey)
        assertArrayEquals(bytes("accepted"), DeskCrypto.proof(pairKey, "phone", bytes("computerNonce"), offer.nonce))
    }

    @Test
    fun theProofsOfAScannedCodeAreTheSame() {
        val secret = bytes("secret")
        assertArrayEquals(bytes("scanProof"), DeskCrypto.scanProof(secret, bytes("commitment")))
        assertArrayEquals(bytes("offerProof"), DeskCrypto.offerProof(secret, bytes("commitment"), bytes("phonePublic"), bytes("phoneNonce")))
    }

    @Test
    fun theProofsOfAConnectionAreTheSame() {
        val computer = bytes("computerNonce", connection)
        val phone = bytes("phoneNonce", connection)
        assertArrayEquals(bytes("phoneProof", connection), DeskCrypto.proof(bytes("pairKey"), "phone", computer, phone))
        assertArrayEquals(bytes("computerProof", connection), DeskCrypto.proof(bytes("pairKey"), "computer", computer, phone))
        assertFalse(DeskCrypto.same(bytes("phoneProof", connection), bytes("computerProof", connection)))
    }

    private fun cipher(way: String) =
        DeskCipher(DeskCrypto.hkdf(bytes("pairKey"), bytes("computerNonce", connection) + bytes("phoneNonce", connection), "spotishit-link-$way-v1"))

    @Test
    fun messagesOfTheComputerAreOpenedInTheirOrder() {
        val sent = connection.getJSONObject("fromComputer")
        val opened = cipher("c2p").let { cipher -> list(sent.getJSONArray("sealed")).map(cipher::open) }
        assertEquals(3, opened.size)
        list(sent.getJSONArray("plain")).zip(opened).forEach { (plain, open) -> assertArrayEquals(plain, open) }
    }

    @Test
    fun messagesOfThePhoneAreSealedAsTheComputerExpects() {
        val sent = connection.getJSONObject("fromPhone")
        val sealed = cipher("p2c").let { cipher -> list(sent.getJSONArray("plain")).map(cipher::seal) }
        assertEquals(2, sealed.size)
        list(sent.getJSONArray("sealed")).zip(sealed).forEach { (theirs, ours) -> assertArrayEquals(theirs, ours) }
    }

    @Test
    fun aRepeatedChangedOrMissingMessageIsNotOpened() {
        val sealed = list(connection.getJSONObject("fromComputer").getJSONArray("sealed"))
        cipher("c2p").let { cipher ->
            cipher.open(sealed[0])
            assertThrows(AEADBadTagException::class.java) { cipher.open(sealed[0]) }
        }
        assertThrows(AEADBadTagException::class.java) { cipher("c2p").open(sealed[1]) }
        val changed = sealed[0].copyOf().also { it[3] = (it[3] + 1).toByte() }
        assertThrows(AEADBadTagException::class.java) { cipher("c2p").open(changed) }
        assertThrows(AEADBadTagException::class.java) { cipher("p2c").open(sealed[0]) }
    }

    @Test
    fun aKeyBesideTheCurveIsRefused() {
        val beside = bytes("computerPublic").also { it[64] = (it[64] + 1).toByte() }
        assertThrows(java.security.GeneralSecurityException::class.java) { offer().pairKey(beside, bytes("computerNonce")) }
        assertThrows(java.security.GeneralSecurityException::class.java) { offer().pairKey(ByteArray(65), bytes("computerNonce")) }
    }

    @Test
    fun onlyTextOfTheRightLengthIsRead() {
        val nonce = DeskCrypto.random(DeskCrypto.NONCE_BYTES)
        assertArrayEquals(nonce, DeskCrypto.decode(DeskCrypto.encode(nonce), 32))
        assertNull(DeskCrypto.decode(DeskCrypto.encode(nonce), 31))
        assertNull(DeskCrypto.decode("not Base64!", 32))
        assertNull(DeskCrypto.decode(null, 32))
        assertTrue(DeskCrypto.encode(nonce).none { it in "+/=" })
    }

    @Test
    fun theNumberAlwaysHasSixDigits() {
        repeat(200) {
            val code = DeskCrypto.code(DeskCrypto.random(65), DeskCrypto.random(65), DeskCrypto.random(32), DeskCrypto.random(32))
            assertTrue(code, Regex("\\d{6}").matches(code))
        }
    }
}
