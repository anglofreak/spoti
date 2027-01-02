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

package com.music.spotui.cache

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.music.spotui.cache.PredictiveCache.Tier
import com.music.spotui.data.entity.SongsModel
import java.io.File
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
import org.robolectric.util.ReflectionHelpers

/**
 * The length recorded for a stream that names none. A prepared player keeps the part of the entry it
 * writes to itself, so a copy made meanwhile reads the whole song and stores only its beginning; the
 * song must not be taken to end there.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReadLengthTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val track = "4Do4JWdvKWwIAuR0e931Zb"
    private val key = "extension|first|lossless|spotify:track:$track|asset"
    private val song = SongsModel(1, "Song", "Album", "Artist", "", "https://open.spotify.com/track/$track", track, durationMs = 200_000)
    private val job = PrefetchJob(song, Tier.NEXT, wholeSong = true, batch = 1L, index = 0)
    private val part = PlaybackCache.FRAGMENT_BYTES
    private val whole = part * 2 + 1_234L
    private lateinit var cache: SimpleCache

    @Before
    fun setUp() {
        cache = SimpleCache(File(app.cacheDir, "read-length-${System.nanoTime()}"), NoOpCacheEvictor(), StandaloneDatabaseProvider(app))
        ReflectionHelpers.setField(PlaybackCache, "facade", cache)
        ReflectionHelpers.setField(PlaybackCache, "appContext", app)
    }

    @After
    fun tearDown() {
        ReflectionHelpers.setField(PlaybackCache, "facade", null)
        ReflectionHelpers.setField(PlaybackCache, "appContext", null)
        cache.release()
    }

    private fun copy() = CacheWrites().write(
        app, job, CacheTarget(key, -1L, WHOLE_SONG), Uri.parse("https://source.example/song.flac"),
        ByteArrayDataSource(ByteArray(whole.toInt()) { it.toByte() }), null,
    )

    @Test
    fun aCopyBesideAPlayerThatWritesKeepsTheLengthOfTheSong() {
        store(key, part)
        val held = cache.startReadWrite(key, part, -1L)

        copy()

        assertEquals("what the player left to the copy", part, PlaybackCache.cachedPrefixBytes(app, key))
        assertEquals(whole, PlaybackCache.contentLength(app, key))
        assertFalse(PlaybackCache.isFullyCached(app, key))
        cache.releaseHoleSpan(held)
        copy()
        assertTrue("completed later", PlaybackCache.isFullyCached(app, key))
    }

    @Test
    fun aWholeCopyHasTheLengthThatWasRead() {
        copy()
        assertEquals(whole, PlaybackCache.contentLength(app, key))
        assertTrue(PlaybackCache.isFullyCached(app, key))
    }

    @Test
    fun aKnownLengthIsNotReplaced() {
        PlaybackCache.recordReadLength(app, key, whole)
        PlaybackCache.recordReadLength(app, key, part)
        assertEquals(whole, PlaybackCache.contentLength(app, key))
    }

    @Test
    fun copiesThatEndBeforeTheirSongAreRemoved() {
        val good = "extension|first|lossless|spotify:track:1Do4JWdvKWwIAuR0e931Zb|asset"
        val opening = "extension|first|lossless|spotify:track:2Do4JWdvKWwIAuR0e931Zb|asset"
        val held = "extension|first|lossless|spotify:track:3Do4JWdvKWwIAuR0e931Zb|asset"
        val owner = Any()
        for (cut in listOf(key, held)) {
            store(cut, part)
            PlaybackCache.recordStreamMetadata(app, cut, part)
        }
        store(good, 5_000L)
        PlaybackCache.recordStreamMetadata(app, good, 5_000L)
        store(opening, part)
        PlaybackCache.recordStreamMetadata(app, opening, whole)
        PlaybackCache.hold(owner, held)

        PlaybackCache.removeCutCopies(app)

        PlaybackCache.drop(owner)
        assertEquals("the song that plays stays", setOf(good, opening, held), cache.keys.toSet())
    }

    private fun store(key: String, length: Long) {
        val span = cache.startReadWrite(key, 0L, length)
        val file = cache.startFile(key, 0L, length)
        file.writeBytes(ByteArray(length.toInt()) { it.toByte() })
        cache.commitFile(file, length)
        cache.releaseHoleSpan(span)
    }
}
