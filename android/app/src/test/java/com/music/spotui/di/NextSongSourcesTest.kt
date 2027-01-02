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
package com.music.spotui.di

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.data.preferences.setWifiQuality
import com.music.spotui.drive.online
import com.music.spotui.net.MeteredNetwork
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.DirectDeviceVerdict
import com.music.spotui.stream.PluginRoutes
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Checks which sources are asked for the next song while the current one plays. A source that a tap
 * asks but this preparation left out was only asked at the end of the song, with silence until it answered.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NextSongSourcesTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val asked = CopyOnWriteArrayList<String>()
    private lateinit var host: PluginHost

    /** A source that notes that it is asked and does not have the song. */
    private inner class Source(override val providerId: String) : BuiltInProvider {
        override val displayName = providerId
        override val capabilities = setOf(ProviderCapability.MATCH, ProviderCapability.STREAM)
        override suspend fun matchTrack(track: TrackDescriptor): PluginHostResult<MatchResult> {
            asked += providerId
            return PluginHostResult.Failure(PluginHostError.PluginReported(providerId, PluginError(PluginContract.ErrorCode.ERROR_NOT_FOUND)))
        }
    }

    /** Both orders were saved before the two sources were installed, so these stand behind Direct. */
    @Before
    fun setUp() {
        online(app)
        setWifiQuality(app, StreamQuality.LOSSLESS)
        // Robolectric's own network counts as a mobile one.
        metered(false)
        DirectDeviceVerdict.noteSuccess(app)
        host = PluginHost(app, builtInProviders = listOf(Source(ProviderDefaults.DIRECT_ID), Source(LOSSLESS), Source(COMPRESSED)))
        host.orderingStore.setProviderOrder(ProviderCapability.STREAM, listOf(ProviderDefaults.DIRECT_ID))
        ReflectionHelpers.setField(SpotishitPlugins, "started", host)
    }

    @After
    fun tearDown() {
        DirectDeviceVerdict.noteSuccess(app)
        ReflectionHelpers.setField(SpotishitPlugins, "started", null)
        metered(null)
        host.close()
    }

    private fun metered(answer: Boolean?) =
        ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(MeteredNetwork, "metered"), "kept", answer)

    private fun next(): List<String> {
        val id = "1".padStart(22, '0')
        SongPlayer.resolvePluginStandby(app, SongsModel(1, "Song", "Album", "Artist", "", "spotify:track:$id", id, durationMs = 180_000), "spotify:track:$id")
        return asked.toList().also { asked.clear() }
    }

    @Test
    fun theOrderIsTheOneThatATapFollows() {
        assertEquals(listOf(LOSSLESS, ProviderDefaults.DIRECT_ID, COMPRESSED), order(PluginContract.Quality.LOSSLESS))
        assertEquals(listOf(ProviderDefaults.DIRECT_ID, LOSSLESS, COMPRESSED).sorted(), order(PluginContract.Quality.HIGH).sorted())
        assertEquals(ProviderDefaults.DIRECT_ID, order(PluginContract.Quality.HIGH).first())
    }

    private fun order(tier: String) = PluginRoutes.sourceRows(app, tier).map { it.providerId }

    @Test
    fun aLosslessSourceSavedBehindDirectIsAskedAheadOfTime() {
        assertEquals(listOf(LOSSLESS), next())
    }

    /** With a refused licence no song of Direct is coming, so the sources behind it are asked as well. */
    @Test
    fun sourcesBehindDirectAreAskedWhileDirectIsDeclined() {
        DirectDeviceVerdict.noteRefusal(app, "track", "license HTTP 403")
        assertEquals(listOf(LOSSLESS, COMPRESSED), next())
    }

    private companion object {
        const val LOSSLESS = ProviderDefaults.STASH_ID
        const val COMPRESSED = "two"
    }
}
