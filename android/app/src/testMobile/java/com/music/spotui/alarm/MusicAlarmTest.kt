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
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.music.spotui.play.ChosenList
import com.music.spotui.smart.SmartPlaylists
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** The alarm as it is stored and as Android is asked for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34], application = Application::class)
class MusicAlarmTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val alarms get() = shadowOf(context.getSystemService(AlarmManager::class.java))
    private val folder get() = context.createDeviceProtectedStorageContext().filesDir

    @Before
    @After
    fun clear() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        context.getSharedPreferences(AlarmSettings.PREFS, 0).edit().clear().commit()
        AlarmStore.forgetForTest(context)
        AlarmSettings.resetForTest()
        MusicAlarm.check(context)
    }

    private fun actions(): Set<String?> = alarms.scheduledAlarms.map { shadowOf(it.operation).savedIntent.action }.toSet()

    private fun receiver() = context.packageManager.getComponentEnabledSetting(ComponentName(context, AlarmReceiver::class.java))

    /** An alarm in three hours, on every day. */
    private fun later(): AlarmPlan {
        val time = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(ZoneId.systemDefault()).plusHours(3)
        return AlarmPlan(on = true, minute = time.hour * 60 + time.minute, days = AlarmPlan.EVERY_DAY)
    }

    @Test
    fun `without an alarm nothing is planned and nothing listens`() {
        AlarmStore.forgetForTest(context)
        AlarmSettings.follow(context)
        settle()
        assertEquals(emptySet<String>(), actions())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, receiver())
        assertFalse(AlarmStore.exists(context))
        assertNull(shadowOf(context as Application).nextStartedService)
    }

    @Test
    fun `an alarm is planned as an alarm clock and gone when it is turned off`() {
        assertTrue(AlarmSettings.set(context, later()))
        val clock = alarms.scheduledAlarms.single { it.alarmClockInfo != null }
        assertEquals(AlarmStore.state(context).planned, clock.triggerAtMs)
        assertEquals(MusicAlarm.ACTION_DUE, shadowOf(clock.operation).savedIntent.action)
        assertTrue(MusicAlarm.ACTION_SOON in actions())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, receiver())
        // Ringing it again and again changes nothing.
        val before = actions()
        MusicAlarm.check(context)
        assertEquals(before, actions())
        AlarmSettings.set(context, AlarmSettings.now(context).plan.copy(on = false))
        assertEquals(emptySet<String>(), actions())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, receiver())
    }

    @Test
    @Config(sdk = [34])
    fun `without the permission for exact alarms a less exact one stays`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        AlarmSettings.set(context, later())
        assertEquals(setOf("com.music.spotui.alarm.LATE"), actions())
        // The listener gives it again.
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        MusicAlarm.check(context)
        assertEquals(setOf(MusicAlarm.ACTION_DUE, MusicAlarm.ACTION_SOON), actions())
    }

    @Test
    fun `it rings, is put off and ends`() {
        AlarmSettings.set(context, later())
        AlarmStore.change(context) { AlarmStep(it.copy(planned = System.currentTimeMillis() - 1)) }
        MusicAlarm.check(context)
        assertTrue(AlarmStore.state(context).ringing != 0L)
        assertEquals(AlarmService.RING, shadowOf(context as Application).nextStartedService.action)
        MusicAlarm.snooze(context)
        val state = AlarmStore.state(context)
        assertEquals(0L, state.ringing)
        assertEquals(state.snoozed, alarms.scheduledAlarms.single { it.alarmClockInfo != null }.triggerAtMs)
        MusicAlarm.end(context)
        assertEquals(AlarmState(plan = state.plan, planned = AlarmStore.state(context).planned, done = state.done), AlarmStore.state(context))
        assertTrue(AlarmStore.state(context).planned > System.currentTimeMillis())
    }

    @Test
    fun `turning it off while it rings ends the ringing`() {
        AlarmSettings.set(context, later())
        AlarmStore.change(context) { AlarmStep(it.copy(planned = System.currentTimeMillis() - 1)) }
        MusicAlarm.check(context)
        AlarmSettings.set(context, AlarmSettings.now(context).plan.copy(on = false))
        assertEquals(AlarmState(), AlarmStore.state(context))
        assertEquals(AlarmService::class.java.name, shadowOf(context as Application).nextStoppedService.component?.className)
        assertEquals(emptySet<String>(), actions())
    }

    @Test
    fun `a single alarm that has rung is off`() {
        AlarmSettings.set(context, later().copy(days = 0))
        AlarmStore.change(context) { AlarmStep(it.copy(planned = System.currentTimeMillis() - 1)) }
        MusicAlarm.check(context)
        AlarmSettings.refresh(context)
        assertTrue("it still rings", AlarmSettings.now(context).plan.on)
        MusicAlarm.end(context)
        AlarmSettings.refresh(context)
        assertFalse(AlarmSettings.now(context).plan.on)
        assertEquals(emptySet<String>(), actions())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, receiver())
        // It stays off however often the app is left and started.
        repeat(3) {
            AlarmSettings.follow(context)
            settle()
            AlarmSettings.refresh(context)
            assertFalse(AlarmSettings.now(context).plan.on)
        }
        assertEquals(emptySet<String>(), actions())
    }

    @Test
    fun `a restored backup is planned and one without an alarm ends it`() {
        val plan = later()
        context.getSharedPreferences(AlarmSettings.PREFS, 0).edit()
            .putBoolean("on", true).putInt("minute", plan.minute).putInt("days", plan.days).putLong("setAt", 5L)
            .putString("list", ChosenList(ChosenList.Kind.RADIO, "station", "Morning").toJson()).commit()
        AlarmSettings.follow(context)
        settle()
        assertTrue(MusicAlarm.ACTION_DUE in actions())
        assertEquals("Morning", AlarmSettings.now(context).list.name)
        context.getSharedPreferences(AlarmSettings.PREFS, 0).edit().clear().commit()
        AlarmSettings.follow(context)
        settle()
        assertEquals(emptySet<String>(), actions())
        assertFalse(AlarmStore.plan(context).on)
    }

    @Test
    fun `one damaged file changes nothing, and the app writes them anew when all are`() {
        AlarmSettings.set(context, later())
        val at = AlarmStore.state(context).planned
        File(folder, "alarm-plan.json").writeText("{\"on\":tru")
        File(folder, "alarm-state.json").writeText("")
        MusicAlarm.check(context)
        assertEquals(at, alarms.scheduledAlarms.single { it.alarmClockInfo != null }.triggerAtMs)
        File(folder, "alarm-plan-2.json").writeText("")
        MusicAlarm.check(context)
        assertEquals(emptySet<String>(), actions())
        // The app still knows the alarm and puts it right when it starts.
        AlarmSettings.resetForTest()
        AlarmSettings.follow(context)
        settle()
        assertTrue(MusicAlarm.ACTION_DUE in actions())
    }

    @Test
    fun `impossible values in the files are put right`() {
        File(folder, "alarm-plan.json").writeText("{\"on\":true,\"minute\":99999,\"days\":-1,\"setAt\":3}")
        assertEquals(AlarmPlan(true, 24 * 60 - 1, AlarmPlan.EVERY_DAY, 3L), AlarmStore.plan(context))
        assertEquals(AlarmWords(), AlarmStore.words(context))
    }

    @Test
    fun `changes from several sides are not lost`() {
        val ready = CountDownLatch(1)
        val threads = List(4) {
            Thread {
                ready.await()
                repeat(25) { AlarmStore.change(context) { state -> AlarmStep(state.copy(done = state.done + 1)) } }
            }.apply { start() }
        }
        ready.countDown()
        threads.forEach { it.join(20_000) }
        assertEquals(100L, AlarmStore.state(context).done)
    }

    @Test
    fun `a state that cannot be written still counts`() {
        AlarmSettings.set(context, later())
        val file = File(folder, "alarm-state.json")
        file.delete()
        // A folder in the place of the new file cannot be written.
        File(folder, "alarm-state.json.new").mkdirs()
        AlarmStore.change(context) { AlarmStep(it.copy(ringing = 7L)) }
        assertEquals(7L, AlarmStore.state(context).ringing)
        // Stop was pressed. The process that alone knows of it does not end.
        AlarmStore.change(context) { AlarmStep(AlarmState(done = 7L)) }
        assertFalse(AlarmService.mayLeave(context, 0L))
        AlarmStore.change(context) { AlarmStep(it.copy(ringing = 7L)) }
        File(folder, "alarm-state.json.new").deleteRecursively()
        AlarmStore.change(context) { AlarmStep(it) }
        assertTrue("written as soon as that works again", file.exists())
        assertEquals(7L, AlarmStore.state(context).ringing)
    }

    /** The app and the alarm are two processes, and the storage was full when the app set the alarm. */
    @Test
    fun `an alarm whose state could not be written rings at its time`() {
        AlarmSettings.set(context, later())
        File(folder, "alarm-state.json").writeText("{\"plan\":1,\"planned\":2}")
        val now = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(ZoneId.systemDefault())
        AlarmStore.save(context, AlarmPlan(true, now.hour * 60 + now.minute, AlarmPlan.EVERY_DAY, now.minusHours(1).toInstant().toEpochMilli()), AlarmWords())
        AlarmReceiver().onReceive(context, Intent(MusicAlarm.ACTION_DUE))
        assertTrue(AlarmStore.state(context).ringing != 0L)
    }

    @Test
    fun `what the other process wrote counts more than what could not be written here`() {
        AlarmSettings.set(context, later())
        File(folder, "alarm-state.json.new").mkdirs()
        AlarmStore.change(context) { AlarmStep(it.copy(ringing = 7L)) }
        File(folder, "alarm-state.json.new").deleteRecursively()
        File(folder, "alarm-state.json").writeText("{\"plan\":3,\"done\":4}")
        assertEquals(AlarmState(plan = 3L, done = 4L), AlarmStore.state(context))
        AlarmStore.change(context) { AlarmStep(it) }
        assertEquals(AlarmState(plan = 3L, done = 4L), AlarmStore.state(context))
    }

    @Test
    fun `a second tap on Snooze does not bring back an alarm that has ended`() {
        AlarmSettings.set(context, later())
        AlarmStore.change(context) { AlarmStep(it.copy(planned = System.currentTimeMillis() - 1)) }
        MusicAlarm.check(context)
        MusicAlarm.end(context)
        MusicAlarm.snooze(context)
        assertEquals(0L, AlarmStore.state(context).snoozed)
    }

    @Test
    fun `an alarm that is turned off while it is made ready takes its music along`() {
        val soon = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(ZoneId.systemDefault()).plusMinutes(2)
        AlarmSettings.set(context, later().copy(minute = soon.hour * 60 + soon.minute))
        while (shadowOf(context as Application).nextStoppedService != null) Unit
        MusicAlarm.check(context)
        assertNull("it is made ready", shadowOf(context as Application).nextStoppedService)
        AlarmSettings.choose(context, ChosenList(ChosenList.Kind.ALBUM, "1", "Other"))
        assertEquals(AlarmService::class.java.name, shadowOf(context as Application).nextStoppedService?.component?.className)
        assertEquals(AlarmService.PREPARE, shadowOf(context as Application).nextStartedService?.action)
        AlarmSettings.set(context, AlarmSettings.now(context).plan.copy(on = false))
        assertEquals(AlarmService::class.java.name, shadowOf(context as Application).nextStoppedService?.component?.className)
    }

    @Test
    fun `the process of the alarm does not end while an alarm can need it`() {
        assertTrue(AlarmService.mayLeave(context, 0L))
        // Android had put the process to sleep, and something has just woken it.
        assertFalse(AlarmService.mayLeave(context, 60_000L))
        val now = System.currentTimeMillis()
        AlarmStore.change(context) { AlarmStep(AlarmState(planned = now + 3 * 60 * 60_000L)) }
        assertTrue(AlarmService.mayLeave(context, 0L))
        for (at in listOf(now + 60_000L, now - 1_000L)) {
            AlarmStore.change(context) { AlarmStep(AlarmState(planned = at)) }
            assertFalse(AlarmService.mayLeave(context, 0L))
        }
        AlarmStore.change(context) { AlarmStep(AlarmState(planned = now + 3 * 60 * 60_000L, ringing = now)) }
        assertFalse(AlarmService.mayLeave(context, 0L))
    }

    @Test
    fun `the page knows until when it is put off`() {
        AlarmSettings.set(context, later().copy(days = 0))
        AlarmStore.change(context) { AlarmStep(it.copy(planned = System.currentTimeMillis() - 1)) }
        MusicAlarm.check(context)
        AlarmSettings.refresh(context)
        assertTrue(AlarmSettings.now(context).rings)
        MusicAlarm.snooze(context)
        AlarmSettings.refresh(context)
        assertEquals(AlarmStore.state(context).snoozed, AlarmSettings.now(context).snoozed)
        assertTrue(AlarmSettings.now(context).plan.on)
    }

    @Test
    fun `the receiver answers restarts and changes of the clock`() {
        AlarmSettings.set(context, later())
        context.getSystemService(AlarmManager::class.java).let { manager -> alarms.scheduledAlarms.toList().forEach { manager.cancel(it.operation!!) } }
        assertEquals(emptySet<String>(), actions())
        AlarmReceiver().onReceive(context, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        assertTrue(MusicAlarm.ACTION_DUE in actions())
    }

    @Test
    fun `a smart playlist is known by its id`() {
        val list = ChosenList(ChosenList.Kind.PLAYLIST, "smart-1", "Mornings")
        AlarmSettings.choose(context, list)
        AlarmSettings.resetForTest()
        assertEquals(list, AlarmSettings.now(context).list)
        assertTrue(SmartPlaylists.isSmart(list.id))
    }

    /** Lets the worker of the settings finish. */
    private fun settle() {
        val done = CountDownLatch(1)
        AlarmSettings.afterWork { done.countDown() }
        assertTrue(done.await(20, TimeUnit.SECONDS))
    }
}
