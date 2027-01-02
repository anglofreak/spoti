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
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.TrackRepeat
import com.music.spotui.data.preferences.QueueDetails
import com.music.spotui.library.AiArtists
import com.music.spotui.library.FirstArtists
import com.music.spotui.library.SongArtists
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.ui.repository.AppRepository
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A radio of several artists and songs: the order of its songs, and what a change does to the queue. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BlendedRadioTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val repository = AppRepository(Api(context))
    private val radio = SpotifyPlaybackContext.playlist("37i9dQZF1E8NOWUFo7abcd")!!
    private lateinit var state: CurrentSongState
    private val begins = RadioBuilder.begin
    private val blends = RadioBuilder.blended
    private val seeds = RadioBuilder.seedOf
    private val reader = SongArtists.reader

    /** What each source and each song leads to; a missing one has no answer. */
    private val songsOf = HashMap<String, List<SongsModel>>()
    private var online = true
    private var asked = 0

    private fun song(artist: String, n: Int, title: String = "$artist $n") = "3%s%d".format(artist, n).padEnd(22, 'x').let { id ->
        SongsModel("track:$id".hashCode() and Int.MAX_VALUE, title, "Album", artist, "", "spotify:track:$id", spotifyTrackId = id, durationMs = 200_000)
    }
    private fun songs(artist: String, count: Int = 30) = List(count) { song(artist, it) }

    private val a = RadioSource.artist("a".repeat(22), "Anna")
    private val b = RadioSource.artist("b".repeat(22), "Bert")
    private val c = RadioSource.song("c".repeat(22), "Cara")

    private fun blend(sources: List<RadioSource>, before: BlendedRadio? = null) = BlendedRadio(
        sources, before,
        songsOf = { source, _ -> asked++; whileAsked?.let { whileAsked = null; withContext(Dispatchers.Main) { it() } }; if (online) songsOf[source.uri] ?: throw IOException() else throw IOException() },
        alike = { id, _ -> asked++; if (online) songs("Like" + id.take(4) + asked, 12) else throw IOException() },
        stays = { !it.singer.startsWith("Blocked") },
    )

    /** What happens while the next source is asked for its songs. */
    private var whileAsked: (() -> Unit)? = null
    private var begun = 0

    @Before
    fun setUp() {
        RadioBuilder.begin = { _, _, _ -> begun++; true }
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        context.getSharedPreferences("settings_prefs", 0).edit().clear().commit()
        AiArtists.reopen()
        SongArtists.reader = { Result.failure(IOException("offline")) }
        songsOf[a.uri] = songs("Anna")
        songsOf[b.uri] = songs("Bert")
        songsOf[c.uri] = songs("Cara")
        ListEnd.repository = repository
        RadioBuilder.blended = ::blend
        RadioBuilder.seedOf = { _, _ -> a }
        state = CurrentSongState()
        SongPlayer.bindState(state)
        LocalShuffle.set("off")
    }

    @After
    fun tearDown() {
        LocalShuffle.set("off")
        idle()
        SongPlayer.unbindState(state)
        PlaybackQueue.discardSession(state)
        RadioBuilder.begin = begins
        RadioBuilder.blended = blends
        RadioBuilder.seedOf = seeds
        SongArtists.reader = reader
        ListEnd.repository = null
        AiArtists.reopen()
        context.getSharedPreferences("settings_prefs", 0).edit().clear().commit()
    }

    private fun idle() = repeat(8) {
        Thread.sleep(10)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun <T> done(work: suspend () -> T): T {
        val answer = CoroutineScope(Dispatchers.Main).async { work() }
        repeat(300) {
            shadowOf(Looper.getMainLooper()).idle()
            if (answer.isCompleted) return answer.getCompletedOrThrow()
            Thread.sleep(10)
        }
        error("no answer")
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <T> kotlinx.coroutines.Deferred<T>.getCompletedOrThrow(): T = getCompleted()

    private fun startRadio(songs: List<SongsModel> = songs("Anna", 20)) {
        state.replaceQueueByUser(songs, radio)
        play(songs.first(), 0)
    }

    private fun play(song: SongsModel, index: Int) {
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, "")
        idle()
    }

    private fun artists() = state.queue.value.map { it.singer }

    @Test
    fun theSourcesTakeTurns() = runBlocking {
        val given = blend(listOf(a, b, c)).next(repository, emptyList())
        assertEquals(BlendedRadio.PART, given.size)
        assertEquals(listOf("Anna", "Bert", "Cara", "Anna", "Bert", "Cara"), given.take(6).map { it.singer })
        assertEquals("each song once", given.size, given.map { it.id }.toSet().size)
    }

    @Test
    fun aSongCountsOnceAndNoArtistPlaysTwiceInARow() = runBlocking {
        // The same recording on another release, and a source that also has songs of the other one.
        songsOf[a.uri] = List(20) { song(if (it % 4 == 3) "Dora" else "Anna", it) }
        songsOf[b.uri] = List(20) { song(if (it % 2 == 0) "Anna, Bert" else "Bert", 100 + it, title = if (it < 4) "Anna $it" else "Bert $it") }
        val given = blend(listOf(a, b)).next(repository, listOf(song("Anna", 0)))
        assertEquals("one of two releases", given.size, given.map(ListEnd::nameOf).toSet().size)
        assertTrue("not the song that plays", given.none { it.title == "Anna 0" && it.singer.startsWith("Anna") })
        val lead = (listOf("Anna") + given.map { PlayHistory.lead(it.singer) }).map { it.lowercase() }
        assertTrue("$lead", lead.take(20).zipWithNext().none { (one, next) -> one == next })
    }

    @Test
    fun oneSourceThatFailsLeavesTheOthers() = runBlocking {
        songsOf.remove(b.uri)
        val radio = blend(listOf(a, b))
        assertEquals(setOf("Anna"), radio.next(repository, emptyList()).map { it.singer }.toSet())
        // It is asked again for the next songs.
        songsOf[b.uri] = songs("Bert")
        assertTrue("Bert" in radio.next(repository, songs("Anna")).map { it.singer })
    }

    @Test
    fun theRadioGoesOnWithSongsLikeItsOwn() = runBlocking {
        val radio = blend(listOf(a, b))
        var queue = emptyList<SongsModel>()
        repeat(12) {
            val more = radio.next(repository, queue)
            assertTrue("round $it", more.isNotEmpty())
            for (source in listOf(a, b)) assertTrue("round $it has ${source.name}", more.any { song -> radio.why(song).single().uri == source.uri })
            queue = queue + more
        }
        assertEquals(queue.size, queue.map { it.id }.toSet().size)
    }

    @Test
    fun blockedSongsStayOut() = runBlocking {
        songsOf[b.uri] = songs("Blocked", 10) + songs("Bert", 5)
        assertTrue(blend(listOf(a, b)).next(repository, emptyList()).none { it.singer.startsWith("Blocked") })
        songsOf[b.uri] = songs("Blocked", 10)
        assertFalse(blend(listOf(a, b)).answers(b.uri, repository, emptyList()))
    }

    @Test
    fun addingKeepsTheSongThatPlaysAndTheSongsAddedByHand() {
        startRadio()
        play(state.queue.value[2], 2)
        val mine = song("Mine", 1)
        PlaybackQueue.enqueue(state, mine)
        val before = state.queue.value.take(3)
        assertTrue(done { RadioBuilder.add(context, null, b) })

        assertEquals(before, state.queue.value.take(3))
        assertEquals(mine.id, state.queue.value[3].id)
        assertEquals(before[2].id, state.songId.value)
        assertEquals(listOf(a, b), state.sources)
        assertEquals(setOf("Anna", "Bert"), artists().drop(4).toSet())
        assertEquals("Bert follows a song of Anna", "Bert", artists()[4])
        assertEquals(state.queue.value.size, state.queue.value.map { it.id }.toSet().size)
        assertEquals(listOf(Reason(Reason.RADIO, "Bert", b.uri)), WhySong.of(state, state.queue.value[4]))
        assertEquals("the playing song keeps its reason", "spotify:playlist:${radio.id}", WhySong.of(state, before[2]).single().uri)
        assertEquals("Anna Radio", PlayerContextLink.title(""))
        assertEquals(radio, state.startedFrom)
    }

    @Test
    fun nothingChangesWithoutAnAnswer() {
        startRadio()
        val before = state.queue.value
        online = false
        assertFalse(done { RadioBuilder.add(context, null, b) })
        songsOf.remove(c.uri)
        online = true
        assertFalse(done { RadioBuilder.add(context, null, c) })
        assertEquals(before, state.queue.value)
        assertTrue(state.sources.isEmpty())
    }

    @Test
    fun sourcesAreTakenOutButNotTheLastOne() {
        startRadio()
        assertTrue(done { RadioBuilder.add(context, null, b) })
        val requests = asked
        assertTrue(done { RadioBuilder.remove(context, a.uri) })
        assertEquals("nothing is asked for again", requests, asked)
        assertEquals(listOf(b), state.sources)
        assertEquals(setOf("Bert"), artists().drop(1).toSet())
        assertEquals("Bert Radio", PlayerContextLink.title(""))
        assertEquals("it is no longer the radio of the page", null, state.startedFrom)
        assertFalse(done { RadioBuilder.remove(context, b.uri) })
        assertEquals(listOf(b), state.sources)
    }

    @Test
    fun atMostFiveSources() {
        startRadio()
        val more = List(6) { RadioSource.artist("%022d".format(it), "More$it").also { one -> songsOf[one.uri] = songs(one.name) } }
        assertEquals(listOf(true, true, true, true, false, false), more.map { one -> done { RadioBuilder.add(context, null, one) } })
        assertEquals(RadioBuilder.MOST, state.sources.size)
        assertTrue("one that is there already", done { RadioBuilder.add(context, null, more[0]) })
        assertEquals(RadioBuilder.MOST, state.sources.size)
    }

    @Test
    fun onlyARadioCanBeAddedTo() {
        state.replaceQueueByUser(songs("Anna"), SpotifyPlaybackContext.playlist("0ownPlaylist0000000001"))
        play(state.queue.value[0], 0)
        assertTrue(RadioBuilder.playing(state).isEmpty())
        assertFalse(done { RadioBuilder.add(context, null, b) })
        val song = song("Search", 1)
        state.replaceQueueByUser(listOf(song))
        play(song, 0)
        state.continueWithRadio(song.title)
        assertEquals(listOf(RadioSource.song(song.spotifyTrackId, song.title)), RadioBuilder.playing(state))
        state.replaceQueueByUser(listOf(song))
        state.nameStartedList(PhoneList("Your mix", TasteMix.ROUTE))
        assertTrue(RadioBuilder.playing(state).single().isMix)
    }

    @Test
    fun aRadioThatDoesNotPlayBeginsWithTheFirstOneAdded() {
        state.replaceQueueByUser(songs("Other", 5))
        play(state.queue.value[0], 0)
        val begun = ArrayList<String>()
        RadioBuilder.begin = { _, _, list -> begun += list; startRadio(); true }
        songsOf.remove(c.uri)
        assertFalse(done { RadioBuilder.add(context, radio.id, c) })
        assertTrue("one without songs starts nothing", begun.isEmpty())
        assertEquals("Other", artists()[0])
        assertTrue(done { RadioBuilder.add(context, radio.id, b) })
        assertEquals(listOf(radio.id), begun)
        assertEquals(listOf(a, b), state.sources)
        assertEquals(listOf("Anna", "Bert"), artists().take(2))
    }

    @Test
    fun atItsEndTheRadioGoesOnWithAllSources() {
        startRadio()
        assertTrue(done { RadioBuilder.add(context, null, b) })
        val last = state.queue.value.lastIndex
        play(state.queue.value[last], last)
        ListEnd.topUp(state, context)
        idle()
        val more = state.queue.value.drop(last + 1)
        assertTrue(more.isNotEmpty())
        assertEquals(setOf(a.uri, b.uri), more.map { state.reasonsOf(it.id).single().uri }.toSet())
        assertTrue(state.recommendedIds().isEmpty())
    }

    @Test
    fun shuffleKeepsTheNewOrder() {
        startRadio()
        LocalShuffle.set("shuffle")
        idle()
        assertTrue(done { RadioBuilder.add(context, null, b) })
        val order = state.queue.value
        val row = state.songIndex.value
        play(order[row + 1], row + 1)
        assertEquals("the next song does not shuffle again", order, state.queue.value)
        LocalShuffle.set("off")
        idle()
        assertEquals("the list before does not come back", order, state.queue.value)
        assertEquals(listOf(a, b), state.sources)
    }

    @Test
    fun anotherListEndsIt() {
        startRadio()
        assertTrue(done { RadioBuilder.add(context, null, b) })
        val songs = songs("Other", 4)
        state.replaceQueueByUser(songs)
        play(songs[0], 0)
        assertTrue(state.sources.isEmpty())
        assertEquals(songs, state.queue.value)
        // The page of the radio plays the radio as the catalog made it.
        startRadio()
        assertTrue(state.sources.isEmpty())
        assertEquals(setOf("Anna"), artists().toSet())
    }

    /** Finding the songs of a new source takes seconds, in which the listener can start something else. */
    @Test
    fun aListStartedWhileASourceLoadsStaysAsItIs() {
        val songs = songs("Other", 6)
        for (list in listOf(null, "37i9dQZF1E4another1234")) {
            startRadio()
            // The first answer comes when the other list plays.
            whileAsked = { state.replaceQueueByUser(songs); state.updateSongState("", songs[0].title, songs[0].singer, true, songs[0].id, 0, "") }
            assertFalse(done { RadioBuilder.add(context, list, b) })
            assertEquals(songs, state.queue.value)
            assertTrue(state.sources.isEmpty())
        }
        assertEquals("nothing else was started", 0, begun)
    }

    @Test
    fun thePageOfTheRadioDoesNotChangeItsQueue() {
        startRadio()
        assertTrue(done { RadioBuilder.add(context, null, b) })
        val queue = state.queue.value
        assertFalse(state.followLoadedList(songs("Anna", 30), radio))
        state.continueList(songs("Anna", 20), radio)
        assertEquals(queue, state.queue.value)
        assertEquals(listOf(a, b), state.sources)
    }

    @Test
    fun aRadioWithAWholeNameIsNotCalledARadioTwice() = runBlocking {
        val whole = RadioSource.list("37i9dQZF1E4NOWUFo7abcd", "Miles Davis Radio")
        songsOf[whole.uri] = songs("Miles")
        val mixed = blend(listOf(whole, b))
        val song = mixed.next(repository, emptyList()).first { it.singer == "Miles" }
        val line = WhySong.inWords(mixed.why(song), song).single()
        assertEquals("Because it's in Miles Davis Radio", line.text)
        val nameless = blend(listOf(RadioSource.list("37i9dQZF1E4NOWUFo7abcd"), b))
        val other = nameless.next(repository, emptyList()).first { it.singer == "Miles" }
        assertEquals("what it was made from is looked up", Reason.RADIO, nameless.why(other).single().rule)
    }

    @Test
    fun itIsThereAfterARestart() {
        startRadio()
        assertTrue(done { RadioBuilder.add(context, null, b) })
        val queue = state.queue.value
        val details = QueueDetails(reasons = state.keptReasons(), sources = state.sources, edited = true)
        val later = CurrentSongState()
        SongPlayer.bindState(later)
        later.restoreQueue(queue, radio, shuffle = false, repeat = TrackRepeat.OFF, fromSavedSession = true, details = details)
        assertEquals(listOf(a, b), later.sources)
        assertEquals("Bert", later.reasonsOf(queue[1].id).single().name)
        val last = queue.lastIndex
        later.updateSongState("", queue[last].title, queue[last].singer, true, queue[last].id, last, "")
        idle()
        ListEnd.topUp(later, context)
        idle()
        assertTrue(later.queue.value.size > queue.size)
        assertEquals(setOf(a.uri, b.uri), later.queue.value.drop(last + 1).map { later.reasonsOf(it.id).single().uri }.toSet())
        SongPlayer.unbindState(later)
    }

    @Test
    fun songsOfListedArtistsLeaveUnlessTheirSourceWasChosen() {
        startRadio()
        songsOf[b.uri] = songs("Bert", 4) + songs("Listed", 6) + songs("Bert").drop(4)
        songsOf[c.uri] = songs("Machine")
        assertTrue(done { RadioBuilder.add(context, null, b) })
        assertTrue(done { RadioBuilder.add(context, null, c) })
        assertTrue("Listed" in artists())
        val singers = state.queue.value.associate { it.spotifyTrackId to it.singer }
        FirstArtists.catalogOpen = { true }
        SongArtists.reader = { ids -> Result.success(ids.map { SpotifyTrack(id = it, artists = listOf(SpotifySimpleArtist("3" + singers.getValue(it).padEnd(21, 'z'), "x"))) }) }
        AiArtists.source = { listOf("Listed", "Machine").joinToString("\n") { "x,3${it.padEnd(21, 'z')}" }.byteInputStream() }
        // The queue was filled while the switch was off, so nothing is known of its artists yet.
        AiArtists.set(context, true)
        runBlocking { AiArtists.settle() }
        val now = state.queue.value[0]
        state.updateSongState("", now.title, now.singer, true, now.id, 0, "")
        repeat(100) { if ("Listed" in artists()) idle() }
        assertFalse("Listed" in artists())
        assertTrue("the listener chose that artist", "Machine" in artists())
        AiArtists.set(context, false)
        runBlocking { AiArtists.settle() }
        idle()
    }
}
