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
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.music.spotui.MainActivity
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.SpotuiTheme
import com.music.spotui.ui.window.drawBehindSystemBars

/**
 * The window of the lock screen player (see [LockPlayer]). It stands above the lock screen and never
 * unlocks the phone by itself: a swipe up asks Android for the usual unlock screen, and Back leaves
 * to the lock screen of the phone.
 */
class LockPlayerActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Lang.layOut(this, base)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        window.drawBehindSystemBars()
        WindowCompat.getInsetsController(window, window.decorView).run {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        LockPlayer.opened(this)
        setContent { SpotuiTheme { LockPlayerScreen(onUnlock = { unlock() }, onOpenApp = { unlock { openApp() } }) } }
    }

    override fun onStart() {
        super.onStart()
        LockPlayer.opened(this)
        // The display came back on before the phone was locked, so there is no lock screen to stand on.
        val awake = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == true
        if (awake && !LockPlayer.locked(this)) leave()
    }

    /** Asks Android to unlock the phone, which shows its unlock screen when one is set, and then runs [then]. */
    private fun unlock(then: () -> Unit = {}) {
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard == null || !keyguard.isKeyguardLocked) {
            then()
            leave()
            return
        }
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                then()
                leave()
            }
        })
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /** Closes the page at once, without a motion of its own. */
    internal fun leave() {
        if (isFinishing) return
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
