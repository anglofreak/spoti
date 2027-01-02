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

package com.metrolist.spotify

import com.metrolist.spotify.Spotify.SpotifyException
import com.metrolist.spotify.SpotifyRequests.SPCLIENT
import com.metrolist.spotify.SpotifyRequests.answer
import okhttp3.MediaType.Companion.toMediaType

/**
 * Named sets of the account's collection, such as the artists that never play. Each set is a list
 * of catalog addresses, read page by page ([all]), read again by what changed since ([changes])
 * and changed entry by entry ([write]). The service is spclient's `collection/v2` and speaks
 * Protobuf:
 *
 *   PageRequest { username = 1; set = 2; pagination_token = 3; limit = 4 }
 *   PageResponse { repeated CollectionItem items = 1; next_page_token = 2; sync_token = 3 }
 *   DeltaRequest { username = 1; set = 2; last_sync_token = 3 }
 *   DeltaResponse { delta_update_possible = 1; repeated CollectionItem items = 2; sync_token = 3 }
 *   WriteRequest { username = 1; set = 2; repeated CollectionItem items = 3; client_update_id = 4 }
 *   CollectionItem { uri = 1; added_at = 2; is_removed = 3; context_uri = 4; item_data = 5 }
 */
object SpotifyCollection {
    /** Artists that never play. */
    const val ARTISTS = "artistban"

    /** Songs and playlists that do not count for recommendations. */
    const val TASTE = "ignoreinrecs"

    /** Songs hidden in one list, which is the entry's context. */
    const val HIDDEN = "playcontextbans"

    /** Recommendations the listener does not want. */
    const val NOT_INTERESTED = "notinterested"

    /** Songs that are not suggested for some time. */
    const val SNOOZED = "snoozedrecs"

    private const val PAGE = 300

    /** More pages than any set has; a service that repeats its token ends here. */
    private const val MOST_PAGES = 200
    private val PROTOBUF = "application/vnd.collection-v2.spotify.proto".toMediaType()

    /** The kind of a hidden song's list: the list itself, and not songs that were added to it. */
    private const val FROM_CONTEXT = 1L
    private const val BAN_DATA = 1001
    private const val SNOOZE_DATA = 1005

    /**
     * One entry of a set. [context] is the list a song is hidden in. [addedAt] and [until] are in
     * seconds; [until] is the end of a snooze and [snoozedIn] the list it was chosen in.
     */
    data class Entry(
        val uri: String,
        val context: String = "",
        val addedAt: Long = 0,
        val removed: Boolean = false,
        val until: Long = 0,
        val snoozedIn: String = "",
    )

    /** The entries of a whole set and the [token] from which [changes] continues. */
    data class Listing(val entries: List<Entry>, val token: String)

    /** Every entry of the set [name]. */
    suspend fun all(name: String): Result<Listing> = answer {
        everyPage(name) { next -> readPage(post("paging", name) { user -> pageRequest(user, name, next) }) }
    }

    /** What the pages of the set [name] hold together. It ends when a page names no next one, or one that was asked for before. */
    internal suspend fun everyPage(name: String, page: suspend (next: String) -> Page): Listing {
        val found = ArrayList<Entry>()
        val asked = HashSet<String>()
        var next = ""
        var token = ""
        repeat(MOST_PAGES) {
            val read = page(next)
            found += read.entries
            if (read.token.isNotEmpty()) token = read.token
            if (read.next.isEmpty() || !asked.add(read.next)) return Listing(found, token)
            next = read.next
        }
        throw SpotifyException(500, "collection $name does not end", incomplete = true)
    }

    /**
     * What changed in the set [name] since [token], removed entries included. Null when the
     * service cannot tell, and the set has to be read as a whole ([all]).
     */
    suspend fun changes(name: String, token: String): Result<Listing?> = answer {
        readDelta(post("delta", name) { user -> deltaRequest(user, name, token) })
    }

    /**
     * Adds [entries] to the set [name], or takes those out that are [Entry.removed]. Nothing is sent
     * when [current] says that the account they belong to is no longer signed in.
     */
    suspend fun write(name: String, entries: List<Entry>, updateId: String, current: () -> Boolean): Result<Unit> = answer {
        post("write", name, current) { user -> writeRequest(user, name, entries, updateId) }
    }

    /** What the catalog entries [uris] are called; those without an answer are missing. */
    suspend fun names(uris: List<String>): Result<Map<String, String>> = answer { PodcastCatalog.names(uris) }

