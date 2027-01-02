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
package com.music.spotui.plugin.host.dispatch

import android.os.Bundle
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.IDownloadProvider
import com.music.spotui.plugin.api.v1.IHostCallback
import com.music.spotui.plugin.api.v1.IMediaSourcePlugin
import com.music.spotui.plugin.api.v1.ISpotishitPlugin
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.PluginInfo
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.api.v1.PrefetchHint
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.FakeDeviceConditionsProvider
import com.music.spotui.plugin.host.FakePluginDiscoverySource
import com.music.spotui.plugin.host.FakePluginServiceConnector
import com.music.spotui.plugin.host.FakeServiceBindingHandle
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.binding.MainThreadGuard
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.match.RecordingIdentity
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.registry.InMemoryProviderOrderingStorage
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Verifies explicit-state decline, host fallback, and download fallback across sources. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExplicitMismatchDispatchTest {

    private val humbleExplicit = TrackDescriptor(
        spotishitTrackId = "spotify:track:7KXjTSCq5nL1LoYtL7XAwS",
        spotifyTrackId = "7KXjTSCq5nL1LoYtL7XAwS",
        isrc = "USUM71703085",
        title = "HUMBLE.",
        artists = listOf("Kendrick Lamar"),
        durationMs = 177_000L,
        explicitTrack = true,
        preferredQuality = PluginContract.Quality.LOSSLESS,
    )

    private val humbleClean = TrackDescriptor(
        spotishitTrackId = "spotify:track:cleanHumble00000000000",
        spotifyTrackId = "cleanHumble00000000000",
        isrc = "USUM71703150",
        title = "HUMBLE.",
        artists = listOf("Kendrick Lamar"),
        durationMs = 177_000L,
        explicitTrack = false,
        preferredQuality = PluginContract.Quality.LOSSLESS,
    )

    /** The clean song with the word of the catalogue that it is not explicit. */
    private val statedClean = RecordingIdentity.stating(humbleClean, explicit = false)

    @Test
    fun sourceWithOnlyCleanDeclinesAndNextSourceServesExplicit() = runBlocking {
        var sourceACalls = 0
        var sourceBCalls = 0
        val sourceA = sourcePlugin("plugin.cleanonly", "CleanOnly")
        val sourceB = sourcePlugin("plugin.explicitok", "ExplicitOk")

        withDispatcher(
            plugins = listOf(sourceA, sourceB),
            order = listOf(sourceA.pluginId, sourceB.pluginId),
            binders = mapOf(
                sourceA.pluginId to mediaBinder(
                    plugin = sourceA,
                    onMatch = { track ->
                        sourceACalls++
                        val allow = track.extras.getBoolean(RecordingIdentity.EXTRA_ALLOW_EXPLICIT_MISMATCH, false)
                        if (track.explicitTrack && !allow) {
                            MatchResult(
                                matched = false,
                                extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_EXPLICIT_MISMATCH, true) },
                            )
                        } else {
                            MatchResult(matched = true, providerTrackId = "clean-1", matchedTitle = "HUMBLE.", matchedArtists = listOf("Kendrick Lamar"))
                        }
                    },
                    onStream = { _, _ -> StreamResult(streamUrl = "https://a.invalid/clean.flac", seekable = true, audio = AudioMetadata(lossless = true)) },
                ),
                sourceB.pluginId to mediaBinder(
                    plugin = sourceB,
                    onMatch = { _ ->
                        sourceBCalls++
                        MatchResult(
                            matched = true,
                            providerTrackId = "exp-1",
                            matchedTitle = "HUMBLE.",
                            matchedArtists = listOf("Kendrick Lamar"),
                            extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_MATCHED_EXPLICIT, true) },
                        )
                    },
                    onStream = { _, _ -> StreamResult(streamUrl = "https://b.invalid/explicit.flac", seekable = true, audio = AudioMetadata(lossless = true)) },
                ),
            ),
        ) { dispatcher ->
            val first = dispatcher.resolvePlayback(humbleExplicit)
            assertTrue(first is PluginHostResult.Success)
            val resolved = (first as PluginHostResult.Success).value
            assertEquals(sourceB.pluginId, resolved.providerId)
            assertEquals("https://b.invalid/explicit.flac", resolved.streamResult?.streamUrl)
            assertEquals(1, sourceACalls)
            assertEquals(1, sourceBCalls)

            // A repeat request remembers Source A's explicit decline and asks Source B directly.
            val second = dispatcher.resolvePlayback(humbleExplicit)
            assertTrue(second is PluginHostResult.Success)
            assertEquals(sourceB.pluginId, (second as PluginHostResult.Success).value.providerId)
            assertEquals("Source A should not be queried again while remembered", 1, sourceACalls)
            assertEquals(2, sourceBCalls)
        }
    }

    @Test
    fun hostRefusesMatchedResultWithWrongExplicitFlagBeforeResolvingStream() = runBlocking {
        var sourceAStreamCalls = 0
        val sourceA = sourcePlugin("plugin.wrongflag", "WrongFlag")
        val sourceB = sourcePlugin("plugin.rightflag", "RightFlag")

        withDispatcher(
            plugins = listOf(sourceA, sourceB),
            order = listOf(sourceA.pluginId, sourceB.pluginId),
            binders = mapOf(
                sourceA.pluginId to mediaBinder(
                    plugin = sourceA,
                    onMatch = { _ ->
                        MatchResult(
                            matched = true,
                            providerTrackId = "clean-2",
                            matchedTitle = "HUMBLE.",
                            matchedArtists = listOf("Kendrick Lamar"),
                            extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_MATCHED_EXPLICIT, false) },
                        )
                    },
                    onStream = { _, _ ->
                        sourceAStreamCalls++
                        StreamResult(streamUrl = "https://a.invalid/clean.flac", seekable = true, audio = AudioMetadata(lossless = true))
                    },
                ),
                sourceB.pluginId to mediaBinder(
                    plugin = sourceB,
                    onMatch = { _ ->
                        MatchResult(
                            matched = true,
                            providerTrackId = "exp-2",
                            matchedTitle = "HUMBLE.",
                            matchedArtists = listOf("Kendrick Lamar"),
                            extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_MATCHED_EXPLICIT, true) },
                        )
                    },
                    onStream = { _, _ -> StreamResult(streamUrl = "https://b.invalid/explicit.flac", seekable = true, audio = AudioMetadata(lossless = true)) },
                ),
            ),
        ) { dispatcher ->
            val res = dispatcher.resolvePlayback(humbleExplicit)
            assertTrue(res is PluginHostResult.Success)
            assertEquals(sourceB.pluginId, (res as PluginHostResult.Success).value.providerId)
            assertEquals("Source A stream must not be resolved after explicit mismatch", 0, sourceAStreamCalls)
        }
    }

    @Test
    fun whenEverySourceDeclinesOnlyForExplicitStateTheFirstSourcePlaysAsFallback() = runBlocking {
        val seenAllowFlags = mutableListOf<Boolean>()
        val sourceA = sourcePlugin("plugin.first", "First")
        val sourceB = sourcePlugin("plugin.second", "Second")

        withDispatcher(
            plugins = listOf(sourceA, sourceB),
            order = listOf(sourceA.pluginId, sourceB.pluginId),
            binders = mapOf(
                sourceA.pluginId to mediaBinder(
                    plugin = sourceA,
                    onMatch = { track ->
                        val allow = track.extras.getBoolean(RecordingIdentity.EXTRA_ALLOW_EXPLICIT_MISMATCH, false)
                        seenAllowFlags += allow
                        if (!allow) {
                            MatchResult(
                                matched = false,
                                extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_EXPLICIT_MISMATCH, true) },
                            )
                        } else {
                            MatchResult(
                                matched = true,
                                providerTrackId = "clean-first",
                                matchedTitle = "HUMBLE.",
                                matchedArtists = listOf("Kendrick Lamar"),
                                extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_MATCHED_EXPLICIT, false) },
                            )
                        }
                    },
                    onStream = { _, _ -> StreamResult(streamUrl = "https://first.invalid/clean.flac", seekable = true, audio = AudioMetadata(lossless = true)) },
                ),
                sourceB.pluginId to mediaBinder(
                    plugin = sourceB,
                    onMatch = { _ ->
                        MatchResult(
                            matched = false,
                            extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_EXPLICIT_MISMATCH, true) },
                        )
                    },
                    onStream = { _, _ -> StreamResult(status = PluginContract.StreamStatus.NOT_FOUND) },
                ),
            ),
        ) { dispatcher ->
            val res = dispatcher.resolvePlayback(humbleExplicit)
            assertTrue("Never silence when sources declined only for explicit state", res is PluginHostResult.Success)
            val resolved = (res as PluginHostResult.Success).value
            assertEquals(sourceA.pluginId, resolved.providerId)
            assertEquals("https://first.invalid/clean.flac", resolved.streamResult?.streamUrl)
            assertEquals(listOf(false, true), seenAllowFlags)
        }
    }

    @Test
    fun cleanTrackFollowsTheSameDeclineAndFallbackRule() = runBlocking {
        val sourceA = sourcePlugin("plugin.onlyexp", "OnlyExplicit")
        val sourceB = sourcePlugin("plugin.cleanok", "CleanOk")

        withDispatcher(
            plugins = listOf(sourceA, sourceB),
            order = listOf(sourceA.pluginId, sourceB.pluginId),
            binders = mapOf(
                sourceA.pluginId to mediaBinder(
                    plugin = sourceA,
                    onMatch = { track ->
                        val allow = track.extras.getBoolean(RecordingIdentity.EXTRA_ALLOW_EXPLICIT_MISMATCH, false)
                        if (!track.explicitTrack && !allow) {
                            MatchResult(
                                matched = false,
                                extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_EXPLICIT_MISMATCH, true) },
                            )
                        } else {
                            MatchResult(matched = true, providerTrackId = "exp-only", matchedTitle = "HUMBLE.", matchedArtists = listOf("Kendrick Lamar"))
                        }
                    },
                    onStream = { _, _ -> StreamResult(streamUrl = "https://a.invalid/explicit.flac", seekable = true, audio = AudioMetadata(lossless = true)) },
                ),
                sourceB.pluginId to mediaBinder(
                    plugin = sourceB,
                    onMatch = { _ ->
                        MatchResult(
                            matched = true,
                            providerTrackId = "clean-b",
                            matchedTitle = "HUMBLE.",
                            matchedArtists = listOf("Kendrick Lamar"),
                            extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_MATCHED_EXPLICIT, false) },
                        )
                    },
                    onStream = { _, _ -> StreamResult(streamUrl = "https://b.invalid/clean.flac", seekable = true, audio = AudioMetadata(lossless = true)) },
                ),
            ),
        ) { dispatcher ->
            val res = dispatcher.resolvePlayback(statedClean)
            assertTrue(res is PluginHostResult.Success)
            assertEquals(sourceB.pluginId, (res as PluginHostResult.Success).value.providerId)
        }
    }

    @Test
    fun downloadFallsBackWhenAllSourcesDeclineOnlyForExplicitState() = runBlocking {
        val seenAllow = mutableListOf<Boolean>()
        val source = sourcePlugin(
            "plugin.dlclean",
            "DlClean",
            capabilities = PluginContract.Capability.CAP_MEDIA_MATCH or
                PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_DOWNLOAD,
        )

        withDispatcher(
            plugins = listOf(source),
            order = listOf(source.pluginId),
            binders = mapOf(
                source.pluginId to mediaBinder(
                    plugin = source,
                    onMatch = { _ -> MatchResult(matched = false) },
                    onStream = { _, _ -> StreamResult(status = PluginContract.StreamStatus.NOT_FOUND) },
                    downloadProvider = object : IDownloadProvider.Stub() {
                        override fun canDownload(track: TrackDescriptor): Boolean = true
                        override fun startDownload(request: DownloadRequest, callback: IDownloadCallback) {
                            val allow = request.track.extras.getBoolean(RecordingIdentity.EXTRA_ALLOW_EXPLICIT_MISMATCH, false)
                            seenAllow += allow
                            if (!allow) {
                                callback.onFailed(
                                    request.requestId,
                                    PluginError(PluginContract.ErrorCode.ERROR_NOT_FOUND, "explicit mismatch"),
                                )
                            } else {
                                request.targetFd?.let { pfd ->
                                    java.io.FileOutputStream(pfd.fileDescriptor).use { out ->
                                        out.write("fLaCtest".toByteArray())
                                    }
                                }
                                callback.onCompleted(request.requestId, AudioMetadata(codec = "flac", lossless = true))
                            }
                        }
                        override fun cancelDownload(requestId: String) {}
                    },
                ),
            ),
        ) { dispatcher ->
            val stagingDir = java.nio.file.Files.createTempDirectory("spotishit-explicit-dl").toFile()
            try {
                val res = dispatcher.startDownload(
                    track = humbleExplicit,
                    stagingDir = stagingDir,
                    preferredQuality = PluginContract.Quality.LOSSLESS,
                )
                assertTrue(res is PluginHostResult.Success)
                assertEquals(listOf(false, true), seenAllow)
                assertFalse(
                    SourceFailures.isTrackRefusal(
                        PluginHostError.PluginReported(
                            source.pluginId,
                            PluginError(PluginContract.ErrorCode.ERROR_NOT_FOUND, RecordingIdentity.EXPLICIT_MISMATCH_MARKER),
                        ),
                    ),
                )
            } finally {
                stagingDir.deleteRecursively()
            }
        }
    }

    @Test
    fun aSourceNamedForACopyKeepsTheRightVersion() = runBlocking {
        val seen = mutableListOf<TrackDescriptor>()
        withDispatcher(
            plugins = listOf(only), order = listOf(only.pluginId),
            binders = mapOf(only.pluginId to answering(only, seen) { found(explicit = false) }),
        ) { dispatcher ->
            val copy = dispatcher.resolvePlayback(humbleExplicit, interactiveTap = false, pinnedProviderId = only.pluginId)
            assertTrue("A copy made ahead is not the clean version", copy is PluginHostResult.Failure)
            assertEquals(1, seen.size)
            assertFalse(RecordingIdentity.allowsOtherVersion(seen.single()))
            assertTrue(dispatcher.hasOnlyOtherVersion(only.pluginId, humbleExplicit))

            // The listener's own choice of a source is not questioned.
            val chosen = dispatcher.resolvePlayback(humbleExplicit.copy(pinned = true), pinnedProviderId = only.pluginId)
            assertTrue(chosen is PluginHostResult.Success)
        }
    }

    @Test
    fun aRememberedDeclineIsNotAskedForAgainInTheBackground() = runBlocking {
        val seen = mutableListOf<TrackDescriptor>()
        withDispatcher(
            plugins = listOf(only), order = listOf(only.pluginId),
            binders = mapOf(only.pluginId to answering(only, seen) { found(explicit = false) }),
        ) { dispatcher ->
            assertTrue(dispatcher.resolvePlayback(humbleExplicit, interactiveTap = true) is PluginHostResult.Success)
            assertEquals(listOf(false, true), seen.map(RecordingIdentity::allowsOtherVersion))
            assertTrue(dispatcher.resolvePlayback(humbleExplicit, interactiveTap = false, upNext = true) is PluginHostResult.Success)
            assertEquals("Only the last resort is asked again", listOf(false, true, true), seen.map(RecordingIdentity::allowsOtherVersion))
        }
    }

    @Test
    fun aSourceMayReturnEitherOnlyWhileTheFlagIsUnknown() {
        assertTrue(RecordingIdentity.allowsOtherVersion(RecordingIdentity.forSource(humbleClean)))
        assertFalse(RecordingIdentity.allowsOtherVersion(RecordingIdentity.forSource(statedClean)))
        assertFalse(RecordingIdentity.allowsOtherVersion(RecordingIdentity.forSource(humbleExplicit)))
        // The answer is stated either way, because a source that finds none leaves the choice to the host.
        for ((asked, allowed) in listOf(humbleExplicit to false, statedClean to false, humbleClean to true, humbleExplicit.copy(pinned = true) to true)) {
            assertEquals(allowed, RecordingIdentity.forSource(asked).extras.getBoolean(RecordingIdentity.EXTRA_ALLOW_EXPLICIT_MISMATCH, !allowed))
        }
        val learned = RecordingIdentity.stating(RecordingIdentity.forSource(humbleClean), explicit = true)
        assertFalse("the source learned the flag itself", RecordingIdentity.allowsOtherVersion(learned))
        val lastResort = RecordingIdentity.forSource(RecordingIdentity.allowingOtherVersion(humbleClean, true))
        assertTrue(RecordingIdentity.allowsOtherVersion(RecordingIdentity.stating(lastResort, explicit = true)))
        val pinned = RecordingIdentity.forSource(humbleClean.copy(pinned = true))
        assertTrue(RecordingIdentity.allowsOtherVersion(RecordingIdentity.stating(pinned, explicit = true)))
    }

    @Test
    fun aSongBuiltWithoutTheFlagIsPlayedFromTheFirstSource() = runBlocking {
        val seen = mutableListOf<TrackDescriptor>()
        val unmarked = humbleExplicit.copy(explicitTrack = false)
        withDispatcher(
            plugins = listOf(only), order = listOf(only.pluginId),
            binders = mapOf(only.pluginId to answering(only, seen) { found(explicit = true) }),
            metadata = { RecordingIdentity.stating(it, explicit = true) },
        ) { dispatcher ->
            assertTrue(dispatcher.resolvePlayback(unmarked, enrichIdentity = false) is PluginHostResult.Success)
            assertEquals("The source is asked once", 1, seen.size)
            assertFalse(dispatcher.hasOnlyOtherVersion(only.pluginId, unmarked))
        }
    }

    @Test
    fun aSongThatTheCatalogueCallsCleanLeavesTheExplicitSource() = runBlocking {
        val asked = mutableListOf<TrackDescriptor>()
        var lookups = 0
        val clean = sourcePlugin("plugin.clean", "Clean")
        withDispatcher(
            plugins = listOf(only, clean), order = listOf(only.pluginId, clean.pluginId),
            binders = mapOf(
                only.pluginId to answering(only, asked) { found(explicit = true) },
                clean.pluginId to answering(clean, asked) { found(explicit = false) },
            ),
            metadata = {
                lookups++
                RecordingIdentity.stating(it, explicit = false)
            },
        ) { dispatcher ->
            val res = dispatcher.resolvePlayback(humbleClean, enrichIdentity = false)
            assertEquals(clean.pluginId, (res as PluginHostResult.Success).value.providerId)
            assertEquals("The catalogue is only asked when the flags differ", 1, lookups)
        }
    }

    @Test
    fun completingTheIdentityKeepsTheCataloguesFlag() = runBlocking {
        val seen = mutableListOf<TrackDescriptor>()
        withDispatcher(
            plugins = listOf(only), order = listOf(only.pluginId),
            binders = mapOf(only.pluginId to answering(only, seen) { found(explicit = true) }),
            metadata = {
                RecordingIdentity.stating(it.copy(isrc = "USUM71703085"), explicit = true)
            },
        ) { dispatcher ->
            dispatcher.resolvePlayback(humbleExplicit.copy(isrc = null, explicitTrack = false))
            assertTrue(seen.single().explicitTrack)
        }
    }

    @Test
    fun theSourceOfThePlayingSongRenewsWhatItPlays() = runBlocking {
        val seen = mutableListOf<TrackDescriptor>()
        withDispatcher(
            plugins = listOf(only), order = listOf(only.pluginId),
            binders = mapOf(only.pluginId to answering(only, seen) { found(explicit = false) }),
        ) { dispatcher ->
            assertTrue(dispatcher.refreshPlayback(humbleExplicit, only.pluginId) is PluginHostResult.Success)
            assertTrue(RecordingIdentity.allowsOtherVersion(seen.single()))
        }
    }

    @Test
    fun aDeclineForOneFlagSaysNothingAboutTheOther() {
        val memory = SourceMemory(null, null, { 1_000L }, 0L, null)
        memory.noteExplicitMismatch("plugin.a", humbleExplicit, "lossless")
        assertTrue(memory.isExplicitMismatch("plugin.a", humbleExplicit, "lossless"))
        assertFalse(memory.isExplicitMismatch("plugin.a", humbleExplicit.copy(explicitTrack = false), "lossless"))
    }

    private val only = sourcePlugin("plugin.only", "Only")

    private fun found(explicit: Boolean) = MatchResult(
        matched = true,
        providerTrackId = "found",
        matchedTitle = "HUMBLE.",
        matchedArtists = listOf("Kendrick Lamar"),
        extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_MATCHED_EXPLICIT, explicit) },
    )

    /** A source that gives [answer] to every match request, which it adds to [seen]. */
    private fun answering(plugin: DiscoveredPlugin, seen: MutableList<TrackDescriptor>, answer: () -> MatchResult) = mediaBinder(
        plugin = plugin,
        onMatch = { track -> seen += track; answer() },
        onStream = { _, _ -> StreamResult(streamUrl = "https://a.invalid/song.flac", seekable = true, audio = AudioMetadata(lossless = true)) },
    )

    private fun sourcePlugin(
        id: String,
        name: String,
        capabilities: Int = PluginContract.Capability.CAP_MEDIA_MATCH or PluginContract.Capability.CAP_MEDIA_STREAM,
    ): DiscoveredPlugin = TestPluginFixtures.discoveredPlugin(
        pluginId = id,
        displayName = name,
        capabilities = capabilities,
    ).copy(
        supportedQualities = listOf(PluginContract.Quality.LOSSLESS),
    )

    private fun mediaBinder(
        plugin: DiscoveredPlugin,
        onMatch: (TrackDescriptor) -> MatchResult,
        onStream: (TrackDescriptor, MatchResult?) -> StreamResult,
        downloadProvider: IDownloadProvider? = null,
    ): ISpotishitPlugin.Stub = object : ISpotishitPlugin.Stub() {
        override fun getPluginInfo(hostApiVersion: Int): PluginInfo = PluginInfo(
            pluginId = plugin.pluginId,
            displayName = plugin.displayName,
            versionName = "1.0.0",
            versionCode = 1L,
            author = "Spotishit Contributors",
            description = "Test fixture",
            apiVersion = PluginContract.API_VERSION,
            minHostApiVersion = PluginContract.MIN_SUPPORTED_HOST_API_VERSION,
            capabilities = plugin.capabilities,
            defaultPriority = 10,
        )
        override fun getStatus(): PluginStatus = PluginStatus(ready = true, authenticated = true)
        override fun initialize(hostConfig: Bundle?, hostCallback: IHostCallback?) {}
        override fun shutdown() {}
        override fun getMediaSource(): IMediaSourcePlugin = object : IMediaSourcePlugin.Stub() {
            override fun matchTrack(track: TrackDescriptor): MatchResult = onMatch(track)
            override fun resolveStream(track: TrackDescriptor, previousMatch: MatchResult?): StreamResult = onStream(track, previousMatch)
            override fun prefetchHints(hint: PrefetchHint?) {}
            override fun cancelPrefetch(epoch: Long) {}
            override fun notifyNowPlayingSelected(trackId: String?, selected: Boolean) {}
            override fun prefetchWithConditions(hint: PrefetchHint?, conditions: Bundle?) {}
        }
        override fun getDownloadProvider(): IDownloadProvider? = downloadProvider
        override fun getLyricsProvider() = null
        override fun getConnectPlugin() = null
        override fun getSettingsProvider() = null
        override fun getRadioProvider() = null
        override fun getLibraryProvider() = null
        override fun onDeviceConditionsChanged(deviceConditions: Bundle?) {}
        override fun onHostAuthChanged(serviceId: String?, authState: Bundle?) {}
    }

    private suspend fun withDispatcher(
        plugins: List<DiscoveredPlugin>,
        order: List<String>,
        binders: Map<String, ISpotishitPlugin.Stub>,
        metadata: (suspend (TrackDescriptor) -> TrackDescriptor?)? = null,
        block: suspend (PluginDispatcher) -> Unit,
    ) {
        val catalog = PluginCatalog(FakePluginDiscoverySource(plugins)).apply { refresh() }
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            for (p in plugins) approvePlugin(p.packageName, p.signingCertSha256, p.capabilities)
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.STREAM, order)
            setProviderOrder(ProviderCapability.DOWNLOAD, order)
        }
        val connector = FakePluginServiceConnector()
        for (p in plugins) {
            val binder = binders[p.pluginId] ?: continue
            connector.register(p.componentName) { FakeServiceBindingHandle(binder) }
        }
        val conditions = FakeDeviceConditionsProvider()
        val fanOut = PlaybackObserverFanOut()
        val bindingManager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = conditions,
            mainThreadGuard = MainThreadGuard { false },
        )
        val registry = ProviderRegistry(catalog, trustStore, ordering, emptyList())
        val dispatcher = PluginDispatcher(registry, bindingManager, trustStore, catalog, conditions, metadataResolver = metadata)
        try {
            block(dispatcher)
        } finally {
            bindingManager.close()
            fanOut.close()
        }
    }
}
