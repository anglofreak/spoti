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
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.QueueDetails
import com.music.spotui.data.preferences.loadLastPlaybackSession
import com.music.spotui.data.preferences.resetSessionMemoryForTest
import com.music.spotui.data.preferences.saveLastPlayback
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.TrackRepeat
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.ui.repository.AppRepository
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Why a song is in the queue: only what was known when the app chose it, as long as the queue is there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WhySongTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var state: CurrentSongState
    private val songs = List(6) { song(it) }
    private val radio = SpotifyPlaybackContext.playlist("37i9dQZF1E8NOWUFo7abcd")!!

    private fun song(n: Int) = SongsModel(
        7000 + n, "Why $n", "Album", "Artist $n", "", "spotify:track:${id(n)}", spotifyTrackId = id(n), durationMs = 200_000,
    )

    private fun id(n: Int) = "3%09dwhythissongs".format(n)

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        LocalShuffle.set("off")
        state = CurrentSongState()
        SongPlayer.bindState(state)
    }

    @After
    fun tearDown() = SongPlayer.unbindState(state)

    private fun start(list: List<SongsModel> = songs, from: SpotifyPlaybackContext? = null, row: Int = 0) {
        state.replaceQueueByUser(list, from)
        play(list[row], row)
    }

    /** The state saves a started list by itself, out of sight. A late save would replace the one of the test. */
    private fun awaitOwnSave() {
        val writer = CurrentSongState::class.java.getDeclaredField("sessionWriter").apply { isAccessible = true }.get(state) as ExecutorService
        writer.submit {}.get(30, TimeUnit.SECONDS)
    }

    private fun play(song: SongsModel, row: Int) = state.updateSongState("", song.title, song.singer, true, song.id, row, "")

    private fun words(reasons: List<Reason>, song: SongsModel = songs[1], now: Long = NOW, nameOf: suspend (Reason) -> Reason? = { null }) =
        runBlocking { WhySong.inWords(reasons, song, now, nameOf).map { it.text } }

    @Test
    fun whatTheListenerChoseHasNoReason() {
        start()
        for (song in songs) assertEquals(emptyList<Reason>(), WhySong.of(state, song))
        start(from = SpotifyPlaybackContext.playlist("37i9dQZF1DXcBWIGoYBM5M"))
        assertEquals(emptyList<Reason>(), WhySong.of(state, songs[2]))
        assertEquals(emptyList<Reason>(), WhySong.of(state, null))
        assertEquals(emptyList<Reason>(), WhySong.of(null, songs[0]))
    }

    @Test
    fun aSongOfARadioSaysSoUnlessItWasQueuedByHand() {
        start(from = radio)
        assertEquals(listOf(Reason(Reason.RADIO, "", "spotify:playlist:${radio.id}")), WhySong.of(state, songs[2]))
        assertTrue(PlaybackQueue.enqueue(state, song(40)))
        assertEquals("queued by hand", emptyList<Reason>(), WhySong.of(state, song(40)))
        play(state.queue.value[1], 1)
        assertEquals("and while it plays", emptyList<Reason>(), WhySong.of(state, song(40)))
        assertEquals(1, WhySong.of(state, songs[2]).size)
    }

    @Test
    fun reasonsEndWithTheQueue() {
        start(songs.take(1))
        val why = listOf(Reason.like("Why 0", id(0)))
        state.noteRecommended(listOf(songs[3]))
        state.noteReasons(listOf(songs[3])) { why }
        PlaybackQueue.extend(state, listOf(songs[3]))
        assertEquals(why, WhySong.of(state, songs[3]))
        play(songs[3], 1)
        assertEquals("while it plays as well", why, WhySong.of(state, songs[3]))
        start()
        assertEquals(emptyList<Reason>(), WhySong.of(state, songs[3]))
    }

    @Test
    fun theyComeBackAfterARestartInAFewBytes() {
        val many = List(60) { song(it) }
        val why = listOf(Reason.radio("Why 0", id(0)), Reason(Reason.OFTEN, "Artist 0", "spotify:track:${id(0)}"))
        start(many)
        state.noteReasons(many.drop(1)) { why }
        awaitOwnSave()
        val kept = state.keptReasons()!!
        assertEquals(2, kept.all.size)
        val bytes = kotlinx.serialization.json.Json.encodeToString(KeptReasons.serializer(), kept).length
        assertTrue("$bytes bytes for 59 songs", bytes < 59 * 20)

        resetSessionMemoryForTest()
        assertTrue(saveLastPlayback(context, many[0], many, details = QueueDetails(reasons = kept)))
        resetSessionMemoryForTest()
        val restored = loadLastPlaybackSession(context)!!
        val fresh = CurrentSongState()
        fresh.restoreQueue(restored.queue, null, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true, details = restored.details)
        assertEquals(why, fresh.reasonsOf(many[5].id))
        assertEquals(emptyList<Reason>(), fresh.reasonsOf(many[0].id))
    }

    @Test
    fun aQueueStoredByAnEarlierVersionIsStillRead() {
        resetSessionMemoryForTest()
        assertTrue(saveLastPlayback(context, songs[1], songs, songIndex = 1, details = QueueDetails(recommended = setOf(songs[5].id))))
        val name = context.dataDir.resolve("shared_prefs").list().orEmpty().first { file ->
            context.getSharedPreferences(file.removeSuffix(".xml"), 0).all.values.any { "\"reasons\"" in it.toString() }
        }.removeSuffix(".xml")
        val stored = context.getSharedPreferences(name, 0)
        val (key, value) = stored.all.entries.first { "\"reasons\"" in it.value.toString() }
        stored.edit().putString(key, value.toString().replace(",\"reasons\":null", "")).commit()
        assertTrue("reasons" !in stored.getString(key, "")!!)
        resetSessionMemoryForTest()
        val restored = loadLastPlaybackSession(context)!!
        assertEquals(songs, restored.queue)
        assertEquals(setOf(songs[5].id), restored.details.recommended)
        assertNull(restored.details.reasons)
    }

    @Test
    fun placesThatAreMissingInAStoredListAreLeftOut() {
        val why = Reason.like("A", id(0))
        assertEquals(mapOf(1 to listOf(why)), KeptReasons(listOf(why), mapOf(1 to listOf(0, 7), 2 to listOf(9))).unpacked())
        assertNull(KeptReasons.of(mapOf(99 to listOf(why)), songs))
    }

    @Test
    fun theWords() {
        assertEquals(listOf("Why 0 Radio", "You play Artist 0 often"), words(listOf(Reason.radio("Why 0", id(0)), Reason(Reason.OFTEN, "Artist 0"))))
        assertEquals(listOf("Similar to Why 0"), words(listOf(Reason.like("Why 0", id(0)))))
        assertEquals(listOf("New to you"), words(listOf(Reason(Reason.SAYS, "New to you"))))
        val away = Reason(Reason.AWAY, (NOW - 8 * MONTH - 100_000).toString())
        assertEquals(listOf("Because it's in Liked Songs", "Not played for 8 months"),
            words(listOf(Reason(Reason.IN, "", "spotify:collection:tracks"), away)) { it.copy(name = "Liked Songs") })
        assertEquals("less than two months is nothing special", emptyList<String>(), words(listOf(Reason(Reason.AWAY, (NOW - MONTH).toString()))))
        assertEquals("two lines at most", 2, words(List(3) { Reason.like("Song $it", id(it)) }).size)
    }

    @Test
    fun aSongsOwnRadioSaysNothingBesideAnotherReason() {
        val own = Reason.radio("Why 1", id(1))
        assertEquals(listOf("Why 1 Radio"), words(listOf(own)))
        assertEquals(listOf("You play Artist 1 often"), words(listOf(own, Reason(Reason.OFTEN, "Artist 1"))))
    }

    @Test
    fun withoutAConnectionOnlyTheKindIsSaid() {
        assertEquals(listOf("Radio"), words(listOf(Reason(Reason.RADIO, "", "spotify:playlist:${radio.id}"))))
        assertEquals(listOf("Autoplay"), words(listOf(Reason.like("", id(0)))))
        assertEquals("the reason that is known is enough", listOf("You play Artist 0 often"),
            words(listOf(Reason.radio("", id(0)), Reason(Reason.OFTEN, "Artist 0"))))
        assertEquals(emptyList<String>(), words(listOf(Reason("later", "x"))))
    }

    @Test
    fun aMixNamesTheSongThatLedToEachOfItsSongs() = runBlocking {
        val repository = AppRepository(Api(context))
        fun style(seed: String) = List(20) { i ->
            SongsModel((seed + i).hashCode(), "$seed $i", "", "$seed artist ${i % 5}", "", "spotify:track:$seed$i", spotifyTrackId = "$seed$i")
        }
        val mix = TasteMix({ listOf("jazz", "bass") }, { _, id -> style(id) }, Random(1)) { listOf(Reason.radio("Song of $it", it), Reason(Reason.OFTEN, "Artist of $it")) }
        val start = songs[0]
        val next = mix.next(repository, listOf(start))
        assertTrue(next.isNotEmpty())
        for (song in next) {
            val seed = song.title.substringBefore(' ')
            val expected = if (seed == start.spotifyTrackId) listOf(Reason.radio(start.title, seed)) else listOf(Reason.radio("Song of $seed", seed), Reason(Reason.OFTEN, "Artist of $seed"))
            assertEquals(expected, mix.why(song))
        }
        assertEquals(emptyList<Reason>(), mix.why(songs[4]))
    }

    @Test
    fun thePictureOfARadioNamesWhatItWasMadeFrom() {
        val id = "4uLU6hMCjMI75M1A2tKUQC"
        assertEquals(RadioSeed.Kind.SONG to id, CatalogRadio.seedIn("https://seeded-session-images.scdn.co/v1/img/track/$id/en"))
        assertEquals(RadioSeed.Kind.ARTIST to id, CatalogRadio.seedIn("https://example.com/v2/img/122/secondary/artist/$id/de"))
        assertNull(CatalogRadio.seedIn("https://i.scdn.co/image/ab67706c0000da84$id"))
        assertNull(CatalogRadio.seedIn("https://example.com/track/${id}xyz/en"))
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val MONTH = (30.44 * 24 * 3_600_000).toLong()
    }
}
