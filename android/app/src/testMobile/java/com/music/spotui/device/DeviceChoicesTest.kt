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
package com.music.spotui.device

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.os.Looper
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.audio.AudioSink
import com.music.spotui.audio.dac.DacSink
import com.music.spotui.audio.dac.FakeLater
import com.music.spotui.audio.dac.FakeOutputs
import com.music.spotui.audio.dac.OutputSink
import com.music.spotui.audio.dac.Song
import com.music.spotui.audio.dac.SoundTaps
import com.music.spotui.play.ChosenList
import com.music.spotui.stream.DeviceLevel
import com.music.spotui.stream.LimitedVolume
import java.lang.reflect.Proxy
import java.time.Duration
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
import org.robolectric.shadows.AudioDeviceInfoBuilder

/** What is kept for single devices, and the level that follows from it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeviceChoicesTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val buds = DeviceChoices.Device("bt:Buds", "Buds", BLUETOOTH)
    private val car = DeviceChoices.Device("bt:Car", "Car", BLUETOOTH)

    @Before
    @After
    fun clear() {
        for (name in listOf(DeviceChoices.PREFS, "spotishit_device_times")) context.getSharedPreferences(name, 0).edit().clear().commit()
        DeviceChoices.follow(context)
        DeviceLevel.follow(context, "speaker", SPEAKER)
        rest()
    }

    private fun rest() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

    private fun receiver() = context.packageManager.getComponentEnabledSetting(ComponentName(context, AutoplayReceiver::class.java))

    @Test
    fun `nothing is chosen, stored or listened for at first`() {
        assertNull(DeviceChoices.onConnect(context, buds.key))
        assertEquals(100, DeviceChoices.limit(context, buds.key))
        assertEquals(0, DeviceChoices.devices(context).size)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, receiver())
        assertEquals(1f, DeviceLevel.now, 0f)
        AutoplayMemory.playChanged(context, false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
        assertEquals(0L, AutoplayMemory.cutAt(context))
    }

    @Test
    fun `the app hears of connections while one device starts music`() {
        val list = OnConnect(ChosenList(ChosenList.Kind.ALBUM, "1", "Album", "Artist"))
        DeviceChoices.setOnConnect(context, buds, OnConnect(null))
        DeviceChoices.setOnConnect(context, car, list)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, receiver())
        assertEquals(OnConnect(null), DeviceChoices.onConnect(context, buds.key))
        assertEquals(list, DeviceChoices.onConnect(context, car.key))
        DeviceChoices.setOnConnect(context, buds, null)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, receiver())
        DeviceChoices.forget(context, car.key)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, receiver())
        assertTrue(context.getSharedPreferences(DeviceChoices.PREFS, 0).all.isEmpty())
    }

    @Test
    fun `a limit alone does not wake the app`() {
        DeviceChoices.setLimit(context, buds, 55)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, receiver())
        assertEquals(listOf("Buds"), DeviceChoices.devices(context).map { it.name })
        assertEquals(55, DeviceChoices.limit(context, buds.key))
        DeviceChoices.setLimit(context, buds, 0)
        assertEquals(DeviceChoices.LOWEST, DeviceChoices.limit(context, buds.key))
        DeviceChoices.clearLimits(context)
        assertTrue(context.getSharedPreferences(DeviceChoices.PREFS, 0).all.isEmpty())
    }

    @Test
    fun `both choices of a device live side by side`() {
        DeviceChoices.setLimit(context, buds, 80)
        DeviceChoices.setOnConnect(context, buds, OnConnect(null))
        DeviceChoices.setLimit(context, buds, DeviceChoices.NO_LIMIT)
        assertEquals(OnConnect(null), DeviceChoices.onConnect(context, buds.key))
        assertEquals(1, DeviceChoices.devices(context).size)
    }

    @Test
    fun `damaged entries count as no choice`() {
        context.getSharedPreferences(DeviceChoices.PREFS, 0).edit()
            .putString("play:bt:X", "{").putString("limit:bt:X", "loud").putInt("limit:bt:Y", 3).putString("name:bt:X", "x").commit()
        assertNull(DeviceChoices.onConnect(context, "bt:X"))
        assertEquals(100, DeviceChoices.limit(context, "bt:X"))
        assertEquals(100, DeviceChoices.limit(context, "bt:Y"))
        // What a test build of the same day wrote in decibels.
        context.getSharedPreferences(DeviceChoices.PREFS, 0).edit().putString("limit:bt:Z", "-22").commit()
        assertEquals(100, DeviceChoices.limit(context, "bt:Z"))
        assertEquals(0, DeviceChoices.devices(context).size)
        assertFalse(DeviceChoices.anyOnConnect(context))
    }

    @Test
    fun `the connection that stopped the music is remembered until it plays again`() {
        DeviceChoices.setOnConnect(context, buds, OnConnect(null))
        AutoplayMemory.playChanged(context, true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        AutoplayMemory.playChanged(context, false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        // The player reports the lost output also when the listener has paused it before.
        AutoplayMemory.playChanged(context, false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
        assertEquals(0L, AutoplayMemory.cutAt(context))
        AutoplayMemory.playChanged(context, true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        AutoplayMemory.playChanged(context, false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
        AutoplayMemory.gone(context, "AA:BB:CC:DD:EE:FF", "Buds")
        assertTrue(AutoplayMemory.cutAt(context) != 0L)
        assertTrue(AutoplayMemory.goneAt(context, "aa:bb:cc:dd:ee:ff") != 0L)
        assertEquals(0L, AutoplayMemory.goneAt(context, "11:22:33:44:55:66"))
        assertTrue("known by its name", AutoplayMemory.goneAt(context, "11:22:33:44:55:66", "Buds") != 0L)
        assertFalse("the address is not kept", context.getSharedPreferences("spotishit_device_times", 0).all.keys.any { "bb" in it.lowercase() && ":" in it.substringAfter("gone:") })
        AutoplayMemory.playChanged(context, true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertEquals(0L, AutoplayMemory.cutAt(context))
    }

    @Test
    fun `without the permission nothing is heard`() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        assertFalse(AutoplayReceiver.isAllowed(context))
        shadowOf(context as Application).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        assertTrue(AutoplayReceiver.isAllowed(context))
    }

    // ---- The level ----

    @Test
    fun `a lower limit counts at once and a higher one comes gradually`() {
        DeviceChoices.setLimit(context, buds, 50)
        DeviceLevel.follow(context, buds.key, BLUETOOTH)
        assertEquals(0.125f, DeviceLevel.now, 0.0001f)
        DeviceLevel.follow(context, "speaker", SPEAKER)
        assertTrue("${DeviceLevel.now}", DeviceLevel.now < 0.15f)
        var before = DeviceLevel.now
        var steps = 0
        while (DeviceLevel.now < 1f && steps < 100) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            assertTrue("a step of ${DeviceLevel.now / before}", DeviceLevel.now / before < 1.19f)
            before = DeviceLevel.now
            steps++
        }
        assertEquals("exactly all of it", 1f, DeviceLevel.now, 0f)
        assertTrue("$steps", steps in 10..15)
    }

    @Test
    fun `a device that has just connected is never louder than its limit`() {
        DeviceChoices.setLimit(context, buds, 50)
        fun output(type: Int) = AudioDeviceInfoBuilder.newBuilder().setType(type).build()
        DeviceLevel.expect(context, "speaker", SPEAKER, arrayOf(output(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)))
        assertEquals(1f, DeviceLevel.now, 0f)
        // Before Android has turned to it.
        DeviceLevel.expect(context, buds.key, BLUETOOTH, emptyArray())
        assertEquals(0.125f, DeviceLevel.now, 0.0001f)
        // It is not turned up before the device is settled.
        DeviceLevel.expect(context, "speaker", SPEAKER, emptyArray())
        rest()
        assertEquals(0.125f, DeviceLevel.now, 0.0001f)
    }

    @Test
    fun `fifty percent is as loud as half of the slider on the desktop`() {
        for ((percent, factor) in listOf(50 to 0.125f, 80 to 0.512f, 10 to 0.001f, 100 to 1f)) {
            DeviceChoices.setLimit(context, buds, percent)
            DeviceLevel.follow(context, buds.key, BLUETOOTH)
            rest()
            assertEquals(factor, DeviceLevel.now, 0.00001f)
        }
    }

    @Test
    fun `a clip that plays already follows the limit of a device that connects`() {
        var given = -1f
        val clip = LimitedVolume { given = it }
        clip.level = 1f
        assertEquals(1f, given, 0f)
        DeviceChoices.setLimit(context, buds, 50)
        DeviceLevel.expect(context, buds.key, BLUETOOTH, emptyArray())
        assertEquals(0.125f, given, 0.0001f)
        clip.level = 0.5f
        assertEquals(0.0625f, given, 0.0001f)
        DeviceLevel.follow(context, "speaker", SPEAKER)
        rest()
        assertEquals(0.5f, given, 0f)
    }

    @Test
    fun `players that begin later keep the limit too`() {
        val given = ArrayList<Float>()
        val outputs = FakeOutputs().apply { isConnected = false }
        val sink = OutputSink(
            recorder { name, args -> if (name == "setVolume") given += args!![0] as Float },
            DacSink(outputs, SoundTaps(emptyList()), FakeLater()),
            outputs,
        )
        DeviceChoices.setLimit(context, buds, 50)
        DeviceLevel.follow(context, buds.key, BLUETOOTH)
        DeviceLevel.watch(sink)
        sink.configure(Song(1, 10).format, 0, null)
        assertEquals("before its first sound", listOf(0.125f), given)
        sink.setVolume(0.5f)
        assertEquals(0.0625f, given.last(), 0.0001f)
        DeviceLevel.preview(100)
        rest()
        assertEquals(0.5f, given.last(), 0f)
    }

    private fun recorder(call: (String, Array<Any?>?) -> Unit): AudioSink =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            call(method.name, args)
            when (method.name) {
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "handleBuffer", "supportsFormat" -> true
                "getFormatSupport" -> 2
                "isEnded", "hasPendingData", "getSkipSilenceEnabled" -> false
                "getCurrentPositionUs", "getAudioTrackBufferSizeUs" -> 0L
                else -> null
            }
        } as AudioSink

    private companion object {
        const val SPEAKER = 0
        const val BLUETOOTH = 2
    }
}
