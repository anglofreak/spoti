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

package com.music.spotui.play

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.replay.compat.Song as ReplaySong
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.stream.Tune
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests Forgotten songs first using Replay's history without keeping a second copy in memory. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ForgottenSongsFirstTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        Tune.prefs(context).edit().clear().commit()
        ListeningStats.init(context)
        ListeningStats.clear()
        LocalShuffle.set("off")
    }

    @After
    fun tearDown() {
        LocalShuffle.set("off")
        Tune.prefs(context).edit().clear().commit()
        ListeningStats.clear()
    }

    private fun trackId(n: Int): String = "forgottenTrackId" + n.toString().padStart(6, '0')

    private fun song(n: Int, album: String = "Album $n") = SongsModel(
        id = 9000 + n,
        title = "Song $n",
        album = album,
        singer = "Artist $n",
        coverUri = "cover:$album",
        url = "spotify:track:${trackId(n)}",
        spotifyTrackId = trackId(n),
        durationMs = 180_000,
    )

    private fun recordHeardNow(n: Int) {
        ListeningStats.record(
            ReplaySong(
                videoId = trackId(n),
                title = "Song $n",
                artist = "Artist $n",
                thumbnailUrl = null,
                durationMs = 180_000L,
            ),
            playedMs = 120_000L,
            countsAsPlay = true,
        )
    }

    @Test
    fun offByDefaultReturnsEmptyAndLeavesShuffleNormal() {
        assertFalse(ShuffleRules.current().forgottenFirst)
        (1..5).forEach(::recordHeardNow)
        val list = (1..10).map { song(it) }
        assertTrue(ShuffleRules.current().forgotten(list).isEmpty())
    }

    @Test
    fun putsUnheardSongsBeforeRecentlyHeardAndStaysRandomWithin() {
        Tune.prefs(context).edit().putBoolean(ShuffleRules.KEY_FORGOTTEN, true).commit()
        // Songs 1..6 were heard today in Replay; songs 7..16 were never heard.
        (1..6).forEach(::recordHeardNow)
        val list = (1..16).map { song(it) }
        val forgottenIds = (7..16).map { 9000 + it }.toSet()
        val heardIds = (1..6).map { 9000 + it }.toSet()

        val firstRun = LocalShuffle.order(list).map { it.id }
        assertEquals(16, firstRun.size)
        assertTrue("all forgotten songs come first", firstRun.take(10).all { it in forgottenIds })
        assertTrue("heard songs follow", firstRun.drop(10).all { it in heardIds })

        // Still random within the forgotten songs across shuffles.
        val orders = (1..6).map { LocalShuffle.order(list).take(10).map { it.id } }.toSet()
        assertTrue("forgotten group should shuffle randomly", orders.size > 1)
    }

    @Test
    fun worksWithAlbumShuffle() {
        Tune.prefs(context).edit().putBoolean(ShuffleRules.KEY_FORGOTTEN, true).commit()
        // Album A (songs 1, 2) was heard recently; Album B (songs 3, 4) was never heard.
        recordHeardNow(1)
        recordHeardNow(2)
        val list = listOf(song(1, "A"), song(2, "A"), song(3, "B"), song(4, "B"))
        LocalShuffle.set("album_shuffle")
        val ordered = LocalShuffle.order(list).map { it.id }
        assertEquals(listOf(9003, 9004, 9001, 9002), ordered)
    }
}
