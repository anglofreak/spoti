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
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONObject

/**
 * The words of the alarm in the listener's language. They lie beside its time, because the tables of
 * the languages and the chosen language cannot be read before the phone is unlocked for the first time.
 */
internal data class AlarmWords(
    val alarm: String = "Alarm",
    val snooze: String = "Snooze",
    val stop: String = "Stop",
    val missed: String = "Missed alarm",
    /** With {} in the place of a time. */
    val until: String = "Snoozed until {}",
    /** The accent colour of the app. */
    val accent: Int = 0xFFFF5364.toInt(),
)

/**
 * Where the alarm is kept: in device-protected storage, which can be read after a restart although
 * nobody has unlocked the phone. Only the time, the days, the words of the buttons and what became of
 * the alarm lie there; what it plays is in [AlarmMusic].
 *
 * Two processes use these files. The app writes the plan, both write the state, one at a time.
 */
internal object AlarmStore {
    private const val TAG = "SpotishitAlarm"
    private const val PLAN = "alarm-plan.json"

    /** The same once more, for when the first cannot be read. */
    private const val SPARE = "alarm-plan-2.json"
    private const val STATE = "alarm-state.json"
    private const val LOCK = "alarm.lock"

    /** How long the other process is waited for. An alarm that is due does not depend on it. */
    private const val PATIENCE_MS = 2_000L

    /** A [state] that could not be written, for example because the storage is full, and what is [stored] instead. */
    private class Unwritten(val stored: AlarmState, val state: AlarmState)

    /** It counts until one can be written, here or by the other process. */
    private var unwritten: Unwritten? = null

    /** Whether only this process knows what became of the alarm. */
    val isUnwritten: Boolean get() = synchronized(this) { unwritten != null }

    /** Whether there ever was an alarm on this phone. */
    fun exists(context: Context): Boolean = listOf(PLAN, SPARE).any { File(folder(context), it).exists() }

    fun plan(context: Context): AlarmPlan = readPlan(context)?.let { json ->
        AlarmPlan(json.optBoolean("on"), json.optInt("minute").coerceIn(0, 24 * 60 - 1), json.optInt("days") and AlarmPlan.EVERY_DAY, json.optLong("setAt"))
    } ?: AlarmPlan()

    fun words(context: Context): AlarmWords {
        val usual = AlarmWords()
        val json = readPlan(context)?.optJSONObject("words") ?: return usual
        fun word(name: String, usual: String) = json.optString(name).ifBlank { usual }
        return AlarmWords(
            word("alarm", usual.alarm), word("snooze", usual.snooze), word("stop", usual.stop), word("missed", usual.missed), word("until", usual.until),
            json.optInt("accent", usual.accent),
        )
    }

    /** Writes [plan] and [words]. Returns false when that failed. */
    fun save(context: Context, plan: AlarmPlan, words: AlarmWords): Boolean {
        val named = JSONObject().put("alarm", words.alarm).put("snooze", words.snooze).put("stop", words.stop)
            .put("missed", words.missed).put("until", words.until).put("accent", words.accent)
        val json = JSONObject().put("on", plan.on).put("minute", plan.minute).put("days", plan.days).put("setAt", plan.setAt).put("words", named)
        if (!write(context, PLAN, json)) return false
        // An older one would be worse than none.
        if (!write(context, SPARE, json)) File(folder(context), SPARE).delete()
        return true
    }

    private fun readPlan(context: Context): JSONObject? = read(context, PLAN) ?: read(context, SPARE)

    fun state(context: Context): AlarmState = synchronized(this) { known(readState(context)) }

    private fun known(stored: AlarmState): AlarmState = unwritten?.takeIf { it.stored == stored }?.state ?: stored

    /** Replaces the state by what [step] makes of it. The other process waits meanwhile. */
    fun change(context: Context, step: (AlarmState) -> AlarmStep): AlarmStep = synchronized(this) {
        locked(context) {
            val stored = readState(context)
            val next = step(known(stored))
            if (next.state != stored) unwritten = if (write(context, STATE, json(next.state))) null else Unwritten(stored, next.state)
            next
        }
    }

    /** Runs [work] with the plan and the state as they are now, while the other process changes neither. */
    fun <T> hold(context: Context, work: (AlarmPlan, AlarmState) -> T): T = synchronized(this) {
        locked(context) { work(plan(context), known(readState(context))) }
    }

    private fun readState(context: Context): AlarmState = read(context, STATE)?.run {
        AlarmState(optLong("plan"), optLong("planned"), optLong("done"), optLong("ringing"), optLong("snoozed"))
    } ?: AlarmState()

    private fun json(state: AlarmState): JSONObject = JSONObject().put("plan", state.plan).put("planned", state.planned)
        .put("done", state.done).put("ringing", state.ringing).put("snoozed", state.snoozed)

    /** Runs [work] while no other process changes the files; without the lock when it cannot be had. */
    private inline fun <T> locked(context: Context, work: () -> T): T {
        val file = runCatching { RandomAccessFile(File(folder(context), LOCK), "rw") }.getOrNull()
        val lock = runCatching { file?.channel?.let(::lock) }.getOrNull()
        try {
            return work()
        } finally {
            runCatching { lock?.release() }
            runCatching { file?.close() }
        }
    }

    /** The lock, or null when a process that hangs or was put to sleep by Android keeps it. */
    private fun lock(channel: FileChannel): FileLock? {
        val end = System.nanoTime() + PATIENCE_MS * 1_000_000
        while (true) {
            channel.tryLock()?.let { return it }
            if (System.nanoTime() >= end) {
                Log.w(TAG, "the other process keeps the files")
                return null
            }
            Thread.sleep(20)
        }
    }

    private fun read(context: Context, name: String): JSONObject? {
        val file = File(folder(context), name)
        if (!file.exists()) return null
        return try {
            JSONObject(file.readText())
        } catch (error: Exception) {
            Log.w(TAG, "$name cannot be read", error)
            null
        }
    }

    /** Writes the file beside the old one, which it replaces in one step, so that a phone that goes off meanwhile keeps one of them. */
    private fun write(context: Context, name: String, json: JSONObject): Boolean = try {
        val folder = folder(context)
        val written = File(folder, "$name.new")
        FileOutputStream(written).use { out ->
            out.write(json.toString().toByteArray())
            out.fd.sync()
        }
        Files.move(written.toPath(), File(folder, name).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        true
    } catch (error: Exception) {
        Log.w(TAG, "$name cannot be written", error)
        false
    }

    private fun folder(context: Context): File = context.createDeviceProtectedStorageContext().filesDir

    /** Forgets everything; used by unit tests. */
    internal fun forgetForTest(context: Context) {
        unwritten = null
        for (name in listOf(PLAN, SPARE, STATE, LOCK)) File(folder(context), name).delete()
    }
}
