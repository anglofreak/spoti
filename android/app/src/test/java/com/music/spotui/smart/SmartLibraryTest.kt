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
package com.music.spotui.smart

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.stats.DayStats
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.replay.stats.StoredBucket
import com.music.spotui.replay.stats.TrackEntry
import com.music.spotui.tags.SongTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.YearMonth
import kotlin.random.Random

/** Smart playlists over what really lies on the phone: the kept lists, the tags and the listening history. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartLibraryTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val account get() = HomeCache.accountCacheKey(context)

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        // An account of its own for each test, so none finds the lists that another one stored.
        SpotifySession.changeSession(context, "cookie-smart-${System.nanoTime()}", "")
        HomeCache.forgetCatalogForTest()
        forgetMusicOfOtherTests()
        HomeCache.clear(context)
        ListeningStats.init(context)
        ListeningStats.clear()
        File(context.filesDir, "smart-playlists.json").delete()
        File(context.filesDir, "song-tags.json").delete()
    }

    @After
    fun tearDown() {
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        ListeningStats.clear()
        File(context.filesDir, "smart-playlists.json").delete()
        File(context.filesDir, "song-tags.json").delete()
    }

    private fun id(n: Int) = "smartLibraryTrack" + n.toString().padStart(5, '0')

    private fun song(n: Int, added: Long? = null) = SongsModel(
        Recordings.localId(id(n)), "Song $n", "Album ${n / 10}", "Artist ${n / 50}", "https://i.scdn.co/image/ab67616d00001e02" + n.toString().padStart(24, '0'),
        "spotify:track:${id(n)}", spotifyTrackId = id(n), durationMs = 180_000 + n, addedAt = added,
    )

    private fun save(liked: List<SongsModel>, lists: Map<String, List<SongsModel>>) {
        val cache = HomeCache.persistent(context)
        cache.saveLibrary(account, lists.keys.map { LibraryEntry(it, it, "", "", isPlaylist = true) })
        cache.saveLikedSongs(account, liked)
        lists.forEach { (id, songs) -> cache.savePlaylistSongs(account, id, songs) }
    }

    private fun entry(n: Int, plays: Int, last: Long, days: MutableMap<String, DayStats> = mutableMapOf()) =
        TrackEntry(id(n), "Song $n", "Artist ${n / 50}", "Album ${n / 10}", ms = plays * 180_000L, plays = plays, last = last, days = days)

    private fun titles(criteria: Criteria, seed: String = "") =
        runBlocking { SmartLibrary.read(context, SmartNeeds.of(criteria)).find(criteria, seed).songs.map { it.title } }

    @Test
    fun `liked, played ten times and not heard in three months`() {
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        save((1..5).map { song(it, added = it * 1000L) }, emptyMap())
        val old = YearMonth.now().minusMonths(6)
        ListeningStats.importAll(
            listOf(
                StoredBucket(month = old.toString(), tracks = listOf(entry(1, 12, now - 180 * day), entry(2, 12, now - 180 * day), entry(3, 4, now - 180 * day), entry(8, 40, now - 180 * day))),
                StoredBucket(month = YearMonth.now().toString(), tracks = listOf(entry(2, 1, now))),
            ),
        )
        val rules = AllOf(Rule(Operator.IS, "loved", true), Rule(Operator.GT, "playcount", 9), Rule(Operator.NOT_IN_THE_LAST, "lastplayed", 90))
        assertEquals(listOf("Song 1"), titles(Criteria(rules)))
        assertEquals("a song of the history alone", listOf("Song 8", "Song 2", "Song 1", "Song 3"), titles(ReadyMade.TOP_PLAYED.criteria()))
    }

    @Test
    fun `playlists and tags`() {
        save(listOf(song(1)), mapOf("one" to listOf(song(1), song(2), song(3)), "two" to listOf(song(3), song(4))))
        assertEquals(listOf("one", "two"), SmartLibrary.playlists(context).map { it.spotifyId })
        assertEquals(3, HomeCache.persistent(context).playlistSongs(account, "one")?.size)
        SongTags.set(context, id(2), "Gym", on = true)
        SongTags.set(context, id(4), "Gym", on = true)
        fun rule(operator: Operator, field: String, value: String) = Rule(operator, field, value)
        val inOne = rule(Operator.IN_PLAYLIST, "id", "one")
        assertEquals(listOf("Song 1", "Song 2", "Song 3"), titles(Criteria(inOne)))
        assertEquals(listOf("Song 1", "Song 2"), titles(Criteria(AllOf(inOne, rule(Operator.NOT_IN_PLAYLIST, "id", "two")))))
        assertEquals(listOf("Song 2", "Song 4"), titles(Criteria(rule(Operator.IS, "tag", "gym"))))
        assertEquals(listOf("Song 1", "Song 3"), titles(Criteria(rule(Operator.IS_NOT, "tag", "gym"))))
        // A tag and a playlist that are gone match nothing and break nothing.
        SongTags.set(context, id(2), "Gym", on = false)
        SongTags.set(context, id(4), "Gym", on = false)
        assertEquals(emptyList<String>(), titles(Criteria(rule(Operator.IS, "tag", "gym"))))
        assertEquals(emptyList<String>(), titles(Criteria(rule(Operator.IN_PLAYLIST, "id", "gone"))))
        assertEquals(listOf("Song 1", "Song 2", "Song 3", "Song 4"), titles(Criteria(rule(Operator.NOT_IN_PLAYLIST, "id", "gone"))))
    }

    @Test
    fun `the last result is kept for its rules, and another rule has none`() = runBlocking {
        save((1..5).map { song(it) }, emptyMap())
        val list = SmartPlaylists.create(context, "All", Criteria(AllOf(Rule(Operator.IS, "loved", true)), sort = "-title"))!!
        assertNull(SmartResults.kept(context, list))
        val songs = SmartResults.find(context, list)
        assertEquals(5, songs.size)
        assertEquals(songs, SmartResults.kept(context, list))
        assertTrue("four albums make the picture, one is used alone", SmartPlaylists.find(context, list.id)!!.cover.isNotEmpty())
        assertNull(SmartResults.kept(context, list.copy(rules = CriteriaJson.write(ReadyMade.NEW_GEMS.criteria()))))
        SmartPlaylists.delete(context, list.id)
        assertNull(SmartResults.kept(context, list))
    }

    @Test
    fun `another account sees the rules and never the songs of the first`() = runBlocking {
        save((1..5).map { song(it) }, emptyMap())
        val list = SmartPlaylists.create(context, "Liked", Criteria(AllOf(Rule(Operator.IS, "loved", true))))!!
        val first = SpotifySession.spDc(context)
        assertEquals(5, SmartResults.find(context, list).size)
        val cover = SmartPlaylists.find(context, list.id)!!.cover
        assertTrue(cover.isNotEmpty())
        SpotifySession.changeSession(context, "cookie-other-${System.nanoTime()}", "")
        assertEquals(listOf("Liked" to ""), SmartPlaylists.all(context).map { it.name to it.cover })
        assertFalse("nor in a backup", cover in SmartPlaylists.collect(context).toString())
        SpotifySession.changeSession(context, first, "")
        assertEquals("the first account has its picture back", cover, SmartPlaylists.find(context, list.id)!!.cover)
        SpotifySession.changeSession(context, "cookie-third-${System.nanoTime()}", "")
        assertNull(SmartResults.kept(context, list))
        assertEquals(emptyList<SongsModel>(), SmartResults.find(context, list))
        assertEquals("", SmartPlaylists.find(context, list.id)!!.cover)
    }

    @Test
    fun `an editor without a rule makes a list of every song`() = runBlocking {
        save((1..5).map { song(it) }, emptyMap())
        val list = SmartPlaylists.create(context, "All", Criteria(AllOf(), sort = "-title", limit = 2))!!
        assertEquals(listOf("Song 5", "Song 4"), SmartResults.find(context, SmartPlaylists.find(context, list.id)!!).map { it.title })
    }

    /** The player waits for the statistics when it records, so nothing slow may happen while they are held. */
    @Test
    fun `the player can record while the history is read`() {
        val song = Song(videoId = id(1), title = "Song 1", artist = "Artist 0", thumbnailUrl = null)
        ListeningStats.record(song, 60_000, countsAsPlay = true)
        var asked = 0
        ListeningStats.eachHeard({}) {
            asked++
            val recorder = Thread { ListeningStats.record(song, 1_000, countsAsPlay = false) }
            recorder.start()
            recorder.join(2_000)
            assertFalse("the recorder waits", recorder.isAlive)
        }
        assertEquals(1, asked)
    }

    @Test
    fun `a play of an unknown day counts for its month, and never for a day to come`() {
        val entry = TrackEntry(id(1), "Song 1", "Artist 0", ms = 180_000, plays = 1, last = 0)
        ListeningStats.importAll(listOf(StoredBucket(month = YearMonth.now().toString(), tracks = listOf(entry))))
        val heard = mutableListOf<Long>()
        ListeningStats.eachHeard({}) { heard += it.last }
        assertTrue("$heard", heard.isNotEmpty() && heard.all { it in 1..System.currentTimeMillis() })
    }

    @Test
    fun `without an account, songs and history there is an empty list`() = runBlocking {
        val list = SmartPlaylists.create(context, "Top", ReadyMade.TOP_PLAYED.criteria())!!
        assertEquals(emptyList<SongsModel>(), SmartResults.find(context, list))
        SmartPlaylists.update(context, list.id) { it.copy(rules = "nonsense") }
        assertEquals(emptyList<SongsModel>(), SmartResults.find(context, SmartPlaylists.find(context, list.id)!!))
    }

    @Test
    fun `reading stops when the page is closed`() = runBlocking {
        save(emptyList(), (1..40).associate { list -> "list$list" to (1..200).map { song(it) } })
        var outcome: Throwable? = null
        val job = launch(Dispatchers.Default) {
            try {
                SmartLibrary.read(context, SmartNeeds())
            } catch (error: Throwable) {
                outcome = error
                throw error
            }
        }
        job.cancelAndJoin()
        assertTrue("$outcome", outcome == null || outcome is CancellationException)
        // The next one is not held up by it.
        assertNotNull(SmartLibrary.read(context, SmartNeeds()))
    }

    /** What a large library takes; runs only when SPOTISHIT_BENCHMARKS=1 is set. */
    @Test
    fun `ten thousand songs and three years`() {
        assumeTrue("1" == System.getenv("SPOTISHIT_BENCHMARKS"))
        val random = Random(5)
        val now = System.currentTimeMillis()
        save((1..3000).map { song(it, it * 1000L) }, (0 until 30).associate { list -> "list$list" to (1..350).map { song(list * 330 + it, it * 1000L) } })
        ListeningStats.importAll(
            (0 until 36L).map { back ->
                val month = YearMonth.now().minusMonths(back)
                StoredBucket(
                    month = month.toString(),
                    tracks = List(700) { random.nextInt(1, 10_000) }.distinct().map { n ->
                        entry(n, 1 + n % 7, now - back * 30 * 86_400_000L, (1..1 + n % 7).associateTo(mutableMapOf()) { "$month-%02d".format(it) to DayStats(180_000, 1) })
                    },
                )
            },
        )
        val criteria = Criteria(
            AllOf(Rule(Operator.IS, "loved", true), Rule(Operator.GT, "playcount", 9), Rule(Operator.NOT_IN_THE_LAST, "lastplayed", 90)), sort = "-playcount", limit = 100,
        )
        val runtime = Runtime.getRuntime()
        repeat(6) {
            val start = System.nanoTime()
            val library = runBlocking { SmartLibrary.read(context, SmartNeeds.of(criteria)) }
            val read = System.nanoTime()
            val found = library.find(criteria, "")
            val done = System.nanoTime()
            System.gc()
            println("SMART read=${(read - start) / 1_000_000} ms find=${(done - read) / 1_000_000} ms matching=${found.matching} heap=${(runtime.totalMemory() - runtime.freeMemory()) / 1_000_000} MB")
        }
    }
}
