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

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.music.spotui.power.BackgroundUse
import java.time.ZoneId

/**
 * Keeps the alarm planned with Android and starts it when it is due. [check] can be called in any
 * process and as often as one likes: it compares what is stored with the clock and puts right what
 * does not match.
 *
 * While there is no alarm, nothing is planned and [AlarmReceiver] is disabled.
 */
internal object MusicAlarm {
    const val TAG = "SpotishitAlarm"

    /** Android wakes the app for the alarm. */
    const val ACTION_DUE = "com.music.spotui.alarm.DUE"

    /** The same in several steps and not to the minute, for phones that no longer allow the first (see [AlarmRules.approach]). */
    private const val ACTION_LATE = "com.music.spotui.alarm.LATE"

    /** The alarm is due soon: the first song is looked for, so that it is there in time. */
    const val ACTION_SOON = "com.music.spotui.alarm.SOON"

    /** Looks whether the alarm still rings, as it should. */
    private const val ACTION_WATCH = "com.music.spotui.alarm.WATCH"
    private const val WATCH_MS = 60_000L
    private const val AGAIN_MS = 2_000L

    /** Android stops the service of a restricted app when nothing has woken the app for a minute. */
    const val RESTRICTED_WATCH_MS = 45_000L

    /** Rings, puts off or plans the alarm, whatever is due now. */
    fun check(context: Context) {
        val app = context.applicationContext
        var rang = false
        val step = AlarmStore.change(app) { before ->
            rang = before.ringing != 0L
            AlarmRules.look(AlarmStore.plan(app), before, System.currentTimeMillis(), ZoneId.systemDefault())
        }
        // The sound goes first; whatever fails after it does not keep it from ringing.
        if (step.rings) AlarmService.ring(app) else if (rang || !isSoon(step.wakeAt)) AlarmService.end(app)
        carryOut(app, step)
    }

    /** Whether [at] is so near that its music may be looked for already. */
    private fun isSoon(at: Long): Boolean = at - System.currentTimeMillis() in 0..2 * AlarmService.AHEAD

    /** Whether the alarm is due soon, or was due and Android has not said so yet. */
    fun isNear(context: Context): Boolean = next(AlarmStore.state(context)).let { it != 0L && it - System.currentTimeMillis() <= 2 * AlarmService.AHEAD }

    /** The listener chose other music. What was made ready for an alarm that is due soon is looked for again. */
    fun musicChanged(context: Context) {
        val app = context.applicationContext
        val state = AlarmStore.state(app)
        if (state.ringing != 0L || !isSoon(next(state))) return
        AlarmService.end(app)
        AlarmService.prepare(app)
    }

    private fun next(state: AlarmState): Long = AlarmStep(state).wakeAt

    /** The listener puts the ringing alarm off. */
    fun snooze(context: Context) {
        val app = context.applicationContext
        // A second tap, or one on a notification that is about to go, does not put off what has ended.
        carryOut(app, AlarmStore.change(app) { AlarmStep(if (it.ringing == 0L) it else AlarmRules.snooze(it, System.currentTimeMillis())) })
        AlarmNotices.snoozed(app, AlarmStore.state(app).snoozed)
    }

    /** The listener ends the alarm that rings or is put off. [missed]: nobody did, and it ended by itself. */
    fun end(context: Context, missed: Boolean = false) {
        val app = context.applicationContext
        var at = 0L
        val step = AlarmStore.change(app) { before ->
            at = before.done
            AlarmRules.ended(AlarmStore.plan(app), before, System.currentTimeMillis(), ZoneId.systemDefault())
        }
        carryOut(app, step.copy(missed = if (missed) at else 0L))
    }

