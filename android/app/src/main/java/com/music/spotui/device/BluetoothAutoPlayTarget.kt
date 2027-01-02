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
 * The device that is waited for follows PixelPlayer
 * (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/main/java/com/pixel/player/data/service/BluetoothAutoPlayTarget.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt). Changed: an output also has its name, by which the listener's
 * choice is found and which stands for the address where Android gives none.
 */
package com.music.spotui.device

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A Bluetooth audio output as Android lists it; some devices come without an address. [isClassic]
 * outputs play over classic Bluetooth (A2DP, calls), the others over Bluetooth LE.
 */
internal data class BluetoothOutput(val id: Int, val address: String, val isClassic: Boolean, val name: String = "") {
    /** The key of the device in the sound settings. */
    val key: String get() = "bt:" + name.trim()

    /** Whether it is at [other]. Android hides all but the end of an address from most apps, as in XX:XX:XX:XX:12:34. */
    fun isAt(other: String?): Boolean = other != null && address.length == other.length &&
        address.indices.all { address[it] == 'X' || address[it].equals(other[it], ignoreCase = true) }
}

/** The Bluetooth outputs for music. One for calls alone plays none. */
internal fun AudioManager.bluetoothOutputs(): List<BluetoothOutput> =
    getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in MUSIC }.map {
        BluetoothOutput(
            id = it.id,
            address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.address else "",
            isClassic = it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            name = it.productName?.toString().orEmpty(),
        )
    }

private val MUSIC = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_HEARING_AID,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
)

/**
 * The Bluetooth device that has just connected: its [address] and [name], the [outputIdsBefore] that
 * were already there when it connected, and whether it connected over Bluetooth LE ([isLowEnergy];
 * false when Android does not tell, before Android 13).
 */
internal class BluetoothAutoPlayTarget(
    private val address: String?,
    private val outputIdsBefore: Set<Int>,
    private val isLowEnergy: Boolean,
    private val name: String? = null,
) {
    /**
     * Waits until Android routes audio to the device, which happens some time after it connects, and
     * returns its output. Null when Android does not, as with a heart rate strap or a tracker.
     */
    suspend fun awaitRoute(timeoutMs: Long, outputs: () -> List<BluetoothOutput>): BluetoothOutput? =
        withTimeoutOrNull(timeoutMs) {
            var output = outputs().firstOrNull(::belongsToDevice)
            while (output == null) {
                delay(POLL_INTERVAL_MS)
                output = outputs().firstOrNull(::belongsToDevice)
            }
            output
        }

    /**
     * LE Audio headsets and hearing aids can play under another address than they connect with, or
     * a hidden one, so an output that was not there before also counts. One that was there does not
     * when a headset playing over classic Bluetooth only got its LE link back, under one address.
     */
    private fun belongsToDevice(output: BluetoothOutput): Boolean =
        // A classic output that names another address belongs to a device that connects at the same time.
        output.id !in outputIdsBefore && !(output.isClassic && output.address.isNotEmpty() && address != null && !output.isAt(address)) ||
            isSame(output) && !(isLowEnergy && output.isClassic)

    private fun isSame(output: BluetoothOutput): Boolean =
        if (output.address.isEmpty()) !name.isNullOrBlank() && output.name == name else output.isAt(address)

    private companion object {
        const val POLL_INTERVAL_MS = 500L
    }
}
