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

package com.music.spotui.queue

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.di.TrackRepeat
import com.music.spotui.dj.DjHook
import com.music.spotui.play.LocalShuffle
import com.music.spotui.play.PrivateSession
import com.music.spotui.stream.PlaybackQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Tests Saved queues: saving on list replacement (never on each song), restoring at exact song and
 * second while saving the outgoing queue in turn, capping at MAX_SAVED, excluding live radio and
 * DJ sessions, keeping podcasts and audiobooks, and handling 5,000-song lists quickly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SavedQueuesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var state: CurrentSongState

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SavedQueues.clearForTest(context)
        PrivateSession.resetForTest(context)
        DjHook.listStarted()
        state = CurrentSongState()
        SongPlayer.bindState(state)
        LocalShuffle.set("off")
    }

    @After
    fun tearDown() {
        LocalShuffle.set("off")
        DjHook.listStarted()
        PrivateSession.resetForTest(context)
        SavedQueues.clearForTest(context)
        SongPlayer.unbindState(state)
    }

    /** A list of the account; only an id of 22 characters is one. */
    private fun playlist(name: String) = SpotifyPlaybackContext.playlist(name.padEnd(22, '0'))!!

    private fun songs(count: Int, first: Int, prefix: String = "spotify:track:sq") = List(count) { i ->
        val id = first + i
        SongsModel(
            id = id,
            title = "Song $id",
            album = "Album $first",
            singer = "Artist $first",
            coverUri = "cover:$id",
            url = "$prefix$id",
            durationMs = 200_000,
        )
    }

    private fun start(list: List<SongsModel>, index: Int, album: String = "List", ctx: SpotifyPlaybackContext? = null) {
        state.replaceQueueByUser(list, ctx)
        val song = list[index]
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, album)
    }

    @Test
    fun savesOnlyWhenReplacedByAnotherListNeverAtEachSong() {
        val listA = songs(5, 100)
        start(listA, 0, "Playlist A", playlist("plA"))
        SavedQueues.drainForTest()
        assertFalse(SavedQueues.hasAny(context))

        // Moving to another song in the same list does not save a queue.
        state.updateSongState(listA[2].coverUri, listA[2].title, listA[2].singer, true, listA[2].id, 2, "Playlist A")
        SavedQueues.drainForTest()
        assertFalse(SavedQueues.hasAny(context))

        // Tapping another song in the same playlist does not save a duplicate queue.
        start(listA, 3, "Playlist A", playlist("plA"))
        SavedQueues.drainForTest()
        assertFalse(SavedQueues.hasAny(context))

        // Switching to a different list saves Playlist A.
        val listB = songs(4, 200)
        start(listB, 0, "Playlist B", playlist("plB"))
        SavedQueues.drainForTest()
        assertTrue(SavedQueues.hasAny(context))
        val entries = SavedQueues.list(context)
        assertEquals(1, entries.size)
        assertEquals("Playlist A", entries.first().title)
        assertEquals(listA[3].id, entries.first().song.id)
        assertEquals(3, entries.first().songIndex)
    }

    @Test
    fun restoresAtExactSongAndSecondAndSavesOutgoingInTurn() {
        val listA = songs(5, 100)
        start(listA, 2, "Playlist A", playlist("plA"))
        PlaybackQueue.enqueue(state, songs(1, 900).first())

        val snapshotA = SavedQueues.capture(state, positionMs = 73_000L)!!
        val savedA = SavedQueues.saveBlocking(context, snapshotA)!!
        assertEquals(73_000L, savedA.positionMs)
        assertEquals(1, savedA.addedByHand)

        // Now switch to Playlist B (without auto-saving A again since we check swap).
        SavedQueues.clearForTest(context)
        val entryA = SavedQueues.saveBlocking(context, snapshotA)!!
        val listB = songs(4, 200)
        state.restoreQueue(listB, playlist("plB"), shuffle = false, repeat = TrackRepeat.OFF)
        state.updateSongState(listB[1].coverUri, listB[1].title, listB[1].singer, true, listB[1].id, 1, "Playlist B")

        val loadedA = SavedQueues.load(context, entryA.id)!!
        assertTrue(SavedQueues.applyLoaded(context, state, loadedA, startPlayback = false))
        SavedQueues.drainForTest()

        // Playlist A is active again with its exact song, index, hand-added queue and restore point.
        assertEquals(listA[2].id, state.songId.value)
        assertEquals(2, state.songIndex.value)
        assertEquals(listOf(900), PlaybackQueue.snapshot(state).pending.map { it.song.id })
        assertEquals(73_000L, SongPlayer.restorePositionMs)
        assertEquals(listA[2].url, SongPlayer.restoreQuery)

        // Playlist B was saved in turn so the listener can switch right back.
        val after = SavedQueues.list(context)
        assertEquals(1, after.size)
        assertEquals("Playlist B", after.first().title)
        assertEquals(listB[1].id, after.first().song.id)
    }

    @Test
    fun capsAtMaxSavedAndPrunesOldFiles() {
        for (i in 1..8) {
            val list = songs(3, i * 100)
            val snap = SavedQueues.Snapshot(
                title = "List $i",
                song = list[0],
                queue = list,
                songIndex = 0,
                positionMs = i * 1_000L,
                shuffle = false,
                shuffleWire = "off",
                trackRepeat = TrackRepeat.OFF,
                context = playlist("pl$i"),
                details = com.music.spotui.data.preferences.QueueDetails(),
            )
            SavedQueues.saveBlocking(context, snap)
        }
        val entries = SavedQueues.list(context)
        assertEquals(SavedQueues.MAX_SAVED, entries.size)
        assertEquals(listOf("List 8", "List 7", "List 6", "List 5", "List 4"), entries.map { it.title })
    }

    @Test
    fun excludesLiveRadioAndDjButKeepsPodcastsAndAudiobooks() {
        val radio = SongsModel(1, "FM 101", "Radio", "Host", "", "radio:ext/fm101")
        assertFalse(SavedQueues.canSave(radio, djOwnsList = false))

        val normal = songs(1, 50).first()
        assertFalse(SavedQueues.canSave(normal, djOwnsList = true))
        val djClip = SongsModel(2, "Intro", "DJ", "DJ", "", "dj:clip")
        assertFalse(SavedQueues.canSave(djClip, djOwnsList = false))

        val podcast = SongsModel(3, "Episode 42", "Show Name", "Host", "", "episode:ep42")
        assertTrue(SavedQueues.canSave(podcast, djOwnsList = false))

        val audiobook = SongsModel(4, "Chapter 3", "Book Title", "Author", "", "audiobook:rec1/3")
        assertTrue(SavedQueues.canSave(audiobook, djOwnsList = false))
    }

    @Test
    fun handlesFiveThousandSongQueueQuickly() {
        val huge = songs(5_000, 10_000)
        val snap = SavedQueues.Snapshot(
            title = "Huge Playlist",
            song = huge[2_500],
            queue = huge,
            songIndex = 2_500,
            positionMs = 42_000L,
            shuffle = false,
            shuffleWire = "off",
            trackRepeat = TrackRepeat.OFF,
            context = playlist("huge"),
            details = com.music.spotui.data.preferences.QueueDetails(),
        )
        val startNs = System.nanoTime()
        val entry = SavedQueues.saveBlocking(context, snap)
        assertNotNull(entry)
        val loaded = SavedQueues.load(context, entry!!.id)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertNotNull(loaded)
        assertEquals(5_000, loaded!!.queue.size)
        assertEquals(2_500, loaded.entry.songIndex)
        assertEquals(42_000L, loaded.entry.positionMs)
        assertTrue("Expected fast 5,000-song save+load, took ${elapsedMs} ms", elapsedMs < 3_000L)
    }

    private fun saved(): List<SavedQueues.Entry> {
        SavedQueues.drainForTest()
        return SavedQueues.list(context)
    }

    private fun select(song: SongsModel, index: Int) =
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)

    @Test
    fun thePlayAndShuffleButtonsOfAListKeepTheQueueBefore() {
        start(songs(5, 100), 2, "Playlist A", playlist("plA"))
        val b = state.startOrdered(songs(4, 200), playlist("plB"))!!
        assertEquals(listOf("Playlist A"), saved().map { it.title })
        assertEquals(102, saved().first().song.id)
        assertEquals(playlist("plA").id, saved().first().spotifyContextId)

        state.updateSongState(b.coverUri, b.title, b.singer, true, b.id, 0, "Playlist B")
        state.startShuffled(songs(4, 300), playlist("plC"))
        assertEquals(listOf("Playlist B", "Playlist A"), saved().map { it.title })
    }

    @Test
    fun aDjSessionIsNotKeptWhenAListStarts() {
        start(songs(5, 100), 0)
        DjHook.adopt()
        state.startOrdered(songs(4, 200), playlist("plB"))
        assertEquals(emptyList<SavedQueues.Entry>(), saved())
    }

    @Test
    fun singleSongsTappedOneAfterTheOtherAreNotKept() {
        for (id in 1..6) start(songs(1, id * 100), 0)
        assertEquals(0, saved().size)

        // With songs added by hand it is a queue of the listener.
        PlaybackQueue.enqueue(state, songs(1, 900).first())
        start(songs(1, 700), 0)
        assertEquals(1, saved().size)
        PlaybackQueue.clearManual(state)
        SavedQueues.clearForTest(context)

        // So it is once the listener has gone on to the suggestions after the song.
        val radio = songs(10, 5_000)
        state.noteRecommended(radio)
        state.updateQueue(state.queue.value + radio)
        start(songs(1, 800), 0)
        assertEquals("only the first song was heard", 0, saved().size)
        state.noteRecommended(radio)
        state.updateQueue(state.queue.value + radio)
        select(radio[1], 2)
        start(songs(1, 950), 0)
        assertEquals(listOf(radio[1].id), saved().map { it.song.id })
    }

    @Test
    fun theSameListSortedShuffledOrGrownIsNotKept() {
        val list = songs(30, 100)
        start(list, 3)
        start(list.reversed(), 0)
        start(list.reversed() + songs(20, 400), 5)
        LocalShuffle.set("shuffle")
        start((list + songs(20, 400)).sortedBy { it.title }, 1)
        assertEquals(0, saved().size)
        LocalShuffle.set("off")

        // A part of it is another list: the long one would be lost.
        start(list.take(3), 0)
        assertEquals(1, saved().size)
    }

    @Test
    fun anotherChapterOfTheSameBookKeepsNothing() {
        fun chapters(from: Int, book: String) = (from..9).map { n ->
            SongsModel(9_000 + n, "Chapter $n", book, "Author", "", "audiobook:$book/$n", durationMs = 600_000)
        }
        start(chapters(1, "Book"), 0, "Book")
        start(chapters(5, "Book"), 0, "Book")
        assertEquals(0, saved().size)
        start(chapters(1, "Other"), 0, "Other")
        start(chapters(7, "Book"), 0, "Book")
        start(songs(5, 100), 0)
        // One entry for each book, at the chapter heard last.
        assertEquals(listOf("Book" to "Chapter 7", "Other" to "Chapter 1"), saved().map { it.title to it.songTitle })
    }

    @Test
    fun aNumberOfRepeatsIsNotRestoredAsEndlessRepeat() {
        start(songs(5, 100), 0)
        state.setTrackRepeat(TrackRepeat.LIST)
        state.repeatTimes(2)
        assertEquals(TrackRepeat.LIST, SavedQueues.capture(state, positionMs = 0L)!!.trackRepeat)
    }

    @Test
    fun restoringIsAChoiceSoNothingThatStillLoadsChangesTheQueue() {
        start(songs(5, 100), 1, "A")
        start(songs(5, 200), 0, "B")
        val loaded = SavedQueues.load(context, saved().single().id)!!
        val longer = songs(5, 200) + songs(5, 300)
        val choice = state.latestUserChoice()
        SavedQueues.applyLoaded(context, state, loaded, startPlayback = false)
        assertFalse(state.isLatestUserChoice(choice))
        assertFalse(state.followLoadedList(longer))
        assertEquals((100..104).toList(), state.queue.value.map { it.id })
    }

    @Test
    fun restoringASongSwapsItWithTheQueueThatPlaysAndLosesNoOther() {
        for (i in 1..6) start(songs(3, i * 100), 1, "List $i")
        assertEquals(listOf("List 5", "List 4", "List 3", "List 2", "List 1"), saved().map { it.title })
        val oldest = SavedQueues.load(context, saved().last().id)!!
        SavedQueues.applyLoaded(context, state, oldest, startPlayback = false)
        assertEquals(listOf("List 6", "List 5", "List 4", "List 3", "List 2"), saved().map { it.title })
        assertEquals(101, state.songId.value)
    }

    @Test
    fun aShuffledQueueComesBackInItsOrderAndCanBeUnshuffled() {
        val list = songs(40, 100)
        start(list, 0, "A")
        LocalShuffle.set("album_shuffle")
        val mixed = state.queue.value.map { it.id }
        LocalShuffle.set("shuffle")
        val order = state.queue.value.map { it.id }
        start(songs(5, 900), 0, "B")
        LocalShuffle.set("off")
        SavedQueues.applyLoaded(context, state, SavedQueues.load(context, saved().single().id)!!, startPlayback = false)
        assertEquals(order, state.queue.value.map { it.id })
        assertEquals("shuffle", LocalShuffle.wire())
        assertTrue(state.shuffle.value)
        LocalShuffle.set("off")
        assertEquals(list.map { it.id }, state.queue.value.map { it.id })
        assertEquals(mixed.size, order.size)
    }

    @Test
    fun aPrivateSessionLeavesTheSavedQueuesAsTheyAre() {
        start(songs(5, 100), 0, "A")
        start(songs(5, 200), 0, "B")
        assertEquals(listOf("A"), saved().map { it.title })
        PrivateSession.set(context, true)
        start(songs(5, 300), 0, "C")
        SavedQueues.applyLoaded(context, state, SavedQueues.load(context, saved().single().id)!!, startPlayback = false)
        assertEquals(listOf("A"), saved().map { it.title })
        assertEquals(100, state.songId.value)
    }

    @Test
    fun damagedFilesAreLeftOutAndDoNotStopTheNextSave() {
        start(songs(5, 100), 0, "A")
        start(songs(5, 200), 0, "B")
        val dir = java.io.File(context.filesDir, "saved-queues")
        java.io.File(dir, saved().single().queueFile).writeText("[{\"id\":1,")
        assertEquals(null, SavedQueues.load(context, saved().single().id))
        assertEquals(0, saved().size)
        dir.mkdirs()
        java.io.File(dir, "index.json").writeText("[{\"id\"")
        assertEquals(0, saved().size)
        start(songs(5, 300), 0, "C")
        assertEquals(listOf("B"), saved().map { it.title })
    }
}
