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

package com.music.spotui.tvsync

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.match.RecordingIdentity
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.PluginRoutes
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** The addresses the phone keeps for the songs it hands to a TV, a speaker or the watch. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneStreamRelayTest {
    private val context = RuntimeEnvironment.getApplication()
    private val id = "4uLU6hMCjMI75M1A2tKUQC"

    /** The name of the stream in the quality for playing, which is the high one in a new install. */
    private val played = "$id|${PluginRoutes.playbackTier(RuntimeEnvironment.getApplication())}"
    private var released = 0

    @Suppress("UNCHECKED_CAST")
    private val sessions = PhoneStreamRelay::class.java.getDeclaredField("sessions").apply { isAccessible = true }
        .get(PhoneStreamRelay) as ConcurrentHashMap<String, Any>

    // A cache of its own: the app's one keeps the database of the test before.
    private val cache = SimpleCache(File(context.cacheDir, "relay-${System.nanoTime()}"), NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
    private val cacheField = PlaybackCache::class.java.getDeclaredField("facade").apply { isAccessible = true }
    private val appCache = cacheField.get(PlaybackCache)

    @Before
    fun useOwnCache() = cacheField.set(PlaybackCache, cache)

    @After
    fun forget() {
        PhoneStreamRelay.clear()
        cacheField.set(PlaybackCache, appCache)
        cache.release()
    }

    @Test
    fun anAddressTheSourceRefusesIsNotUsedAgain() {
        keep(refuses = true)
        runCatching { ask() }
        assertTrue("the refused address is still kept", sessions.isEmpty())
        assertEquals(1, released)
    }

    @Test
    fun anAddressFromLongAgoIsAskedForAgain() {
        keep(refuses = false)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(9))
        // No source is installed here, so asking again finds nothing.
        assertTrue(ask().startsWith("HTTP/1.1 404"))
        assertEquals(1, released)
    }

    @Test
    fun anAddressInUseIsKept() {
        keep(refuses = false)
        assertTrue(ask().endsWith("12345678"))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        assertTrue(ask().endsWith("12345678"))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        assertTrue(ask().endsWith("12345678"))
        assertEquals(0, released)
    }

    /** A song that a computer keeps is wanted in the quality of downloads, so the stream for playing does not do. */
    @Test
    fun anotherQualityIsAskedForByItself() {
        keep(refuses = false)
        assertTrue(ask(PluginContract.Quality.LOSSLESS).startsWith("HTTP/1.1 404"))
        assertTrue(ask(PluginContract.Quality.HIGH).endsWith("12345678"))
        PhoneStreamRelay.forget(id)
        assertTrue(sessions.isEmpty())
    }

    private fun ask(
        tier: String = PluginRoutes.playbackTier(context), speaker: PhoneStreamRelay.Speaker? = null, head: Boolean = false,
        out: ByteArrayOutputStream = ByteArrayOutputStream(),
    ): String {
        PhoneStreamRelay.serve(context, mapOf("spotifyId" to id), "bytes=0-7", headOnly = head, output = out, tvName = "test", speaker = speaker, tier = tier)
        return out.toString(Charsets.ISO_8859_1.name())
    }

    /** Keeps a resolved stream of eight bytes for the song. */
    private fun keep(refuses: Boolean) = keep { if (refuses) Refusing() else Eight() }

    private fun keep(open: () -> DataSource) = keep("test|$id|${System.nanoTime()}", 8L, open)

    private fun keep(key: String, length: Long, open: () -> DataSource) {
        val source = DataSource.Factory { open() }
        val session = Class.forName(PhoneStreamRelay::class.java.name + "\$Session").declaredConstructors.single { it.parameterCount == 10 }
        session.isAccessible = true
        sessions[played] = session.newInstance(id, key, Uri.parse("https://example.invalid/a"), source, length, "audio/mpeg", "Test", { released++; Unit }, "source", "")
    }

    /** The source breaks off twice in the middle of the song and gives another address each time. */
    @Test
    fun anAnswerGoesOnWhereTheSourceBrokeOff() {
        val sink = ByteArrayOutputStream()
        keep { Eight(breaksAt = 3) }
        val renewals = ArrayList<Int>()
        copy(sink) {
            renewals += sink.size()
            keep { Eight(breaksAt = if (renewals.size == 1) 6 else 8) }
            sessions[played]
        }
        assertEquals("12345678", sink.toString(Charsets.ISO_8859_1.name()))
        assertEquals(listOf(3, 6), renewals)
    }

    @Test
    fun aSourceThatGivesNothingIsNotAskedAgain() {
        keep(refuses = true)
        var renewals = 0
        assertTrue(runCatching { copy(ByteArrayOutputStream()) { renewals++; sessions[played] } }.isFailure)
        assertEquals(0, renewals)
    }

    private fun copy(sink: ByteArrayOutputStream, renew: () -> Any?) {
        val method = PhoneStreamRelay::class.java.declaredMethods.single { it.name == "copy" }.apply { isAccessible = true }
        try {
            method.invoke(PhoneStreamRelay, context, sessions[played], 0L, 8L, sink, renew)
        } catch (wrapped: java.lang.reflect.InvocationTargetException) {
            throw wrapped.targetException
        }
    }

    @Test
    fun aSpeakerIsNotGivenWhatItCannotPlayOrRefused() {
        val speaker = PhoneStreamRelay.Speaker(refused = setOf("first"))
        assertFalse(speaker.plays("first", "FLAC"))
        assertTrue(speaker.plays("second", "flac 24-bit/96 kHz"))
        assertFalse(speaker.plays("second", "ALAC · 16-bit/44.1 kHz"))
        assertFalse(speaker.plays("second", "ec-3"))
        val computer = PhoneStreamRelay.Speaker(refused = setOf("first"), computer = true)
        assertTrue("a computer decodes it", computer.plays("second", "alac ALAC 24-bit · 48 kHz audio/mp4"))
        assertFalse(computer.plays("second", "ec-3"))
        assertFalse(computer.plays("first", "alac"))
    }

    /** A source further down is not used because its copy is at hand while one before it was not asked yet. */
    @Test
    fun aKeptStartDoesNotChangeTheOrderOfTheSources() {
        val kept = { source: String -> "start of $source".takeIf { source == "second" } }
        assertEquals(null, PhoneStreamRelay.inOrder(listOf("first", "second"), kept) { false })
        assertEquals("start of second", PhoneStreamRelay.inOrder(listOf("first", "second"), kept) { it == "first" })
        assertEquals("start of second", PhoneStreamRelay.inOrder(listOf("second", "first"), kept) { false })
    }

    /** An extension that writes into a pipe gives its song a single time. */
    @Test
    fun aPipeIsReadByOneRequest() {
        keepPipe { Eight() }
        assertTrue(ask(head = true).startsWith("HTTP/1.1 200"))
        assertEquals("asking for the headers used the pipe up", 1, sessions.size)
        val answer = ask()
        assertTrue(answer, "Transfer-Encoding: chunked" in answer)
        assertEquals("12345678", answer.substringAfter("\r\n\r\n").split("\r\n").filterIndexed { i, _ -> i % 2 == 1 }.joinToString(""))
        assertTrue(answer.endsWith("0\r\n\r\n"))
        assertEquals(1, released)
        assertTrue(sessions.isEmpty())
        assertTrue(ask().startsWith("HTTP/1.1 404"))
    }

    @Test
    fun aPipeThatBreaksOffIsNoFinishedSong() {
        keepPipe { Eight(breaksAt = 3) }
        val out = ByteArrayOutputStream()
        assertTrue(runCatching { ask(out = out) }.isFailure)
        val answer = out.toString(Charsets.ISO_8859_1.name())
        assertTrue("3" in answer && "4" !in answer.substringAfter("\r\n\r\n"))
        assertFalse(answer.endsWith("0\r\n\r\n"))
        assertEquals(1, released)
    }

    /** The extension's process ended while its stream was kept ready, so the song is asked for again. */
    @Test
    fun aPipeThatEndedBeforeItWasReadIsReplaced() {
        keepPipe {
            keepPipe { Eight() }
            Eight(breaksAt = 0)
        }
        val answer = ask()
        assertTrue(answer, answer.startsWith("HTTP/1.1 200"))
        assertEquals("12345678", answer.substringAfter("\r\n\r\n").split("\r\n").filterIndexed { i, _ -> i % 2 == 1 }.joinToString(""))
        assertEquals("both streams are given back", 2, released)
        keepPipe { Eight(breaksAt = 0) }
        assertTrue("nothing takes its place", ask().startsWith("HTTP/1.1 404"))
        assertEquals(3, released)
    }

    private fun keepPipe(open: () -> DataSource) {
        keep(key = "", length = -1L, open)
        val session = sessions.getValue(played)
        session.javaClass.getMethod("setOnce", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(session, true)
    }

    /** A computer has an order of its own, and a song for which the listener chose one extension. */
    @Test
    fun onlyTheSourcesThatWereNamedAreAsked() {
        val computer = PhoneStreamRelay.Speaker(refused = setOf("first"), wanted = listOf("third", "first"))
        assertTrue(computer.plays("third", "flac"))
        assertFalse("refused although named", computer.plays("first", "flac"))
        assertFalse(computer.plays("second", "flac"))
        keep(refuses = false)
        assertTrue("another choice uses the stream that is open", ask(speaker = computer).startsWith("HTTP/1.1 404"))
    }

    /** Every source has only the clean version of the explicit song, so the first one plays, and so it does the next time. */
    @Test
    fun aSongThatIsOnlyThereInItsOtherVersionStillPlays() {
        val asked = ArrayList<String>()
        fun clean(id: String) = object : BuiltInProvider {
            override val providerId = id
            override val displayName = id
            override val capabilities = setOf(ProviderCapability.MATCH, ProviderCapability.STREAM)
            override suspend fun matchTrack(track: TrackDescriptor): PluginHostResult<MatchResult> {
                asked += id
                val extras = Bundle().apply { putBoolean(RecordingIdentity.EXTRA_MATCHED_EXPLICIT, false) }
                return PluginHostResult.Success(MatchResult(matched = true, matchedTitle = track.title, extras = extras))
            }
            override suspend fun resolveStream(track: TrackDescriptor, previousMatch: MatchResult?): PluginHostResult<StreamResult> {
                val audio = File(context.cacheDir, "relay-$id.m4a").apply { writeText("12345678") }
                val file = ParcelFileDescriptor.open(audio, ParcelFileDescriptor.MODE_READ_ONLY)
                return PluginHostResult.Success(
                    StreamResult(transportType = PluginContract.TransportType.SEEKABLE_FD, seekable = true, streamFd = file, audio = AudioMetadata(mimeType = "audio/mp4")),
                )
            }
        }
        val host = PluginHost(context, builtInProviders = listOf(clean("one"), clean("two")))
        host.orderingStore.setProviderOrder(ProviderCapability.STREAM, listOf("one", "two"))
        ReflectionHelpers.setField(SpotishitPlugins, "started", host)
        PlaybackCache.noteExplicit(id)
        try {
            for (skips in listOf(false, true)) {
                asked.clear()
                assertTrue(ask(speaker = PhoneStreamRelay.Speaker(skipsMisses = skips)).endsWith("12345678"))
                PhoneStreamRelay.clear()
            }
            assertEquals("the next time only the source that plays is asked", listOf("one"), asked)
        } finally {
            ReflectionHelpers.getField<MutableSet<String>>(PlaybackCache, "explicitTracks").clear()
            ReflectionHelpers.setField(SpotishitPlugins, "started", null)
            host.close()
        }
    }

    private class Refusing : BaseDataSource(true) {
        override fun open(dataSpec: DataSpec): Long = throw IOException("403")
        override fun getUri(): Uri? = null
        override fun close() = Unit
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
    }

    /** The eight bytes of the song, of which only the ones before [breaksAt] arrive. */
    private class Eight(private val breaksAt: Int = 8) : BaseDataSource(true) {
        private var at = 0
        override fun open(dataSpec: DataSpec): Long {
            at = dataSpec.position.toInt()
            return 8L - at
        }
        override fun getUri(): Uri = Uri.parse("https://example.invalid/a")
        override fun close() = Unit
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (at >= 8) return -1
            if (at >= breaksAt) throw IOException("connection reset")
            buffer[offset] = ('1'.code + at++).toByte()
            return 1
        }
    }
}
