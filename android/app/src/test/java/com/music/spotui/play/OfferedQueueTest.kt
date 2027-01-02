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
import android.os.Looper
import androidx.compose.runtime.MutableState
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.MyApplication
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.TrackRepeat
import com.music.spotui.hide.HiddenSongs
import com.music.spotui.library.AiArtists
import com.music.spotui.library.FirstArtists
import com.music.spotui.library.SongArtists
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistRole
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.SleepTimer
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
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

/** Which lists play without the songs of listed artists, and that nothing the listener chose changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OfferedQueueTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var state: CurrentSongState
    private val radio = SpotifyPlaybackContext.playlist("37i9dQZF1E8NOWUFo7abcd")!!
    private val mix = SpotifyPlaybackContext.playlist("37i9dQZF1E38NOWUFo7abc")!!
    private val others = SpotifyPlaybackContext.playlist("37i9dQZF1DXcBWIGoYBM5M")!!
    private val own = SpotifyPlaybackContext.playlist("0ownPlaylist0000000001")!!
    private val songs = List(12) {
        SongsModel(9000 + it, "Offered $it", "Album", "Artist $it", "", "spotify:track:${song(it)}", spotifyTrackId = song(it), durationMs = 200_000)
    }
    private val all = (0..11).toList()

    /** The songs 1, 4 and 5 are by listed artists. */
    private val listed = setOf(1, 4, 5)
    private val reader = SongArtists.reader

    private fun song(n: Int) = "3%09dofferedsongs".format(n)
    private fun artist(n: Int) = "3%09dartistnumber".format(n)

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SpotifySession.changeSession(context, "", "")
        context.getSharedPreferences("settings_prefs", 0).edit().clear().commit()
        AiArtists.reopen()
        AiArtists.source = { listed.joinToString("\n") { "x,${artist(it)}" }.byteInputStream() }
        FirstArtists.catalogOpen = { true }
        SongArtists.reader = { Result.failure(java.io.IOException("offline")) }
        PlaylistEdit.rememberRole(others.id, PlaylistRole.NONE, HomeCache.generation())
        PlaylistEdit.rememberRole(own.id, PlaylistRole.OWNER, HomeCache.generation())
        state = CurrentSongState()
        SongPlayer.bindState(state)
        LocalShuffle.set("off")
    }

    @After
    fun tearDown() {
        SleepTimer.off(context)
        LocalShuffle.set("off")
        settle()
        SongPlayer.unbindState(state)
        SongArtists.reader = reader
        AiArtists.reopen()
        context.getSharedPreferences("settings_prefs", 0).edit().clear().commit()
        File(context.noBackupFilesDir, "ai-artists").delete()
    }

    private fun turnOn(known: Boolean = true) {
        AiArtists.set(context, true)
        settle()
        if (known) learn(all)
    }

    /** The artists come with an answer of the catalog, which is read on another thread. */
    private fun learn(rows: Iterable<Int>) = thread { rows.forEach { FirstArtists.note(context, song(it), artist(it)) } }.join()

    private fun settle() {
        runBlocking { AiArtists.settle() }
        idle()
    }

    /** Lets work on other threads end and its answers arrive. */
    private fun idle() = repeat(8) {
        Thread.sleep(10)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun rows() = state.queue.value.map { it.id - 9000 }
    private fun playing() = state.songId.value - 9000

    private fun play(from: List<SongsModel>, index: Int) {
        val song = from[index]
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, "")
    }

    private fun start(from: SpotifyPlaybackContext?, index: Int = 0, shown: List<SongsModel> = songs) {
        state.replaceQueueByUser(shown, from)
        play(shown, index)
        idle()
    }

    @Test
    fun withTheSwitchOffEveryListIsWhole() {
        learn(all)
        for (list in listOf(radio, mix, others, own, null)) {
            start(list)
            assertEquals(all, rows())
            assertTrue(state.leftOut.isEmpty())
        }
        LocalShuffle.set("shuffle")
        start(radio)
        assertEquals(all.toSet(), rows().toSet())
    }

    @Test
    fun aRadioAndAMixPlayWithoutListedArtists() {
        turnOn()
        for (list in listOf(radio, mix)) {
            start(list, index = 3)
            assertEquals(all - listed, rows())
            assertEquals(3, playing())
            assertEquals(2, state.songIndex.value)
        }
    }

    @Test
    fun theListenersOwnListsAreNeverTouched() {
        turnOn()
        val lists = listOf(own, SpotifyPlaybackContext.likedSongs(), null,
            // "On Repeat", "Your Top Songs", "This Is", and a playlist of which nothing is known.
            SpotifyPlaybackContext.playlist("37i9dQZF1Epm0000000001"), SpotifyPlaybackContext.playlist("37i9dQZF1FfooBar000001"),
            SpotifyPlaybackContext.playlist("37i9dQZF1DZ06evO000001"), SpotifyPlaybackContext.playlist("0nobodyKnowsThisOne001"))
        for (list in lists) for (mode in listOf("off", "shuffle", "smart_shuffle", "album_shuffle")) {
            LocalShuffle.set("off")
            LocalShuffle.set(mode)
            start(list)
            assertEquals("$list $mode", all.toSet(), rows().filter { it in all }.toSet())
            assertTrue(state.leftOut.isEmpty())
        }
    }

    @Test
    fun somebodyElsesPlaylistIsWholeInItsOrderAndNotWhenShuffled() {
        turnOn()
        start(others)
        assertEquals(all, rows())
        LocalShuffle.set("shuffle")
        idle()
        assertEquals((all - listed).toSet(), rows().toSet())
        assertEquals(0, playing())
        LocalShuffle.set("off")
        idle()
        assertEquals(all, rows())
        assertEquals(0, playing())
        for (mode in listOf("shuffle", "smart_shuffle", "album_shuffle")) {
            LocalShuffle.set("off")
            LocalShuffle.set(mode)
            start(others)
            assertFalse(mode, rows().any { it in listed })
        }
    }

    @Test
    fun aTappedSongPlaysAlsoWhenItsArtistIsListed() {
        turnOn()
        start(radio, index = 4)
        assertEquals(4, playing())
        assertEquals(all - setOf(1, 5), rows())
        play(state.queue.value, rows().indexOf(6))
        idle()
        assertEquals(6, playing())
        assertFalse(rows().any { it == 1 || it == 5 })
        LocalShuffle.set("shuffle")
        start(others, index = 5)
        assertEquals(5, playing())
        assertFalse(rows().any { it == 1 || it == 4 })
    }

    @Test
    fun aListOfListedArtistsOnlyPlaysAsItIs() {
        turnOn()
        val only = songs.filterIndexed { i, _ -> i in listed }
        start(radio, shown = only)
        assertEquals(listOf(1, 4, 5), rows())
        assertEquals(1, state.startOrdered(only, radio)!!.id - 9000)
        assertEquals(setOf(1, 4, 5), state.startShuffled(only, radio)!!.let { rows().toSet() })
    }

    @Test
    fun buttonsStartWithASongThatIsChosen() {
        turnOn()
        val first = songs.drop(4)
        assertEquals(6, state.startOrdered(first, radio)!!.id - 9000)
        assertFalse(rows().any { it in listed })
        repeat(20) { assertFalse(state.startShuffled(songs, others)!!.id - 9000 in listed) }
        assertEquals(0, state.startOrdered(songs, others)!!.id - 9000)
        assertEquals("in its own order the list is whole", all, rows())
    }

    @Test
    fun songsQueuedByHandPlay() {
        turnOn()
        start(radio)
        assertTrue(PlaybackQueue.enqueue(state, songs[4]))
        assertEquals(4, rows()[1])
        play(state.queue.value, 1)
        idle()
        assertEquals(4, playing())
        play(state.queue.value, 2)
        idle()
        assertFalse(playing() in listed)
    }

    @Test
    fun turningItOnAndOffWhileARadioPlays() {
        SongArtists.reader = answering
        start(radio, index = 4)
        soundIsHeard()
        turnOn(known = false)
        repeat(100) { if (rows().size == 12) idle() }
        assertEquals("the song that plays goes on", 4, playing())
        assertEquals("only what is still to come is looked up", all - 5, rows())
        AiArtists.set(context, false)
        idle()
        assertEquals(all, rows())
        assertEquals(4, playing())
        assertEquals(4, state.songIndex.value)
    }

    @Test
    fun anAllowedArtistComesBackAndGoesAgain() {
        turnOn()
        start(radio, index = 0)
        assertEquals(all - listed, rows())
        AiArtists.allow(context, artist(4), "Four")
        idle()
        assertEquals(all - setOf(1, 5), rows())
        AiArtists.allow(context, artist(4), null)
        idle()
        assertEquals(all - listed, rows())
    }

    @Test
    fun artistsThatAreNotKnownAreLookedUpWhileTheFirstSongPlays() {
        turnOn(known = false)
        var requests = 0
        SongArtists.reader = { ids ->
            requests++
            Result.success(ids.map { SpotifyTrack(id = it, artists = listOf(SpotifySimpleArtist(artist(it.substring(1, 10).toInt()), "x"))) })
        }
        start(radio)
        repeat(100) { if (requests == 0 || rows().size == 12) idle() }
        assertEquals(1, requests)
        assertEquals(all - listed, rows())
        play(state.queue.value, 1)
        idle()
        assertEquals(1, requests)
    }

    @Test
    fun withoutAnAnswerNothingIsBlocked() {
        turnOn(known = false)
        start(radio)
        assertEquals(all, rows())
    }

    @Test
    fun songsThatWereLeftOutStayOutWhenTheirArtistsAreForgotten() {
        turnOn()
        start(radio)
        FirstArtists.clear()
        play(state.queue.value, 1)
        idle()
        assertEquals(all - listed, rows())
    }

    @Test
    fun rowsThatLoadLaterComeWithoutThem() {
        turnOn()
        start(radio, shown = songs.take(3))
        assertEquals(listOf(0, 2), rows())
        assertTrue(state.followLoadedList(songs, radio))
        idle()
        assertEquals(all - listed, rows())
    }

    @Test
    fun aRestoredRadioGoesOnWithoutThem() {
        turnOn()
        state.restoreQueue(songs, radio, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true)
        play(songs, 2)
        idle()
        assertEquals(all - listed, rows())
        assertEquals(2, playing())
    }

    @Test
    fun aRadioGetsAsManyOtherSongs() {
        turnOn()
        val alike = OfferedQueue.alike
        var asked = 0
        OfferedQueue.alike = {
            asked++
            learn(1..60)
            listOf(4, 40, 41, 2, 42, 43, 44).map { n ->
                SongsModel(9000 + n, "Offered $n", "Album", "Artist $n", "", "spotify:track:${song(n)}", spotifyTrackId = song(n), durationMs = 200_000)
            }
        }
        try {
            start(mix)
            assertEquals("a mix is a list with an end of its own", 9, rows().size)
            start(radio)
            repeat(100) { if (rows().size < 12) idle() }
            assertEquals(all - listed + listOf(40, 41, 42), rows())
            assertEquals(1, asked)
            play(state.queue.value, 1)
            idle()
            assertEquals("once", 12, rows().size)
        } finally {
            OfferedQueue.alike = alike
        }
    }

    /** The list has 110 KB; reading it takes a small phone longer than one frame. */
    @Test
    fun theListIsNeverReadOnTheMainThread() {
        var elsewhere = 0
        val here = ArrayList<String>()
        turnOn(known = false)
        AiArtists.opened = {
            if (Looper.myLooper() == Looper.getMainLooper()) here += Throwable().stackTrace.drop(2).take(6).joinToString(" < ") { it.methodName } else elsewhere++
        }
        fun forgetList() = AiArtists::class.java.getDeclaredField("held").apply { isAccessible = true }.set(AiArtists, java.lang.ref.WeakReference<LongArray>(null))
        learn(all)
        for (list in listOf(radio, mix, others, own)) for (mode in listOf("off", "shuffle", "smart_shuffle")) {
            LocalShuffle.set(mode)
            forgetList()
            start(list, index = 3)
            state.startOrdered(songs, list)
            state.startShuffled(songs, list)
            state.replaceQueueByUser(songs.take(6), list)
            state.followLoadedList(songs, list)
            forgetList()
            play(state.queue.value, 1)
            idle()
        }
        AiArtists.allow(context, artist(4), "Four")
        idle()
        for (n in all) FirstArtists.note(context, song(n + 20), artist(n))
        idle()
        assertEquals(emptyList<String>(), here.distinct())
        assertTrue(elsewhere > 0)
    }

    @Test
    fun artistsThatTheMainThreadLearnsAreComparedAMomentLater() {
        turnOn(known = false)
        start(radio)
        assertEquals(all, rows())
        for (n in all) FirstArtists.note(context, song(n), artist(n))
        repeat(100) { if (rows().size == 12) idle() }
        assertEquals(all - listed, rows())
    }

    @Test
    fun previousGoesBackToATappedSongOfAListedArtist() {
        turnOn()
        start(radio, index = 4)
        val next = rows().indexOf(6)
        play(state.queue.value, next)
        idle()
        assertEquals(6, playing())
        assertEquals("it was heard", all - setOf(1, 5), rows())
        play(state.queue.value, next)
        idle()
        assertEquals(4, state.queue.value[state.songIndex.value - 1].id - 9000)
        play(state.queue.value, state.songIndex.value - 1)
        idle()
        assertEquals(4, playing())
        LocalShuffle.set("shuffle")
        start(others, index = 5)
        play(state.queue.value, 1)
        idle()
        assertEquals(5, rows()[0])
    }

    @Test
    fun aRadioOfWhichOnlyListedSongsAreNotHiddenPlaysThem() {
        turnOn()
        val list = HiddenSongs.of(radio, null)
        val free = songs.filterNot { it.id - 9000 in listed }
        free.forEach { HiddenSongs.set(context, list, it.spotifyTrackId, true) }
        try {
            start(radio, index = 1)
            assertEquals(listOf(1, 4, 5), rows())
            assertEquals(1, state.startOrdered(songs, radio)!!.id - 9000)
            assertEquals(listOf(1, 4, 5), rows())
            state.startShuffled(songs, radio)
            assertEquals(setOf(1, 4, 5), rows().toSet())
        } finally {
            free.forEach { HiddenSongs.set(context, list, it.spotifyTrackId, false) }
        }
    }

    /** The catalog's answer about songs; those from 20 on are by the same artists as the first ones. */
    private val answering: suspend (List<String>) -> Result<List<SpotifyTrack>> = { ids ->
        Result.success(ids.map { SpotifyTrack(id = it, artists = listOf(SpotifySimpleArtist(artist(it.substring(1, 10).toInt() % 20), "x"))) })
    }

    /** Without a player of its own the state would say that the song is paused. */
    @Suppress("UNCHECKED_CAST")
    private fun soundIsHeard() {
        (CurrentSongState::class.java.getDeclaredField("_playingState").apply { isAccessible = true }.get(state) as MutableState<Boolean>).value = true
    }

    private fun added(vararg rows: Int) = rows.map { n ->
        SongsModel(9000 + n, "Offered $n", "Album", "Artist $n", "", "spotify:track:${song(n)}", spotifyTrackId = song(n), durationMs = 200_000)
    }

    /** Songs that Autoplay put after the list [from] before the switch was turned on. */
    private fun autoplay(from: SpotifyPlaybackContext?, songs: List<SongsModel>) {
        start(from)
        state.noteRecommended(songs)
        state.noteReasons(songs) { listOf(Reason.like("Offered 11", song(11))) }
        PlaybackQueue.extend(state, songs)
        SongArtists.reader = answering
    }

    @Test
    fun turnedOnItAlsoTakesOutWhatAutoplayHasAdded() {
        // 21, 24 and 25 are by the listed artists 1, 4 and 5.
        autoplay(own, added(21, 22, 23, 24, 25, 26))
        turnOn(known = false)
        play(state.queue.value, 0)
        repeat(100) { if (rows().size == 18) idle() }
        assertEquals("the listener's own songs stay", all + listOf(22, 23, 26), rows())
        AiArtists.set(context, false)
        idle()
        assertEquals(all + listOf(22, 23, 26), rows())
    }

    /** Without that song in the queue its timer would end, and the music would go on. */
    @Test
    fun theSongAfterWhichTheMusicStopsStays() {
        SongArtists.reader = answering
        start(radio, index = 2)
        soundIsHeard()
        SleepTimer.afterSong(context, state, songs[4])
        turnOn(known = false)
        repeat(100) { if (5 in rows()) idle() }
        assertTrue(4 in rows())
        assertFalse(5 in rows())
        assertTrue(SleepTimer.isAfterSong(state, songs[4]))
        SleepTimer.off(context)

        autoplay(own, added(21, 22, 23, 24, 25, 26))
        SleepTimer.afterSong(context, state, state.queue.value.first { it.id == 9024 })
        play(state.queue.value, 0)
        repeat(100) { if (25 in rows()) idle() }
        assertEquals(all + listOf(22, 23, 24, 26), rows())
        assertTrue(SleepTimer.isAfterSong(state, state.queue.value.first { it.id == 9024 }))
    }

    @Test
    fun whatFollowsAListedArtistStaysWhenNothingElseDoes() {
        autoplay(own, added(21, 24, 25))
        turnOn(known = false)
        play(state.queue.value, 0)
        idle()
        assertEquals(all + listOf(21, 24, 25), rows())
        assertTrue("their artists were looked up", FirstArtists.of(song(24)) != 0L)
    }

    /** Others for the songs that were left out are asked for again when the next song starts, but not once they came. */
    @Test
    fun withoutAnAnswerTheOthersComeLater() {
        val before = OfferedQueue.alike
        var requests = 0
        var online = false
        OfferedQueue.alike = { requests++; if (online) added(*(30..60).toList().toIntArray()) else emptyList() }
        try {
            turnOn()
            start(radio)
            soundIsHeard()
            play(state.queue.value, 1)
            idle()
            val short = rows().size
            assertTrue("it was asked for", requests > 0)
            assertTrue("nothing came", rows().none { it >= 30 })
            online = true
            play(state.queue.value, 2)
            idle()
            assertEquals("three were left out", short + 3, rows().size)
            val asked = requests
            play(state.queue.value, 3)
            idle()
            assertEquals(asked, requests)
        } finally {
            OfferedQueue.alike = before
        }
    }

    @Test
    fun whoseListItIs() {
        assertEquals(OfferedQueue.Whose.OWN, OfferedQueue.whose(null))
        assertEquals(OfferedQueue.Whose.OWN, OfferedQueue.whose(own))
        assertEquals(OfferedQueue.Whose.OTHERS, OfferedQueue.whose(others))
        assertEquals(OfferedQueue.Whose.CHOSEN, OfferedQueue.whose(radio))
        assertEquals("Discover Weekly", OfferedQueue.Whose.CHOSEN, OfferedQueue.whose(SpotifyPlaybackContext.playlist("37i9dQZEVXcJZyENOWUFo7")))
        assertTrue(OfferedQueue.isRadio(radio))
        assertFalse(OfferedQueue.isRadio(mix))
        assertFalse(OfferedQueue.isRadio(others))
        assertNull(SpotifyPlaybackContext.playlist(""))
    }
}
