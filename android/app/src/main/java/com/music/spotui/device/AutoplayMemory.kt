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
package com.music.spotui.device

import android.content.Context
import androidx.media3.common.Player

/**
 * When devices were lost and when Android stopped the music for it (`spotishit_device_times`, not part
 * of a backup). It is kept in storage because the app may have ended when the device comes back.
 * Nothing is noted while no device starts music.
 */
internal object AutoplayMemory {
    private const val PREFS = "spotishit_device_times"
    private const val CUT = "cut"
    private const val MOST = 80

    /** Whether this process noted [CUT]. */
    private var cut = false

    /** Whether the player was last told to play. One that is paused already can be stopped once more, with another reason. */
    private var played = false

    /** The device with [address] and [name] was lost. It can come back under another address, and beside another device. */
    fun gone(context: Context, address: String, name: String?) {
        val prefs = prefs(context)
        val edit = prefs.edit()
        // Devices that were lost long ago are forgotten.
        if (prefs.all.size > MOST) edit.clear()
        for (one in listOfNotNull(address, name).filter(String::isNotBlank)) edit.putLong(name(one), System.currentTimeMillis())
        edit.apply()
    }

    /** When a device that is known by one of [names], its addresses or its name, was last lost; 0 for never. */
    fun goneAt(context: Context, vararg names: String): Long =
        names.filter(String::isNotBlank).maxOfOrNull { prefs(context).getLong(name(it), 0L) } ?: 0L

    fun cutAt(context: Context): Long = prefs(context).getLong(CUT, 0L)

    /** The player of the app was started or stopped for [reason], a value of [Player.PlayWhenReadyChangeReason]. */
    fun playChanged(context: Context, plays: Boolean, reason: Int) {
        val before = played
        played = plays
        if (plays) {
            if (cut) prefs(context).edit().remove(CUT).apply()
            cut = false
        } else if (before && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY && DeviceChoices.anyOnConnect(context)) {
            cut = true
            prefs(context).edit().putLong(CUT, System.currentTimeMillis()).apply()
        }
    }

    /** The address and the name themselves are not stored. */
    private fun name(device: String) = "gone:" + Integer.toHexString(device.trim().uppercase().hashCode())

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