    private fun carryOut(context: Context, step: AlarmStep) {
        // Both processes can be here at once. What is stored now counts, and not what one of them read before.
        AlarmStore.hold(context) { plan, state ->
            val left = plan.on && !AlarmRules.isOver(plan, state)
            enable(context, left)
            runCatching { wake(context, if (left) next(state) else 0L) }.onFailure { Log.e(TAG, "not planned", it) }
        }
        if (step.state.snoozed == 0L) AlarmNotices.clearSnoozed(context)
        if (step.missed != 0L) AlarmNotices.missed(context, step.missed)
        Log.i(TAG, "planned ${step.wakeAt}, rings ${step.rings}, missed ${step.missed}")
    }

    /**
     * Whether Android lets the app ring at the minute. Android 13 and later always do, because this is
     * an alarm clock; on Android 12 the listener can take it away in the system settings.
     */
    fun isExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** Whether the listener has restricted what the app does in the background. Android then allows it no foreground service. */
    fun isRestricted(context: Context): Boolean = BackgroundUse.restricted(context)

    private fun wake(context: Context, at: Long) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val due = intent(context, ACTION_DUE)
        val late = intent(context, ACTION_LATE)
        val soon = intent(context, ACTION_SOON)
        if (at == 0L) {
            manager.cancel(due)
            manager.cancel(soon)
            manager.cancel(late)
            return
        }
        val exact = isExact(context)
        // Android forgets exact alarms when it takes the permission away, and does not say so.
        if (!exact || Build.VERSION.SDK_INT in Build.VERSION_CODES.S..Build.VERSION_CODES.S_V2) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, AlarmRules.approach(System.currentTimeMillis(), at), late)
        } else {
            manager.cancel(late)
        }
        if (!exact) return
        manager.setAlarmClock(AlarmManager.AlarmClockInfo(at, AlarmNotices.openPage(context)), due)
        if (at - AlarmService.AHEAD > System.currentTimeMillis()) {
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at - AlarmService.AHEAD, soon)
        } else {
            manager.cancel(soon)
        }
    }

    /** Looks for the first song when the alarm is due soon. */
    fun prepare(context: Context) {
        val state = AlarmStore.state(context)
        if (state.ringing == 0L && isSoon(next(state))) AlarmService.prepare(context.applicationContext)
    }

    /**
     * Has Android look in a minute whether the alarm still rings; called again before that, while it does.
     * A restricted app is woken by nothing but an alarm clock. [refused]: Android did not let the service start
     * now, as it does after an alarm, so it is tried again in a moment.
     */
    fun watch(context: Context, restricted: Boolean, refused: Boolean = false) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val at = System.currentTimeMillis() + if (refused) AGAIN_MS else if (restricted) RESTRICTED_WATCH_MS else WATCH_MS
        runCatching {
            if (restricted && isExact(context)) {
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(at, AlarmNotices.openPage(context)), intent(context, ACTION_WATCH))
            } else if (isExact(context)) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(context, ACTION_WATCH))
            else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(context, ACTION_WATCH))
        }.onFailure { Log.w(TAG, "not watched", it) }
    }

    /** Has the process of the alarm look, where this one is not allowed to start its service. */
    fun askAlarmProcess(context: Context) = context.sendBroadcast(Intent(context, AlarmReceiver::class.java).setAction(ACTION_WATCH).addFlags(Intent.FLAG_RECEIVER_FOREGROUND))

    fun endWatch(context: Context) {
        runCatching { context.getSystemService(AlarmManager::class.java).cancel(intent(context, ACTION_WATCH)) }
    }

    private fun intent(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, AlarmReceiver::class.java).setAction(action).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** The receiver hears of restarts, updates and changes of the clock only while there is an alarm. */
    private fun enable(context: Context, on: Boolean) {
        val receiver = ComponentName(context, AlarmReceiver::class.java)
        val wanted = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        runCatching {
            val packages = context.packageManager
            if (packages.getComponentEnabledSetting(receiver) != wanted) {
                packages.setComponentEnabledSetting(receiver, wanted, PackageManager.DONT_KILL_APP)
            }
        }.onFailure { Log.e(TAG, "receiver not switched", it) }
    }
}
