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
import com.music.spotui.additions.EngineSongs
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.tvsync.MobileSyncOptions
import com.music.spotui.tvsync.PairedPhone
import com.music.spotui.tvsync.TvSyncApplier
import com.music.spotui.tvsync.TvSyncCrypto
import com.music.spotui.tvsync.TvSyncSnapshot
import com.music.spotui.tvsync.TvSyncSnapshotBuilder
import com.music.spotui.tvsync.TvSyncStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Smart playlists on their way from the phone to the TV. One process plays both devices, one after the other. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartFromPhoneTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val lists = File(context.filesDir, "smart-playlists.json")
    private val damaged get() = File(context.filesDir, "smart-playlists.json.damaged")
    private val sent = File(context.filesDir, "smart-from-phone")
    private val kept = File(context.cacheDir, "smart-playlists")
    private val phone = PairedPhone("pair", "phone-1", "Phone", "127.0.0.1", 1, TvSyncCrypto.encodeBase64Url(ByteArray(32)), 1L)

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SpotifySession.changeSession(context, "cookie-tv-${System.nanoTime()}", "")
        HomeCache.forgetCatalogForTest()
        forgetMusicOfOtherTests()
        clean()
    }

    @After
    fun tearDown() {
        SpotifySession.changeSession(context, "", "")
        clean()
    }

    private fun clean() {
        TvSyncStore.savePairedPhone(context, null)
        HomeCache.clear(context)
        lists.delete()
        damaged.delete()
        sent.deleteRecursively()
        kept.deleteRecursively()
    }

    private fun song(n: Int) = "smartFromPhone00" + n.toString().padStart(6, '0')
    private fun track(n: Int) = song(n).let { id ->
        SongsModel(
            Recordings.localId(id), "Song $n", "Album $n", "Artist", "https://i.scdn.co/image/ab67616d00001e02" + n.toString().padStart(24, '0'),
            "spotify:track:$id", spotifyTrackId = id, durationMs = 180_000 + n * 7, addedAt = n * 1000L,
        )
    }

    private fun like(songs: List<SongsModel>) {
        HomeCache.persistent(context).saveLikedSongs(HomeCache.accountCacheKey(context), songs)
        HomeCache.forgetCatalogForTest()
    }

    private fun liked(sort: String = "title", limit: Int = 0, percent: Int = 0) =
        Criteria(AllOf(Rule(Operator.IS, "loved", true)), sort = sort, limit = limit, limitPercent = percent)

    private fun titles(list: SmartPlaylist) = runBlocking { SmartResults.find(context, list) }.map { it.title }

    /** What the phone sends, through the text that goes over the network. */
    private fun snapshot(options: MobileSyncOptions = MobileSyncOptions(syncAccount = false, syncExtensions = false, streamDownloadsToTv = false)): TvSyncSnapshot {
        val text = TvSyncStore.json.encodeToString(TvSyncSnapshot.serializer(), TvSyncSnapshotBuilder.build(context, "127.0.0.1", 1, options))
        return TvSyncStore.json.decodeFromString(TvSyncSnapshot.serializer(), text)
    }

    /** From here on the process is the TV: it has the account, but neither the lists nor the songs. */
    private fun becomeTv() {
        lists.delete()
        kept.deleteRecursively()
        like(emptyList())
    }

    private fun apply(snapshot: TvSyncSnapshot) = runBlocking { TvSyncApplier.apply(context, phone, snapshot) {} }.getOrThrow()

    @Test
    fun `without a smart playlist nothing is sent, read or stored`() {
        val built = TvSyncSnapshotBuilder.build(context, "127.0.0.1", 1)
        assertNull(built.smart)
        val text = TvSyncStore.json.encodeToString(TvSyncSnapshot.serializer(), built)
        assertFalse("the answer is the one of a phone without this feature", "\"smart\"" in text)
        val sent = snapshot()
        assertFalse("smart" in sent.preferencesJson.orEmpty())
        apply(sent)
        assertFalse(lists.exists())
        assertFalse(this.sent.exists())
        assertFalse(kept.exists())
    }

    @Test
    fun `the TV shows what the phone found`() {
        like(listOf(track(3), track(1), track(2)))
        val made = SmartPlaylists.create(context, "Mine", liked())!!
        assertEquals("nothing is kept on the phone for this", false, kept.exists())
        val sent = snapshot()
        assertEquals(listOf(made.id), sent.smart?.ids)
        becomeTv()
        apply(sent)
        val list = SmartPlaylists.all(context).single()
        assertEquals("Mine", list.name)
        assertEquals(listOf("Song 1", "Song 2", "Song 3"), titles(list))
        assertEquals("with its picture at once", SmartResults.coverOf(listOf(track(1))), list.cover)
        assertEquals("the page has them before it searches", 3, SmartResults.kept(context, list)?.size)
        assertFalse(SmartFromPhone.canRefresh(context, list))
        // The songs belong to the account.
        SpotifySession.changeSession(context, "another-${System.nanoTime()}", "")
        val other = SmartPlaylists.all(context).single()
        assertEquals("", other.cover)
        assertEquals(emptyList<String>(), titles(other))
    }

    @Test
    fun `without an account as well`() {
        SpotifySession.changeSession(context, "", "")
        val address = EngineSongs.youTubeAddress("abcdefghijk")
        HomeCache.persistent(context).saveLibrary(HomeCache.accountCacheKey(context), listOf(LibraryEntry("p", "p", "", "", isPlaylist = true)))
        SmartPlaylists.create(context, "Mine", ReadyMade.TOP_PLAYED.criteria())!!
        val sent = snapshot()
        becomeTv()
        apply(sent)
        assertEquals(emptyList<String>(), titles(SmartPlaylists.all(context).single()))
        assertTrue(EngineSongs.engineOf(address) != null)
    }

    @Test
    fun `songs that lie on the phone alone stay there`() {
        like(listOf(track(1), track(2).copy(url = "content://media/1", spotifyTrackId = "", coverUri = "content://media/art/1")))
        SmartPlaylists.create(context, "Mine", liked())
        val sent = snapshot()
        becomeTv()
        apply(sent)
        assertEquals(listOf("Song 1"), titles(SmartPlaylists.all(context).single()))
    }

    @Test
    fun `a random list is the phone's today and another one when asked`() {
        like((1..60).map(::track))
        val made = SmartPlaylists.create(context, "Dice", liked("random", limit = 10))!!
        val share = SmartPlaylists.create(context, "Share", liked("random", percent = 25))!!
        val onPhone = titles(made)
        assertEquals(10, onPhone.size)
        val sharedOnPhone = titles(share)
        val sent = snapshot()
        becomeTv()
        apply(sent)
        val here = SmartPlaylists.find(context, made.id)!!
        assertEquals(onPhone, titles(here))
        assertEquals(15, sharedOnPhone.size)
        assertEquals(sharedOnPhone, titles(SmartPlaylists.find(context, share.id)!!))
        assertTrue(SmartFromPhone.canRefresh(context, here))
        SmartPlaylists.update(context, made.id) { it.copy(shuffles = it.shuffles + 1) }
        val next = titles(SmartPlaylists.find(context, made.id)!!)
        assertEquals(10, next.size)
        assertNotEquals(onPhone.toSet(), next.toSet())
    }

    @Test
    fun `the TV has the lists that the phone has`() {
        like(listOf(track(1)))
        val stays = SmartPlaylists.create(context, "Stays", liked())!!
        val goes = SmartPlaylists.create(context, "Goes", liked("artist"))!!
        val first = snapshot()
        SmartPlaylists.delete(context, goes.id)
        val second = snapshot()
        SmartPlaylists.delete(context, stays.id)
        val last = snapshot()
        becomeTv()
        apply(first)
        assertEquals(setOf(stays.id, goes.id), sent.list()?.toSet())
        apply(second)
        assertEquals(listOf(stays.id), SmartPlaylists.all(context).map { it.id })
        assertEquals(listOf(stays.id), sent.list()?.toList())
        apply(last)
        assertFalse(lists.exists())
        assertFalse(sent.exists())
    }

    @Test
    fun `one that is deleted on the TV can be put back`() {
        like(listOf(track(1)))
        SmartPlaylists.create(context, "Mine", liked())!!
        val sent = snapshot()
        becomeTv()
        apply(sent)
        val gone = SmartPlaylists.delete(context, SmartPlaylists.all(context).single().id)!!
        assertFalse(lists.exists())
        SmartPlaylists.restore(context, gone)
        assertEquals(listOf("Song 1"), titles(SmartPlaylists.all(context).single()))
        apply(sent)
        assertEquals("it is not deleted any more", gone.id, SmartPlaylists.all(context).single().id)
    }

    @Test
    fun `one that is deleted on the TV stays away until it changes or the phone is paired anew`() {
        like(listOf(track(1)))
        val mine = SmartPlaylists.create(context, "Mine", liked())!!
        val other = SmartPlaylists.create(context, "Other", liked("artist"))!!
        val sent = snapshot()
        SmartPlaylists.update(context, mine.id) { it.copy(shuffles = it.shuffles + 1) }
        val shuffled = snapshot()
        SmartPlaylists.update(context, mine.id) { it.copy(name = "Mine, changed") }
        val changed = snapshot()
        assertFalse("a phone notes nothing", this.sent.exists())
        becomeTv()
        TvSyncStore.savePairedPhone(context, phone)
        fun here() = SmartPlaylists.all(context).map { it.name }.toSet()
        fun deleteMine() {
            SmartPlaylists.delete(context, mine.id)
            assertEquals(setOf("Other"), here())
        }
        apply(sent)
        assertEquals(setOf("Mine", "Other"), here())
        deleteMine()
        apply(sent)
        apply(shuffled)
        assertEquals("another random order is no change of the list", setOf("Other"), here())
        assertFalse("and nothing is stored for it", File(this.sent, mine.id).exists())
        apply(changed)
        assertEquals(setOf("Mine, changed", "Other"), here())
        // Deleted once more, and the phone is paired anew.
        deleteMine()
        apply(changed)
        assertEquals(setOf("Other"), here())
        TvSyncStore.savePairedPhone(context, phone.copy(pairId = "pair-2"))
        runBlocking { TvSyncApplier.apply(context, phone.copy(pairId = "pair-2"), changed) {} }.getOrThrow()
        assertEquals(setOf("Mine, changed", "Other"), here())
        // The last list as well.
        deleteMine()
        SmartPlaylists.delete(context, other.id)
        runBlocking { TvSyncApplier.apply(context, phone.copy(pairId = "pair-2"), changed) {} }.getOrThrow()
        assertFalse(lists.exists())
        TvSyncStore.savePairedPhone(context, null)
        assertFalse(this.sent.exists())
    }

    @Test
    fun `nothing of the first person stays when the phone goes`() {
        like(listOf(track(1)))
        val made = SmartPlaylists.create(context, "Mine", liked())!!
        // The phone could not send the songs, so the TV finds and keeps them itself.
        val sent = snapshot().let { it.copy(smart = it.smart!!.copy(songs = "")) }
        becomeTv()
        like(listOf(track(7)))
        TvSyncStore.savePairedPhone(context, phone)
        apply(sent)
        assertEquals(listOf("Song 7"), titles(SmartPlaylists.all(context).single()))
        assertTrue(File(kept, made.id).exists())
        TvSyncStore.savePairedPhone(context, null)
        assertFalse(lists.exists())
        assertFalse(File(kept, made.id).exists())
        assertFalse(this.sent.exists())
    }

    @Test
    fun `a phone that is unpaired while its settings are applied stays unpaired`() {
        like(listOf(track(1)))
        SmartPlaylists.create(context, "Mine", liked())
        val sent = snapshot()
        becomeTv()
        TvSyncStore.savePairedPhone(context, phone)
        val result = runBlocking {
            TvSyncApplier.apply(context, phone, sent) { if ("theme" in it.stage) TvSyncStore.savePairedPhone(context, null) }
        }
        assertTrue(result.isFailure)
        assertNull(TvSyncStore.pairedPhone(context))
        assertFalse(lists.exists())
        assertFalse(this.sent.exists())
    }

    @Test
    fun `they go with the phone`() {
        like(listOf(track(1)))
        SmartPlaylists.create(context, "Mine", liked())
        val sent = snapshot()
        becomeTv()
        apply(sent)
        TvSyncStore.savePairedPhone(context, phone.copy(phoneHost = "127.0.0.2"))
        assertTrue("another address is the same phone", lists.exists())
        TvSyncStore.savePairedPhone(context, phone.copy(phoneDeviceId = "phone-2"))
        assertFalse(lists.exists())
        assertFalse(this.sent.exists())
        apply(sent)
        TvSyncStore.savePairedPhone(context, null)
        assertFalse(lists.exists())
        assertFalse(this.sent.exists())
    }

    @Test
    fun `a phone that does not send them, or could not find the songs, takes nothing away`() {
        like(listOf(track(1)))
        SmartPlaylists.create(context, "Mine", liked())
        val whole = snapshot()
        becomeTv()
        apply(whole)
        apply(whole.copy(smart = null, preferencesJson = null))
        assertEquals("the listener stopped sharing the settings", listOf("Song 1"), titles(SmartPlaylists.all(context).single()))
        apply(whole.copy(smart = SyncedSmart()))
        assertEquals("the phone could not read its lists", listOf("Song 1"), titles(SmartPlaylists.all(context).single()))
        apply(whole.copy(smart = whole.smart!!.copy(songs = "")))
        assertEquals(listOf("Song 1"), titles(SmartPlaylists.all(context).single()))
        assertNull("the listener does not share the settings", snapshot(MobileSyncOptions(syncThemeAndPrefs = false, syncAccount = false, syncExtensions = false, streamDownloadsToTv = false)).smart)
        // Rules without songs are used with what the TV itself knows.
        sent.deleteRecursively()
        like(listOf(track(7)))
        assertEquals(listOf("Song 7"), titles(SmartPlaylists.all(context).single()))
    }

    @Test
    fun `lists that the phone lost to a damaged file stay on the TV, and those deleted since do not`() {
        like(listOf(track(1)))
        SmartPlaylists.create(context, "Mine", liked())
        val whole = snapshot()
        lists.writeText("{")
        // The damage is noticed by a page of the phone, long before the TV asks.
        assertTrue(SmartPlaylists.all(context).isEmpty())
        val lost = snapshot()
        assertEquals(SyncedSmart(), lost.smart)
        val later = SmartPlaylists.create(context, "Later", liked())!!
        assertEquals(listOf(later.id), snapshot().smart!!.ids)
        SmartPlaylists.delete(context, later.id)
        val deleted = snapshot()
        assertNull("the listener has deleted what was left", deleted.smart)
        damaged.delete()
        becomeTv()
        apply(whole)
        apply(lost)
        assertEquals(listOf("Mine"), SmartPlaylists.all(context).map { it.name })
        apply(deleted)
        assertTrue(SmartPlaylists.all(context).isEmpty())
    }

    @Test
    fun `what cannot be read is left out`() {
        like(listOf(track(1)))
        val made = SmartPlaylists.create(context, "Mine", liked())!!
        SmartFromPhone.take(context, SyncedSmart(listOf(made.id, "smart-../../x", "../y"), "not a package"))
        assertEquals(listOf(made.id), SmartPlaylists.all(context).map { it.id })
        assertEquals(0, sent.list()?.size)
        File(sent, made.id).writeText("damaged")
        assertEquals("then the TV finds them itself", listOf("Song 1"), titles(made))
        assertFalse(File(sent, made.id).exists())
        // Rules of a later version travel, and match nothing here.
        SmartPlaylists.update(context, made.id) { it.copy(rules = """{"all":[{"sounds":{"title":"like"}}]}""") }
        assertEquals(SyncedSmart(listOf(made.id)), SmartFromPhone.collect(context))
    }

    private fun packed(text: Sequence<String>): String {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(out).writer().use { writer -> text.forEach(writer::write) }
        return java.util.Base64.getEncoder().encodeToString(out.toByteArray())
    }

    @Test
    fun `a small answer that unpacks to a huge one is refused`() {
        like(listOf(track(1)))
        val made = SmartPlaylists.create(context, "Mine", liked())!!
        // 100 MB in an unknown field, which a reader without a limit would go through.
        val bomb = packed(sequenceOf("{\"x\":\"") + generateSequence { "x".repeat(1024 * 1024) }.take(100) + "\",\"songs\":[],\"lists\":[{\"id\":\"${made.id}\",\"rules\":\"\",\"rows\":[]}]}")
        assertTrue(bomb.length < 200_000)
        SmartFromPhone.take(context, SyncedSmart(listOf(made.id), bomb))
        assertFalse(File(sent, made.id).exists())
        // Rows that name no song and a choice of fewer than none.
        SmartFromPhone.take(
            context,
            SyncedSmart(listOf(made.id), packed(sequenceOf("""{"songs":[],"lists":[{"id":"${made.id}","rules":${org.json.JSONObject.quote(made.rules)},"rows":[-1,5,2147483647],"pick":-7}]}"""))),
        )
        assertEquals(emptyList<String>(), titles(made))
    }

    @Test
    fun `the phone sends what it found when the time is over`() {
        like((1..5_000).map(::track))
        val made = (1..30).map { SmartPlaylists.create(context, "List $it", liked())!!.id }
        val start = System.nanoTime()
        val smart = SmartFromPhone.collect(context, searchMs = 1)!!
        assertEquals(made.toSet(), smart.ids.toSet())
        assertTrue("${(System.nanoTime() - start) / 1_000_000} ms", (System.nanoTime() - start) / 1_000_000 < 3_000)
        SmartFromPhone.take(context, smart)
        assertEquals("no list goes", made.toSet(), SmartPlaylists.all(context).map { it.id }.toSet())
    }

    @Test
    fun `thirty lists of ten thousand songs`() {
        like((1..10_000).map(::track))
        val sorts = listOf("title", "artist", "dateadded", "duration", "random", "album")
        repeat(30) { SmartPlaylists.create(context, "List $it", liked(sorts[it % sorts.size])) }
        val start = System.nanoTime()
        val smart = SmartFromPhone.collect(context)!!
        val collected = System.nanoTime()
        assertTrue("${smart.songs.length} characters", smart.songs.length in 1..6_000_000)
        SmartFromPhone.take(context, smart)
        val taken = System.nanoTime()
        println("30 lists: ${smart.songs.length} characters, sent in ${(collected - start) / 1_000_000} ms, taken in ${(taken - collected) / 1_000_000} ms, ${sent.walk().sumOf { it.length() }} bytes on the TV, ${sent.list()?.size} files")
        assertEquals(30, SmartPlaylists.all(context).size)
        assertEquals(10_000, titles(SmartPlaylists.all(context).last()).size)
    }

    @Test
    fun `ten thousand songs are quick and small`() {
        like((1..10_000).map(::track))
        SmartPlaylists.create(context, "All", liked())
        SmartPlaylists.create(context, "Dice", liked("random", limit = 100))
        val start = System.nanoTime()
        val smart = SmartFromPhone.collect(context)!!
        val collected = System.nanoTime()
        assertTrue("${smart.songs.length} characters", smart.songs.length in 1..2_000_000)
        SmartFromPhone.take(context, smart)
        val taken = System.nanoTime()
        val (dice, all) = SmartPlaylists.all(context).sortedByDescending { it.name }
        assertEquals(10_000, titles(all).size)
        assertEquals(100, titles(dice).size)
        println("10,000 songs: ${smart.songs.length} characters, sent in ${(collected - start) / 1_000_000} ms, taken in ${(taken - collected) / 1_000_000} ms, read in ${(System.nanoTime() - taken) / 1_000_000} ms")
        assertNotNull(SmartResults.kept(context, all))
    }
}
