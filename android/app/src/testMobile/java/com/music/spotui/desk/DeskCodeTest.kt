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

import com.music.spotui.tvsync.TvPairingUri
import com.music.spotui.tvsync.ui.ScannedCode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the scanner reads from the code of a computer and from that of a TV. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DeskCodeTest {
    private val secret = ByteArray(16) { (it * 17).toByte() }
    private val text = "spotishit://pc-link?v=1&s=" + DeskCrypto.encode(secret)

    @Test
    fun theCodeOfAComputerHoldsItsSecretAndItsName() {
        val code = DeskCode.parse("$text&name=B%C3%BCro%20PC")!!
        assertArrayEquals(secret, code.secret)
        assertEquals("Büro PC", code.name)
        assertEquals("", DeskCode.parse(text)!!.name)
        assertEquals("Büro PC", DeskCode.parse(" SPOTI://PC-LINK?s=${DeskCrypto.encode(secret)}&name=B%C3%BCro%20PC\n")!!.name)
    }

    @Test
    fun anythingElseIsNoCode() {
        for (other in listOf(null, "", "https://example.org", "spotishit://pc-link", "spotishit://pc-link?v=1&s=", "spotishit://pc-link?s=AAAA", "$text=", "spotishit://other?s=" + DeskCrypto.encode(secret))) {
            assertNull(other, DeskCode.parse(other))
        }
    }

    @Test
    fun theScannerTellsTheTwoCodesApart() {
        assertTrue(ScannedCode.parse(text) is ScannedCode.Computer)
        val tv = ScannedCode.parse(TvPairingUri("192.168.1.20", 47892, "123456", "c2VjcmV0", "TV", "tv").toUriString())
        assertEquals("192.168.1.20", (tv as ScannedCode.Tv).uri.host)
        assertNull(ScannedCode.parse("https://example.org"))
    }
}
