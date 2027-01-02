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

import android.content.Context
import com.music.spotui.BuildConfig
import com.music.spotui.bedtime.Bedtime
import com.music.spotui.play.ChosenList
import com.music.spotui.stream.Lang
import com.music.spotui.stream.ThemeStore
import com.music.spotui.threads.Workers
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the listener chose for the alarm (`spotishit_alarm`, part of the settings backup). When it rings
 * is written once more to [AlarmStore], where it can be read before the phone was unlocked.
 */
object AlarmSettings {
    const val PREFS = "spotishit_alarm"
    private const val LIST = "list"

    /** The place of the accent in a palette. */
    private const val ACCENT = 8

    /** The alarm as the app shows it: also until when it is put off, or 0, and whether it rings. */
    internal data class Now(val plan: AlarmPlan, val list: ChosenList, val snoozed: Long = 0L, val rings: Boolean = false)

    /** What the listener sets goes before what [follow] copies at the same moment. */
    private val lock = Any()
    private val state = MutableStateFlow<Now?>(null)
    private val worker by lazy { Workers.single("Spoti-alarm") }

    internal fun state(context: Context): StateFlow<Now?> {
        now(context)
        return state.asStateFlow()
    }

    internal fun now(context: Context): Now = state.value ?: read(context).also { state.value = it }

    /** What the alarm plays. */
    fun list(context: Context): ChosenList = ChosenList.of(prefs(context).getString(LIST, null)) ?: ChosenList.LIKED

    /**
     * Stores [plan] and has Android wake the app for it. Returns false when it could not be stored, as
     * with a full storage; the alarm then stays as it was.
     */
    internal fun set(context: Context, plan: AlarmPlan): Boolean {
        val words = words(context)
        synchronized(lock) {
            val set = plan.copy(setAt = System.currentTimeMillis())
            if (!AlarmStore.save(context, set, words)) return false
            prefs(context).edit().putBoolean("on", set.on).putInt("minute", set.minute).putInt("days", set.days).putLong("setAt", set.setAt).apply()
            state.value = Now(set, list(context))
        }
        MusicAlarm.check(context)
        return true
    }

    fun choose(context: Context, list: ChosenList) {
        prefs(context).edit().putString(LIST, list.toJson()).apply()
        state.value = now(context).copy(list = list)
        MusicAlarm.musicChanged(context)
    }

    /**
     * Called when the app starts, when it is left, as its language or colours can have changed, and after a backup was restored:
     * writes the plan where the alarm reads it, and plans it again, as Android forgets it when the app is
     * force-stopped. Does nothing on a phone that never had an alarm.
     */
    @JvmStatic
    fun follow(context: Context) {
        val app = context.applicationContext
        if (BuildConfig.IS_TV || !AlarmStore.exists(app) && !prefs(app).contains("on")) return
        worker.execute {
            val words = words(app)
            synchronized(lock) {
                val plan = read(app).also { state.value = it }.plan
                val before = AlarmStore.plan(app)
                if (plan != before || words != AlarmStore.words(app)) AlarmStore.save(app, plan, words)
                if (plan != before) AlarmStore.change(app) { known ->
                    AlarmStep(if (plan.on && known.plan == plan.setAt) known else AlarmRules.begin(plan, System.currentTimeMillis(), ZoneId.systemDefault()))
                }
            }
            MusicAlarm.check(app)
        }
    }

    /** The accent of the listener's theme, which may not be in use yet when the app has just started. */
    private fun accent(context: Context): Int =
        runCatching { ThemeStore.palette(ThemeStore.current(context))[ACCENT] }.getOrDefault(AlarmWords().accent)

    private fun words(context: Context) = AlarmWords(
        Lang.t("Alarm"), Lang.t("Snooze"), Lang.t("Stop"), Lang.t("Missed alarm"), Lang.t("Snoozed until {}"), accent(context),
    )

    private fun read(context: Context): Now {
        val prefs = prefs(context)
        val plan = AlarmPlan(
            on = prefs.getBoolean("on", false),
            minute = prefs.getInt("minute", Bedtime.now(context).to).coerceIn(0, 24 * 60 - 1),
            days = prefs.getInt("days", 0) and AlarmPlan.EVERY_DAY,
            setAt = prefs.getLong("setAt", 0L),
        )
        if (!plan.on) return Now(plan, list(context))
        val kept = AlarmStore.state(context).takeIf { it.plan == plan.setAt } ?: AlarmState()
        // A single alarm that has rung is off. That is kept here too, as the state that tells it is cleared with it.
        if (!AlarmRules.isOver(plan, kept)) return Now(plan, list(context), kept.snoozed, kept.ringing != 0L)
        prefs.edit().putBoolean("on", false).apply()
        return Now(plan.copy(on = false), list(context))
    }

    /** Looks again what became of the alarm meanwhile. */
    internal fun refresh(context: Context) {
        state.value = read(context)
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Runs [then] after everything that [follow] began; used by unit tests. */
    internal fun afterWork(then: Runnable) = worker.execute(then)

    /** Reads everything again; used by unit tests. */
    internal fun resetForTest() {
        state.value = null
    }
}