    private suspend fun post(call: String, name: String, current: () -> Boolean = { true }, body: (user: String) -> ByteArray): ByteArray {
        val token = SpotifyRequests.accountToken()
        val user = Spotify.currentUserId()
        // Another account can sign in while the user's id is asked for. The token and the id that go out belong together.
        if (Spotify.accessToken != token || !current()) throw SpotifyException(401, "the account changed")
        val response = SpotifyRequests.client.post("${SPCLIENT}collection/v2/$call") {
            header("Authorization", "Bearer $token")
            header("Accept", PROTOBUF.toString())
            setBody(body(user), PROTOBUF)
        }
        Spotify.hooks.recordNetworkRequest("collection-$call", name, response.status.value)
        if (response.status.value !in 200..299) throw SpotifyException(response.status.value, "collection $call $name HTTP ${response.status.value}")
        return response.readRawBytes()
    }

    internal fun pageRequest(user: String, name: String, next: String): ByteArray =
        ProtoWriter().string(1, user).string(2, name).apply { if (next.isNotEmpty()) string(3, next) }.varint(4, PAGE.toLong()).toByteArray()

    internal fun deltaRequest(user: String, name: String, token: String): ByteArray =
        ProtoWriter().string(1, user).string(2, name).string(3, token).toByteArray()

    internal fun writeRequest(user: String, name: String, entries: List<Entry>, updateId: String): ByteArray {
        val request = ProtoWriter().string(1, user).string(2, name)
        for (entry in entries) request.bytes(3, item(name, entry))
        return request.string(4, updateId).toByteArray()
    }

    private fun item(name: String, entry: Entry): ByteArray {
        val item = ProtoWriter().string(1, entry.uri)
        if (entry.addedAt > 0) item.varint(2, entry.addedAt)
        if (entry.removed) item.varint(3, 1)
        if (entry.context.isNotEmpty()) item.string(4, entry.context)
        val data = when {
            entry.removed -> null
            name == HIDDEN -> ProtoWriter().bytes(BAN_DATA, ProtoWriter().varint(1, FROM_CONTEXT).toByteArray())
            name == SNOOZED && entry.until > 0 -> {
                val end = ProtoWriter().varint(1, entry.until).toByteArray()
                val snooze = ProtoWriter().bytes(1, end).apply { if (entry.snoozedIn.isNotEmpty()) string(2, entry.snoozedIn) }
                ProtoWriter().bytes(SNOOZE_DATA, snooze.toByteArray())
            }
            else -> null
        }
        if (data != null) item.bytes(5, data.toByteArray())
        return item.toByteArray()
    }

    internal class Page(val entries: List<Entry>, val next: String, val token: String)

    internal fun readPage(answer: ByteArray): Page {
        val entries = ArrayList<Entry>()
        var next = ""
        var token = ""
        val page = ProtoReader(answer)
        while (page.next()) when {
            page.field == 1 && page.isBytes -> readItem(page.bytes())?.let(entries::add)
            page.field == 2 && page.isBytes -> next = page.string()
            page.field == 3 && page.isBytes -> token = page.string()
            else -> page.skip()
        }
        return Page(entries, next, token)
    }

    internal fun readDelta(answer: ByteArray): Listing? {
        var possible = false
        val entries = ArrayList<Entry>()
        var token = ""
        val delta = ProtoReader(answer)
        while (delta.next()) when {
            delta.field == 1 && !delta.isBytes -> possible = delta.varint() != 0L
            delta.field == 2 && delta.isBytes -> readItem(delta.bytes())?.let(entries::add)
            delta.field == 3 && delta.isBytes -> token = delta.string()
            else -> delta.skip()
        }
        return if (possible) Listing(entries, token) else null
    }

    private fun readItem(bytes: ByteArray): Entry? {
        var entry = Entry("")
        val item = ProtoReader(bytes)
        while (item.next()) when {
            item.field == 1 && item.isBytes -> entry = entry.copy(uri = item.string())
            item.field == 2 && !item.isBytes -> entry = entry.copy(addedAt = item.varint())
            item.field == 3 && !item.isBytes -> entry = entry.copy(removed = item.varint() != 0L)
            item.field == 4 && item.isBytes -> entry = entry.copy(context = item.string())
            item.field == 5 && item.isBytes -> entry = withData(entry, item.bytes())
            else -> item.skip()
        }
        return entry.takeIf { it.uri.isNotEmpty() }
    }

    private fun withData(entry: Entry, bytes: ByteArray): Entry {
        var read = entry
        ProtoReader(bytes).each(SNOOZE_DATA) { snooze ->
            while (snooze.next()) when {
                snooze.field == 1 && snooze.isBytes -> {
                    val end = ProtoReader(snooze.bytes())
                    while (end.next()) if (end.field == 1 && !end.isBytes) read = read.copy(until = end.varint()) else end.skip()
                }
                snooze.field == 2 && snooze.isBytes -> read = read.copy(snoozedIn = snooze.string())
                else -> snooze.skip()
            }
        }
        return read
    }
}
