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
package com.music.spotui.stream

import android.content.Context
import android.util.Log

/**
 * Remembers whether the license service refused Direct in this run of the app.
 *
 * A license refusal (HTTP 403 for a track, not a rate limit) is kept for the rest of the process
 * only: after it, [declined] is true and the app offers other sources beside Direct
 * ([com.music.spotui.youtube.BuiltInYouTube]) until Direct starts a song ([noteSuccess]). A new
 * launch tries Direct again, so a temporary refusal never hides Direct for days.
 *
 * [usedLately] reads the last Direct start from the private `spotishit_direct_device` preferences;
 * the older device-wide verdict keys are removed when they are found.
 */
object DirectDeviceVerdict {
    private const val TAG = "SpotishitDirect"
    private const val PREFS = "spotishit_direct_device"
    private const val KEY_STARTED_AT = "started_at"

    /** How long after its last start Direct counts as used ([usedLately]). */
    internal const val USED_LATELY_MS = 3L * 24L * 60L * 60L * 1000L

    /** The time of the last start is written again after this time. */
    private const val STARTED_STEP_MS = 60L * 60L * 1000L

    @Volatile
    private var declinedNow: Boolean = false

    /** Called after a refusal or a first start was recorded, on the thread that reported it. */
    @Volatile
    var onChange: (() -> Unit)? = null

    /** Kept for callers and profiles; Direct is no longer skipped for a device across sessions. */
    @JvmStatic
    fun unavailable(context: Context?): Boolean = false

    /** True once this run of the app saw a license refusal and until Direct starts a song. */
    fun declined(context: Context): Boolean = declinedNow

    /** Records a license refusal for [trackKey] with [reason]; HTTP 429 is ignored. */
    @JvmStatic
    fun noteRefusal(context: Context?, trackKey: String?, reason: String?) {
        val app = context?.applicationContext ?: return
        if (trackKey.isNullOrEmpty() || !isDeviceRefusal(reason)) return
        clearLegacy(prefs(app))
        if (declinedNow) return
        declinedNow = true
        Log.w(TAG, "License refused for $trackKey; Direct stays off for this run until a song starts")
        onChange?.invoke()
    }

    /** Whether Direct started a song in the last [USED_LATELY_MS]. */
    fun usedLately(context: Context): Boolean {
        val since = System.currentTimeMillis() - prefs(context.applicationContext).getLong(KEY_STARTED_AT, 0L)
        return since in 0L..USED_LATELY_MS
    }

    /** Records that Direct started audio, which clears the refusal of this run. */
    @JvmStatic
    fun noteSuccess(context: Context?) {
        val app = context?.applicationContext ?: return
        val prefs = prefs(app)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_STARTED_AT, 0L) !in 0L..STARTED_STEP_MS) {
            prefs.edit().putLong(KEY_STARTED_AT, now).apply()
        }
        if (declinedNow) {
            declinedNow = false
            onChange?.invoke()
        }
    }

    /** True when [reason] describes a license refusal rather than a rate limit. */
    @JvmStatic
    fun isDeviceRefusal(reason: String?): Boolean {
        val text = reason?.lowercase() ?: return false
        if (text.contains("429") || text.contains("too many") || text.contains("rate limit")) return false
        return text.contains("403") && text.contains("license")
    }

    /** Removes the keys of the former device-wide verdict, keeping the last start time. */
    private fun clearLegacy(prefs: android.content.SharedPreferences) {
        val legacy = arrayOf("build", "refused_tracks", "unavailable_until", "declined", "succeeded")
        if (legacy.none { prefs.contains(it) }) return
        val editor = prefs.edit()
        for (key in legacy) editor.remove(key)
        editor.apply()
    }

    private fun prefs(app: Context): android.content.SharedPreferences {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        clearLegacy(prefs)
        return prefs
    }
}
