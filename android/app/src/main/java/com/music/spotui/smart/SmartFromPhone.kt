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

import android.content.Context
import android.util.Log
import com.music.spotui.additions.EngineSongs
import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getListeningHistory
import com.music.spotui.di.ArtworkBackfill
import com.music.spotui.queue.QueueTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The part of a phone's synchronization with a TV that belongs to smart playlists. [ids] are the lists
 * that the phone has; their names and rules are in its settings. Without any [ids] the phone has lists
 * that it could not read. [songs] is what the phone found for them, as [SmartFromPhone.collect] writes
 * it, or empty when it could not find it out.
 */
@Serializable
data class SyncedSmart(val ids: List<String> = emptyList(), val songs: String = "")

/**
 * The songs of a phone's smart playlists on its TV. The rules ask for plays, downloads and tags, which
 * the TV does not know, so the phone finds out the songs and sends them with everything else that is
 * synchronized. The TV keeps them until the next time. Without a smart playlist nothing is read,
 * sent or stored. All functions are blocking.
 */
internal object SmartFromPhone {
    private const val TAG = "SpotishitSmart"
    private const val FOLDER = "smart-from-phone"

    /** How long the phone may search. The TV waits 15 seconds for the whole answer. */
    private const val SEARCH_MS = 7_000L

    /** The most characters that all songs together may take of a synchronization. 10,000 songs take about one million. */
    private const val MOST_SENT = 6_000_000

    /** The most bytes that songs may take when they are unpacked. [MOST_SENT] characters of real songs stay below it. */
    private const val MOST_UNPACKED = 64L * 1024 * 1024

    // Defaults are left out, which makes a song a third shorter.
    private val json = Json { ignoreUnknownKeys = true }

    private val changes = MutableStateFlow(0)

    /** Grows when songs arrive, for a page that shows them. */
    val revision: StateFlow<Int> = changes.asStateFlow()

    /** The songs of all lists, each once, and which of them stand in each list. */
    @Serializable
    private class Pack(val songs: List<SongsModel>, val lists: List<Rows>)

    /** The places in [Pack.songs] of the songs of the list [id] with these [rules]. [pick] is as in [Found]. */
    @Serializable
    private class Rows(val id: String, val rules: String, val rows: List<Int>, val pick: Int? = null)

    /**
     * What the phone found for a list with these [rules], for the [account] that the TV had then. For a
     * list in random order it is every song that matches, and [pick] says how many of them the list
     * shows (0 for all), so that the TV can make a new choice each day and when it is asked to.
     */
    @Serializable
    private class Found(val account: String, val rules: String, val songs: List<SongsModel>, val pick: Int? = null)

    /** What the phone found for one list. */
    private class Part(val list: SmartPlaylist, val songs: List<SongsModel>, val pick: Int?)

    /** The phone's side: its smart playlists and their songs, or null when there are none. Lists that were lost here stay on the TV. */
    fun collect(context: Context, searchMs: Long = SEARCH_MS): SyncedSmart? {
        val app = context.applicationContext
        val lists = SmartPlaylists.all(app).ifEmpty { return if (SmartPlaylists.areLost(app)) SyncedSmart() else null }
        return SyncedSmart(lists.map { it.id }, runCatching { pack(app, search(app, lists, searchMs)) }.onFailure {
            Log.w(TAG, "the songs for the TV were not found: ${it.message}")
        }.getOrDefault(""))
    }

