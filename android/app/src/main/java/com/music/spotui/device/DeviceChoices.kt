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
import android.content.SharedPreferences
import com.music.spotui.play.ChosenList
import org.json.JSONObject

/** What plays when a device connects: [list], or for null what was playing last. */
data class OnConnect(val list: ChosenList?) {
    internal fun text(): String = list?.toJson() ?: RESUME

    internal companion object {
        private const val RESUME = "resume"

        fun of(text: String?): OnConnect? = if (text == RESUME) OnConnect(null) else ChosenList.of(text)?.let(::OnConnect)
    }
}

/**
 * What the listener chose for single audio devices besides their equalizer: what plays when one connects,
 * and how much of the volume the app gives it at most (`spotishit_devices`, part of the settings backup).
 * A device is known by the key of the sound settings, such as `bt:Name`.
 */
object DeviceChoices {
    const val PREFS = "spotishit_devices"

    /** The lowest limit, in percent. It cannot go below, so that a forgotten one is not taken for a fault. */
    const val LOWEST = 10

    /** The value of no limit, and the distance between two limits. */
    const val NO_LIMIT = 100
    const val LIMIT_STEP = 5

    private const val PLAY = "play:"
    private const val LIMIT = "limit:"
    private const val NAME = "name:"

    /** A device with a choice: its key, its name and its kind in the sound settings. */
    class Device(@JvmField val key: String, @JvmField val name: String, @JvmField val kind: Int)

    /** What plays when the device [key] connects, or null for nothing. */
    @JvmStatic
    fun onConnect(context: Context, key: String): OnConnect? = OnConnect.of(prefs(context).getString(PLAY + key, null))

    @JvmStatic
    fun setOnConnect(context: Context, device: Device, choice: OnConnect?) {
        store(context, device, PLAY, choice?.text())
        follow(context)
    }

    /** The limit of the device [key] in percent, as on the desktop, or [NO_LIMIT]. */
    @JvmStatic
    fun limit(context: Context, key: String): Int =
        (prefs(context).all[LIMIT + key] as? String)?.toIntOrNull()?.takeIf { it > 0 }?.coerceIn(LOWEST, NO_LIMIT) ?: NO_LIMIT

    @JvmStatic
    fun setLimit(context: Context, device: Device, percent: Int) =
        store(context, device, LIMIT, percent.coerceIn(LOWEST, NO_LIMIT).takeIf { it != NO_LIMIT }?.toString())

    /** Every device something was chosen for. */
    @JvmStatic
    fun devices(context: Context): List<Device> {
        val prefs = prefs(context)
        return prefs.all.keys.filter { it.startsWith(NAME) }.mapNotNull { entry ->
            val key = entry.removePrefix(NAME)
            runCatching { JSONObject(prefs.getString(entry, null)!!) }.getOrNull()?.let { Device(key, it.optString("name", key), it.optInt("kind")) }
        }
    }

    @JvmStatic
    fun forget(context: Context, key: String) {
        prefs(context).edit().remove(PLAY + key).remove(LIMIT + key).remove(NAME + key).apply()
        follow(context)
    }

    /** Takes every limit away, as part of putting the sound settings back. */
    @JvmStatic
    fun clearLimits(context: Context) = devices(context).forEach { setLimit(context, it, NO_LIMIT) }

    /** Whether music starts for any device. */
    internal fun anyOnConnect(context: Context): Boolean =
        prefs(context).run { all.keys.any { it.startsWith(PLAY) && OnConnect.of(getString(it, null)) != null } }

    /** Has the app hear of connections only while it needs to. Called after every change and after a restored backup. */
    @JvmStatic
    fun follow(context: Context) = AutoplayReceiver.enable(context, anyOnConnect(context))

    private fun store(context: Context, device: Device, kind: String, value: String?) {
        val prefs = prefs(context)
        val edit = prefs.edit()
        if (value == null) edit.remove(kind + device.key) else edit.putString(kind + device.key, value)
        val other = if (kind == PLAY) LIMIT else PLAY
        if (value == null && !prefs.contains(other + device.key)) {
            edit.remove(NAME + device.key)
        } else {
            edit.putString(NAME + device.key, JSONObject().put("name", device.name).put("kind", device.kind).toString())
        }
        edit.apply()
    }

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
