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

package com.music.spotui.lockscreen

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.music.spotui.di.SongPlayer
import java.lang.ref.WeakReference

/**
 * The lock screen player: a page above the lock screen with the clock, the song, its controls and the
 * line being sung ([LockPlayerActivity]).
 *
 * It opens when the display goes off while music plays, so it is there when the display comes on, and
 * closes when the phone is unlocked. Android lets an app open a page from the background only with the
 * "Display over other apps" permission, which the listener gives in the system settings. It is off
 * until the listener switches it on.
 */
object LockPlayer {
    private const val TAG = "LockPlayer"
    private const val PREFS = "spotishit_lockplayer"
    private const val KEY_ON = "on"

    private var owner: Context? = null
    private var receiver: BroadcastReceiver? = null
    private var shown = WeakReference<LockPlayerActivity>(null)

    /** Whether the listener switched it on. */
    fun wanted(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)

    /** Whether Android lets the app open it. */
    fun allowed(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun set(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
        if (!on) close()
    }

    /** Opens the system page on which the listener gives the permission. */
    fun askPermission(context: Context) {
        val page = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(page) }.onFailure { Log.w(TAG, "The permission page did not open", it) }
    }

    /** Follows the display for as long as the playback [service] runs. Main thread. */
    fun attach(service: Context) {
        detach(owner ?: service)
        val display = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> displayOff(context.applicationContext)
                    Intent.ACTION_USER_PRESENT -> close()
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT) }
        runCatching {
            ContextCompat.registerReceiver(service, display, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiver = display
            owner = service
        }
    }

    /** Stops following the display when [service] ends. */
    fun detach(service: Context) {
        if (owner !== service) return
        receiver?.let { runCatching { service.unregisterReceiver(it) } }
        receiver = null
        owner = null
        close()
    }

    private fun displayOff(context: Context) {
        val state = SongPlayer.currentState()
        val plays = state != null && state.playingState.value && state.title.value.isNotBlank()
        // During a call the display goes off at the ear, and the call has the lock screen.
        val calling = (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.mode != AudioManager.MODE_NORMAL
        if (!plays || calling || !wanted(context) || !allowed(context)) {
            close()
            return
        }
        val page = Intent(context, LockPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        runCatching { context.startActivity(page) }.onFailure { Log.w(TAG, "The lock screen player did not open", it) }
    }

    internal fun opened(activity: LockPlayerActivity) {
        shown = WeakReference(activity)
    }

    private fun close() {
        shown.get()?.leave()
        shown = WeakReference(null)
    }

    internal fun locked(context: Context): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true
}
