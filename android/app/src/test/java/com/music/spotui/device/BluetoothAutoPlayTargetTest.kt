/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from PixelPlayer
 * (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/test/java/com/pixel/player/data/service/BluetoothAutoPlayTargetTest.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt), for JUnit 4 and with devices that have no address.
 */
package com.music.spotui.device

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BluetoothAutoPlayTargetTest {
    private val headphones = BluetoothOutput(id = 7, address = "AA:BB:CC:DD:EE:FF", isClassic = true, name = "Headphones")
    private val leHeadset = headphones.copy(isClassic = false)

    /** A device that connects while an output with the id of [headphones] is there. */
    private fun target(address: String, isLowEnergy: Boolean, name: String? = null) =
        BluetoothAutoPlayTarget(address, outputIdsBefore = setOf(headphones.id), isLowEnergy = isLowEnergy, name = name)

    @Test
    fun `an output that was there before starts music only when it belongs to the device`() = runBlocking {
        suspend fun route(address: String, isLowEnergy: Boolean, output: BluetoothOutput, name: String? = null) =
            target(address, isLowEnergy, name).awaitRoute(TIMEOUT_MS) { listOf(output) }

        // Android may route to the headphones before it reports the connection.
        assertNotNull(route("aa:bb:cc:dd:ee:ff", isLowEnergy = false, headphones))
        assertNotNull(route(leHeadset.address, isLowEnergy = true, leHeadset))

        // A sensor.
        assertNull(route("11:22:33:44:55:66", isLowEnergy = true, headphones))
        // Paused headphones that only get their LE link back.
        assertNull(route(headphones.address, isLowEnergy = true, headphones))

        // Android 8 names no addresses, so the name decides.
        assertNotNull(route(headphones.address, isLowEnergy = false, headphones.copy(address = ""), "Headphones"))
        assertNull(route("11:22:33:44:55:66", isLowEnergy = false, headphones.copy(address = ""), "Watch"))
        assertNull(route("11:22:33:44:55:66", isLowEnergy = false, headphones.copy(address = "", name = "")))
    }

    @Test
    fun `an LE Audio headset that hides its address counts once its output appears`() = runBlocking {
        val headset = BluetoothOutput(id = 9, address = "", isClassic = false, name = "Buds")
        var asked = 0
        val output = target("11:22:33:44:55:66", isLowEnergy = true).awaitRoute(TIMEOUT_MS) {
            if (++asked < 3) listOf(headphones) else listOf(headphones, headset)
        }
        assertEquals(headset, output)
        assertEquals(3, asked)
    }

    @Test
    fun `a watch that connects beside the headphones is not taken for them`() = runBlocking {
        suspend fun route(address: String, output: BluetoothOutput) =
            BluetoothAutoPlayTarget(address, outputIdsBefore = emptySet(), isLowEnergy = false).awaitRoute(TIMEOUT_MS) { listOf(output) }
        assertNull(route("11:22:33:44:55:66", headphones))
        assertNotNull(route("aa:bb:cc:dd:ee:ff", headphones))
        // Android hides the beginning of the address from most apps.
        val hidden = headphones.copy(address = "XX:XX:XX:XX:EE:FF")
        assertNotNull(route("aa:bb:cc:dd:ee:ff", hidden))
        assertNull(route("11:22:33:44:55:66", hidden))
    }

    private companion object {
        const val TIMEOUT_MS = 1_200L
    }
}