    /** Finds out the songs of [lists], one list after the other, for [searchMs] at most. */
    private fun search(app: Context, lists: List<SmartPlaylist>, searchMs: Long): List<Part> {
        val readable = lists.mapNotNull { list -> list.criteria()?.let { list to it } }
        val parts = ArrayList<Part>()
        if (readable.isEmpty()) return parts
        runBlocking {
            withTimeoutOrNull(searchMs) {
                // On another thread than the one that waits, so that the time runs while songs are compared.
                withContext(Dispatchers.Default) {
                    val library = SmartLibrary.read(app, readable.map { SmartNeeds.of(it.second) }.reduce(SmartNeeds::plus))
                    for ((list, criteria) in readable) {
                        val random = picksAtRandom(criteria)
                        val asked = if (random) criteria.copy(limit = 0, limitPercent = 0, offset = 0) else criteria
                        val found = library.find(asked, seedOf(list)) { ensureActive() }
                        parts += Part(list, found.songs.filter(::playsElsewhere), if (random) criteria.effectiveLimit(found.matching) else null)
                    }
                }
            } ?: Log.w(TAG, "the songs of ${readable.size - parts.size} lists were not found in time")
        }
        return parts
    }

    /** The text for [parts]. When it would be too long, the shorter half of the lists is sent. */
    private fun pack(app: Context, parts: List<Part>): String {
        if (parts.isEmpty()) return ""
        val history by lazy { getListeningHistory(app) }
        val places = HashMap<SongsModel, Int>()
        val songs = ArrayList<SongsModel>()
        val rows = parts.map { part ->
            Rows(
                part.list.id, part.list.rules,
                part.songs.map { song ->
                    places.getOrPut(song) {
                        // A picture that lies on this phone cannot be opened by the TV.
                        songs += song.copy(coverUri = ArtworkBackfill.webCoverForDownload(app, song) { history })
                        songs.lastIndex
                    }
                },
                part.pick,
            )
        }
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(json.encodeToString(Pack.serializer(), Pack(songs, rows)).toByteArray()) }
        val text = Base64.getEncoder().encodeToString(out.toByteArray())
        return if (text.length <= MOST_SENT) text else pack(app, parts.sortedBy { it.songs.size }.take(parts.size / 2))
    }

    /** Whether the order is random from the first song on. Only then can the choice be made without knowing more of the songs. */
    private fun picksAtRandom(criteria: Criteria): Boolean = criteria.sortFields().first().field == CriteriaField.RANDOM

    /** Whether another device can play [song]. A music file of this phone lies here only. */
    private fun playsElsewhere(song: SongsModel): Boolean = QueueTools.trackIdOf(song) != null || EngineSongs.engineOf(song.url) != null

    /**
     * The TV's side: keeps the songs of [synced] for the account that is signed in now and makes the
     * TV's lists those of the phone; null is a phone without any. The rules were stored before, with
     * the phone's settings. What the phone could not read or send stays as it was, and a list that was
     * deleted on this TV stays away until its name or its rules change.
     */
    fun take(context: Context, synced: SyncedSmart?) {
        val app = context.applicationContext
        if (synced == null) return clear(app)
        if (synced.ids.isEmpty()) return
        val ids = synced.ids.filter(SmartPlaylists::isId).toMutableSet()
        for (list in SmartPlaylists.all(app)) if (isDeletedHere(app, list)) ids -= list.id
        val account = HomeCache.accountOwner(app)
        val covers = HashMap<String, String>()
        folder(app).mkdirs()
        if (synced.songs.isNotEmpty()) runCatching {
            val pack = unpack(Pack.serializer(), Base64.getDecoder().decode(synced.songs).inputStream())
            for (list in pack.lists) {
                if (list.id !in ids) continue
                val found = Found(account, list.rules, list.rows.mapNotNull(pack.songs::getOrNull), list.pick)
                AtomicFiles.write(file(app, list.id)) { out ->
                    val packed = GZIPOutputStream(out)
                    packed.write(json.encodeToString(Found.serializer(), found).toByteArray())
                    // The file is closed by its writer.
                    packed.finish()
                }
                covers[list.id] = SmartResults.coverOf(found.songs.take(found.pick?.takeIf { it in 1..COVER_SONGS } ?: COVER_SONGS))
            }
        }.onFailure { Log.w(TAG, "the phone's songs were not kept: ${it.message}") }
        folder(app).listFiles()?.forEach { if (it.isFile && it.name !in ids) it.delete() }
        deleted(app).listFiles()?.forEach { if (it.name !in synced.ids || it.name in ids) it.delete() }
        SmartPlaylists.follow(app, ids, covers, account)
        changes.value++
    }

    /** Notes on a TV that the listener deleted [list] there. A phone has no such folder and keeps nothing. */
    fun noteDeleted(context: Context, list: SmartPlaylist) {
        if (!folder(context).isDirectory) return
        runCatching {
            deleted(context).mkdirs()
            AtomicFiles.writeText(File(deleted(context), list.id), versionOf(list))
        }.onFailure { Log.w(TAG, "a deleted list was not noted: ${it.message}") }
    }

    /** The list [id] was put back. */
    fun forgetDeleted(context: Context, id: String) {
        File(deleted(context), id).delete()
    }

    /** The listener paired the phone anew, which brings back everything that it has. */
    fun forgetDeleted(context: Context) {
        deleted(context).deleteRecursively()
    }

    private fun isDeletedHere(context: Context, list: SmartPlaylist): Boolean =
        runCatching { File(deleted(context), list.id).takeIf { it.isFile }?.readText() == versionOf(list) }.getOrDefault(false)

    private fun versionOf(list: SmartPlaylist): String = list.name + "\n" + list.rules

    /** The songs that the phone found for [list], or null when it sent none for its rules and the signed-in account. */
    fun songs(context: Context, list: SmartPlaylist): List<SongsModel>? {
        val found = found(context, list) ?: return null
        val pick = found.pick ?: return found.songs
        val criteria = list.criteria() ?: return emptyList()
        // The same songs, day and list give the same choice as on the phone.
        val pool = Recordings()
        for (song in found.songs) pool.add(song, Recordings.Source.PLAYLIST)
        return criteria.copy(limit = pick, limitPercent = 0).arrange(pool.facts(), seedOf(list)).mapNotNull(pool::song)
    }

    private fun found(context: Context, list: SmartPlaylist): Found? {
        val file = file(context, list.id)
        if (!file.isFile) return null
        return runCatching { unpack(Found.serializer(), file.inputStream()) }.onFailure {
            Log.w(TAG, "songs from the phone could not be read: ${it.message}")
            file.delete()
        }.getOrNull()?.takeIf { it.rules == list.rules && it.account == HomeCache.accountOwner(context) }
    }

    /** Whether [list] can be put into another random order here. */
    fun canRefresh(context: Context, list: SmartPlaylist): Boolean {
        val criteria = list.criteria() ?: return false
        return criteria.isRandom && (picksAtRandom(criteria) || !file(context, list.id).isFile)
    }

    /** Forgets the phone's smart playlists, because it is no longer the TV's phone. */
    fun clear(context: Context) {
        if (!SmartPlaylists.exist(context) && !folder(context).isDirectory) return
        folder(context).deleteRecursively()
        SmartPlaylists.follow(context, emptySet(), emptyMap(), "")
        changes.value++
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun <T> unpack(form: KSerializer<T>, input: InputStream): T =
        input.use { Limited(GZIPInputStream(it), MOST_UNPACKED).use { text -> json.decodeFromStream(form, text) } }

    /** Ends with an error after [most] bytes, however little they took when they were packed. */
    private class Limited(input: InputStream, private var most: Long) : FilterInputStream(input) {
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }

        override fun read(into: ByteArray, from: Int, length: Int): Int = super.read(into, from, length).also(::count)

        private fun count(read: Int) {
            most -= read.coerceAtLeast(0)
            if (most < 0) throw IOException("too long")
        }
    }

    private fun folder(context: Context) = File(context.applicationContext.filesDir, FOLDER)

    private fun file(context: Context, id: String) = File(folder(context), id)

    /** One small file for each list that was deleted on this TV, with the name and the rules that it had. */
    private fun deleted(context: Context) = File(folder(context), "deleted")

    /** Enough songs to find the first four albums of nearly every list. */
    private const val COVER_SONGS = 200
}
