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

package com.music.spotui.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.music.spotui.BuildConfig
import com.music.spotui.MainActivity
import com.music.spotui.R
import com.music.spotui.data.api.HomeCache
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.music.spotui.stream.Lang
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import com.music.spotui.webengine.SiteCookies

/**
 * What the app says and offers when Spotify no longer accepts the saved login
 * ([com.music.spotui.data.api.SpotifyTokenProvider.sessionRefused]): one line and the way to the
 * sign-in. Music from other sources and everything saved on the phone go on without it.
 */
object SpotifyAgain {
    /** The line that pages, Spotify Catchup and the message use. */
    const val SIGNED_OUT = "Spotify signed you out"

    /** The sites that keep a Spotify login in the app's web views. */
    val HOSTS = listOf("open.spotify.com", "accounts.spotify.com", "www.spotify.com")

    /** Set on the intent of the notification, which opens the sign-in. */
    const val EXTRA_LOG_IN = "com.music.spotui.extra.LOG_IN"

    private const val CHANNEL_ID = "spotify_account"
    private const val NOTIFICATION_ID = 0x5A11
    private const val PREFERENCES = "spotify_again"
    private const val KEY_NAMED = "named"

    private val main = Handler(Looper.getMainLooper())

    /** Whether the message was shown, or is not needed because the listener is on the way to the sign-in. */
    internal var told = false

    /**
     * Spotify just refused the saved login. An open app says it over whatever page is shown; otherwise a
     * notification does, once for each login.
     */
    fun refused(context: Context) {
        if (BuildConfig.IS_TV) return
        main.post { say(context) }
    }

    private fun say(context: Context) {
        val open = (AppWindow.activity() as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
        val route = AppWindow.nav()?.currentDestination?.route
        when {
            !open -> notify(context)
            // The app is still starting: its first page, or the way out of it, comes in a moment.
            route == null -> main.postDelayed({ say(context) }, 1_000L)
            route != Routes.Login.route -> tell()
        }
    }

    /** Spotify accepts the login, or the listener is on the way to another one. */
    fun accepted(context: Context) {
        told = false
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).run {
            if (contains(KEY_NAMED)) edit().remove(KEY_NAMED).apply()
        }
    }

    private fun notify(context: Context) {
        val saved = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val login = HomeCache.accountOwner(context)
        if (saved.getString(KEY_NAMED, null) == login) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, Lang.t("Account"), NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_LOG_IN, true)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_new_release)
                .setContentTitle(Lang.t(SIGNED_OUT))
                .setContentText(Lang.t("Log in"))
                .setContentIntent(PendingIntent.getActivity(context, NOTIFICATION_ID, open, flags))
                .setAutoCancel(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .build(),
        )
        saved.edit().putString(KEY_NAMED, login).apply()
    }

    /**
     * Opens the sign-in over the current page. The web views still hold the login that Spotify
     * refuses, and the sign-in would take it over at once, so it is removed there first.
     */
    fun logIn() {
        val nav = AppWindow.nav() ?: return
        accepted(nav.context)
        told = true
        SiteCookies.forget(HOSTS)
        nav.navigate(Routes.Login.route) { launchSingleTop = true }
    }

    /** Says it once in each process, for a page that still shows what was loaded earlier. */
    fun tell() {
        if (told) return
        told = true
        AppNotice.show(SIGNED_OUT, AppNoticeKind.WARNING, 10_000L, "Log in") { logIn() }
    }
}
