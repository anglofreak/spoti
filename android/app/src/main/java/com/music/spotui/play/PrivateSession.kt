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

package com.music.spotui.play

import android.content.Context
import com.music.spotui.AppContext
import com.music.spotui.connect.ConnectManager
import com.music.spotui.playcount.PlayCountMirror
import com.music.spotui.stream.ThemeStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single switch for Incognito, which Spotify calls a private session. Off by default; when turned
 * on it pauses recording across Replay, scrobbling, Spotify play counts, listening history, recent
 * searches, listening signals and DJ learning, closes Spotify Connect, gives the app grey colours
 * (see [ThemeStore]), and ends on its own after [DURATION_MS] (6 hours). Checked lazily with no background timer.
 */
object PrivateSession {
    /** How long a private session lasts before ending on its own, matching Spotify. */
    const val DURATION_MS = 6L * 60L * 60L * 1000L

    private const val PREFS = "spotishit_private_session"
    private const val KEY_ENDS_AT = "ends_at"

    @Volatile
    private var initialized = false

    @Volatile
    private var endsAtMs = 0L

    @Volatile
    private var app: Context? = null

    internal var clock: () -> Long = System::currentTimeMillis

    private val activeFlow = MutableStateFlow(false)

    /** Observable state for the account menu and external status listeners (such as Discord). */
    val state: StateFlow<Boolean> = activeFlow.asStateFlow()

    /** Reads the stored end time once per process. Safe to call from any thread. */
    @JvmStatic
    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appContext = context.applicationContext ?: context
            app = appContext
            val stored = prefs(appContext).getLong(KEY_ENDS_AT, 0L)
            if (stored > clock()) {
                endsAtMs = stored
                activeFlow.value = true
            } else {
                endsAtMs = 0L
                activeFlow.value = false
                if (stored != 0L) prefs(appContext).edit().remove(KEY_ENDS_AT).apply()
            }
            initialized = true
        }
    }

    /** True while a private session is active and has not passed its 6-hour limit. */
    @JvmStatic
    fun active(): Boolean {
        if (!initialized) {
            AppContext.get()?.let(::init)
        }
        val ends = endsAtMs
        if (ends <= 0L) return false
        if (clock() < ends) return true
        expire()
        return false
    }

    /** Same as [active], ensuring [context] has been initialized first. */
    @JvmStatic
    fun active(context: Context): Boolean {
        init(context)
        return active()
    }

    /** Remaining milliseconds in the active private session, or 0 when off or expired. */
    @JvmStatic
    fun remainingMs(): Long {
        if (!active()) return 0L
        return (endsAtMs - clock()).coerceAtLeast(0L)
    }

    /** Starts or ends the private session and notifies components that mirror playback. */
    @JvmStatic
    fun set(context: Context, on: Boolean) {
        val appContext = context.applicationContext ?: context
        synchronized(this) {
            app = appContext
            initialized = true
            val ends = if (on) clock() + DURATION_MS else 0L
            endsAtMs = ends
            activeFlow.value = on
            val editor = prefs(appContext).edit()
            if (on) editor.putLong(KEY_ENDS_AT, ends) else editor.remove(KEY_ENDS_AT)
            editor.apply()
        }
        if (on) {
            PlayHistory.onPrivateSessionStarted()
        }
        tellOthers(appContext)
    }

    /** The app takes its colours, and the play count page and Spotify Connect stop or start again. */
    private fun tellOthers(context: Context) {
        runCatching { ThemeStore.init(context) }
        runCatching { PlayCountMirror.settingChanged(context) }
        runCatching { ConnectManager.reevaluate() }
    }

    private fun expire() {
        val appContext: Context?
        synchronized(this) {
            if (endsAtMs <= 0L || clock() < endsAtMs) return
            endsAtMs = 0L
            activeFlow.value = false
            appContext = app ?: AppContext.get()
            appContext?.let { prefs(it).edit().remove(KEY_ENDS_AT).apply() }
        }
        appContext?.let(::tellOthers)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Resets in-memory state and clock for unit tests. */
    @JvmStatic
    internal fun resetForTest(context: Context? = null) {
        synchronized(this) {
            clock = System::currentTimeMillis
            endsAtMs = 0L
            activeFlow.value = false
            initialized = false
            val target = context ?: app
            target?.let { prefs(it).edit().clear().commit() }
            app = null
        }
    }
}
