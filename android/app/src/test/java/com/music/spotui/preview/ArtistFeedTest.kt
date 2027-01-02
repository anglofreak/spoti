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

package com.music.spotui.preview

import android.app.Application
import android.net.ConnectivityManager
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.library.BlockedArtists
import com.music.spotui.stream.Tune
import com.music.spotui.update.NetworkNotice
import java.nio.ByteBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What an artist's previews consist of, and who is left out of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArtistFeedTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun nothingBlocked() {
        Tune.prefs(context).edit().clear().commit()
        BlockedArtists.reopen(context)
    }

    private fun id(n: Int) = n.toString().padStart(22, '0')

    private fun song(n: Int, artist: String = "One", playable: Boolean? = null) =
        SongsModel(n, "Song $n", "Album", artist, "cover$n", "", spotifyTrackId = id(n), spotifyPlayable = playable)

    private fun item(n: Int, artist: String = "One", canvas: String = "") =
        SpotifyWatchFeed.Item(id(n), "Song $n", artist, "Album", "cover$n", "https://p.scdn.co/mp3-preview/$n", canvas, emptyList(), emptyList())

    private fun page(vararg items: SpotifyWatchFeed.Item) = SpotifyWatchFeed.Page(items.toList(), byteArrayOf(1), emptyList())

    private fun choose(page: SpotifyWatchFeed.Page?, songs: List<SongsModel>, withClip: Set<Int>, asked: MutableList<Int> = ArrayList()) =
        runBlocking { ArtistFeed.choose(page, songs) { asked += it.id; it.id in withClip } }

    @Test
    fun theFeedOfTheServiceComesFirst() {
        val asked = ArrayList<Int>()
        val found = choose(page(item(1, canvas = "https://canvaz.scdn.co/1.mp4"), item(2)), listOf(song(3)), setOf(3), asked)
        found as ArtistFeed.Previews.Feed
        assertEquals("cover1", found.cover)
        assertEquals("https://canvaz.scdn.co/1.mp4", found.canvas)
        assertTrue("no clip is looked for", asked.isEmpty())
    }

    @Test
    fun withoutAFeedThePopularSongsShowFromTheFirstWithAClip() {
        for (answer in listOf(null, page())) {
            val found = choose(answer, listOf(song(1), song(2), song(3)), setOf(2)) as ArtistFeed.Previews.Clips
            assertEquals(listOf(2, 3), found.songs.map { it.id })
            assertEquals("cover2", found.cover)
            assertEquals("", found.canvas)
        }
    }

    @Test
    fun withoutAnyClipThereAreNoPreviews() {
        assertSame(ArtistFeed.Previews.None, choose(page(), emptyList(), emptySet()))
        val asked = ArrayList<Int>()
        assertSame(ArtistFeed.Previews.None, choose(null, (1..20).map { song(it) }, emptySet(), asked))
        assertEquals("only a few songs are asked for", 5, asked.size)
        // A song that cannot be played and one without an id of the catalogue have none.
        assertSame(ArtistFeed.Previews.None, choose(null, listOf(song(1, playable = false), song(2).copy(spotifyTrackId = "")), setOf(1, 2)))
    }

    @Test
    fun songsOnTheNeverPlayListAreLeftOut() {
        val previews = ArtistFeed.Previews.Feed(page(item(1, "One, Two"), item(2, "Two"), item(3, "One")))
        assertSame(previews, ArtistFeed.allowed(context, previews, id(90), "One"))

        BlockedArtists.set(context, "", "Two", true)
        val rest = ArtistFeed.allowed(context, previews, id(90), "One") as ArtistFeed.Previews.Feed
        assertEquals(listOf(id(3)), rest.page.items.map { it.trackId })
        assertSame("the feed goes on where the service left off", previews.page.next, rest.page.next)
        assertNull(ArtistFeed.allowed(context, ArtistFeed.Previews.Clips(listOf(song(3, "Two"))), id(90), "One"))
        assertNull(ArtistFeed.allowed(context, ArtistFeed.Previews.None, id(90), "One"))
    }

    @Test
    fun aBlockedArtistPlaysInTheirOwnPreviews() {
        BlockedArtists.set(context, id(90), "One", true)
        val previews = ArtistFeed.Previews.Clips(listOf(song(1), song(2)))
        assertSame(previews, ArtistFeed.allowed(context, previews, id(90), "One"))
        assertNull("but not in those of another artist", ArtistFeed.allowed(context, previews, id(91), "Three"))
    }

    @Test
    fun offlineNothingIsKnownAndNothingIsKept() = runBlocking {
        // Another test may have left what the app knew of the network last.
        NetworkNotice::class.java.getDeclaredField("lastSnapshot").apply { isAccessible = true }.set(null, null)
        val network = shadowOf(context.getSystemService(ConnectivityManager::class.java))
        network.setDefaultNetworkActive(false)
        network.setActiveNetworkInfo(null)
        // Null says that nothing could be asked. The card is then left out, and the next visit asks again.
        assertNull(ArtistFeed.find(context, id(70), listOf(song(1))))
        assertNull(ArtistFeed.known(id(70)))
    }

    @Test
    fun anArtistWithoutAnIdHasNoPreviews() = runBlocking {
        assertSame(ArtistFeed.Previews.None, ArtistFeed.find(context, "", listOf(song(1))))
        assertNull(ArtistFeed.known(""))
    }

    /** One flat colour as a video holds it, and what the card shows of it. */
    private fun scaled(y: Int, u: Int, v: Int, width: Int = 72, height: Int = 128): Int {
        fun plane(value: Int, w: Int, h: Int, step: Int) = PictureScaler.Plane(ByteBuffer.wrap(ByteArray(w * h * step) { value.toByte() }), step, w * step)
        val pixels = PictureScaler(9, 13).scale(plane(y, width, height, 1), plane(u, width / 2, height / 2, 2), plane(v, width / 2, height / 2, 2), 0, 0, width, height)
        assertEquals(1, pixels.toSet().size)
        return pixels[0].toInt() and 0xFFFF
    }

    @Test
    fun picturesKeepTheirColours() {
        assertEquals(0x0000, scaled(16, 128, 128))
        assertEquals(0xFFFF, scaled(235, 128, 128))
        val red = scaled(81, 90, 240)
        assertTrue("$red", red shr 11 >= 30 && (red shr 5 and 63) <= 2 && (red and 31) <= 1)
    }

    @Test
    fun picturesAreCutAroundTheirMiddle() {
        // Dark on the outer thirds and light in the middle: a square cut out of it is light all over.
        val width = 90
        val height = 30
        val light = ByteArray(width * height) { i -> if (i % width in 30 until 60) 235.toByte() else 16 }
        val none = PictureScaler.Plane(ByteBuffer.wrap(ByteArray(45 * 15) { 128.toByte() }), 1, 45)
        val pixels = PictureScaler(10, 10).scale(PictureScaler.Plane(ByteBuffer.wrap(light), 1, width), none, none, 0, 0, width, height)
        assertTrue(pixels.all { it.toInt() and 0xFFFF == 0xFFFF })
    }
}
