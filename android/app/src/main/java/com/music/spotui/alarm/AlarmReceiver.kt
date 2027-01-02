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
package com.music.spotui.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Hears from Android that the alarm is due, that the phone was restarted (also before anybody has
 * unlocked it), that the app was updated, that the clock or the time zone changed, and that exact
 * alarms are allowed again. In each case [MusicAlarm.check] finds out what has to be done.
 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i(MusicAlarm.TAG, "woken by ${intent.action}")
        AlarmService.stay()
        if (intent.action == MusicAlarm.ACTION_SOON) MusicAlarm.prepare(context) else MusicAlarm.check(context)
        AlarmService.leaveSoon(context)
    }
}
