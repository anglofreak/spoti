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

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.music.spotui.data.api.HomeCache
import com.music.spotui.dj.DjReelTaste
import com.music.spotui.library.Offered
import java.util.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Previews feed as a linked computer shares it: a song shown on one device is not shown on the
 * other, the computer gets the songs that come next here, and what the listener does with a song there
 * teaches this phone's feed as well.
 *
 * While the feed is open on the phone its own engine is used; at other times one that was read from
 * the saved state and is written back. An engine is only used on the main thread.
 */
internal object DeskReel {
    private const val SONGS = 40
    private const val SEEN = 2_000
    private const val CLIP_MS = 30_000L
    private const val SAVE_MS = 4_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val loading = Mutex()
    private var open: ReelEngine? = null
    private var kept: ReelEngine? = null
    private var store: ReelStore? = null
    private var unsaved = false
    private val save = Runnable { snapshot()?.let { store?.write(it) } }

    /** The feed on this phone was opened with [engine]. Main thread. */
    fun opened(engine: ReelEngine) {
        open = engine
    }

    /** The feed with [engine] was closed and saved. Main thread. */
    fun closed(engine: ReelEngine) {
        if (open === engine) open = null
    }

    /** Writes what a computer changed, before the feed on this phone reads the saved state. */
    suspend fun settle() {
        val last = withContext(Dispatchers.Main) {
            snapshot(ifChanged = true).also { kept = null }
        } ?: return
        store?.write(last)?.join()
    }

    private fun snapshot(ifChanged: Boolean = false): ReelStore.Snapshot? {
        val engine = kept ?: return null
        if (ifChanged && !unsaved) return null
        unsaved = false
        main.removeCallbacks(save)
        return ReelStore.snapshot(engine, 0, System.currentTimeMillis())
    }

    /** Runs [work] with the engine that is in use, on the main thread. */
    private suspend fun <T> with(context: Context, work: (ReelEngine) -> T): T = loading.withLock {
        val files = ReelStore(context)
        val saved = if (withContext(Dispatchers.Main) { open ?: kept } == null) withContext(Dispatchers.IO) { files.read() } else null
        withContext(Dispatchers.Main) {
            val engine = open ?: kept ?: ReelEngine(Random(System.nanoTime())).also {
                if (saved != null) it.restoreFeed(ReelStore.restore(it, saved, System.currentTimeMillis()))
                store = files
                kept = it
            }
            work(engine).also {
                if (engine === open) return@also
                unsaved = true
                main.removeCallbacks(save)
                main.postDelayed(save, SAVE_MS)
            }
        }
    }

    /** Answers the question `reel`. */
    suspend fun answer(context: Context, body: JSONObject): JSONObject {
        body.optJSONObject("view")?.let { view ->
            val song = view.optJSONObject("song")?.let(::item) ?: return JSONObject()
            with(context) { learn(it, song, view) }
            if (view.optBoolean("refused")) withContext(Dispatchers.IO) { DjReelTaste.load(context, 9_000L)?.turnDown(song.id, song.artist) }
            return JSONObject()
        }
        val seenThere = body.optJSONArray("seen")
        val taste = withContext(Dispatchers.IO) { runCatching { DjReelTaste.load(context, 9_000L) }.getOrNull() }
        val found = withContext(Dispatchers.IO) { Offered.among(context, taste?.discoveries(SONGS * 2).orEmpty()) { it.id } }
        val likedIds = withContext(Dispatchers.Default) { taste?.likedIds().orEmpty() }
        return with(context) { engine ->
            for (at in 0 until (seenThere?.length() ?: 0)) {
                val id = seenThere!!.optString(at)
                if (ReelItem.validId(id) && !engine.wasSeen(id)) engine.markSeen(id)
            }
            engine.liked += likedIds
            engine.liked += HomeCache.likedSongs.orEmpty().map { it.spotifyTrackId }
            JSONObject()
                .put("seen", JSONArray(engine.seenLines().takeLast(SEEN).map { it.substringBefore('\t') }))
                .put("songs", JSONArray(next(engine, found).map(::row)))
        }
    }

    /** The songs that come next in the feed of this phone, and then those the DJ has gathered. */
    fun next(engine: ReelEngine, found: List<ReelItem>): List<ReelItem> {
        val coming = engine.items.filter { !engine.wasSeen(it.id) && it.id !in engine.liked && it.id !in engine.rejected }
        return (coming + found.filter(engine::eligible)).distinctBy { it.titleKey }.take(SONGS)
    }

    /** Takes over what the listener did with [song] on the computer. */
    fun learn(engine: ReelEngine, song: ReelItem, view: JSONObject) {
        val item = engine.items.firstOrNull { it.id == song.id } ?: song
        val share = view.optDouble("share", 0.0).coerceIn(0.0, 10.0)
        engine.markSeen(item.id)
        if (view.optBoolean("liked")) engine.like(item)
        engine.record(
            ReelView(
                item = item,
                listenedMs = (share * CLIP_MS).toLong(),
                clipMs = CLIP_MS,
                loops = share.toInt(),
                liked = view.optBoolean("liked"),
                fullPlay = view.optBoolean("played"),
                rejected = view.optBoolean("refused"),
            ),
        )
        // The feed goes on after this song when it is opened here.
        if (engine === kept) engine.remove(item.id)
    }

    private fun item(row: JSONObject): ReelItem? = ReelItem(
        id = row.optString("spotifyTrackId"),
        title = row.optString("title"),
        artist = row.optString("singer").ifBlank { row.optString("artist") },
        album = row.optString("album"),
        cover = row.optString("coverUri"),
        durationMs = row.optInt("durationMs"),
        explicit = row.optBoolean("explicit"),
        lane = "d:dj",
    ).takeIf { ReelItem.validId(it.id) }

    private fun row(item: ReelItem): JSONObject = JSONObject()
        .put("id", item.songId)
        .put("spotifyTrackId", item.id)
        .put("title", item.title)
        .put("singer", item.artist)
        .put("album", item.album)
        .put("coverUri", item.cover)
        .put("durationMs", item.durationMs)
        .put("explicit", item.explicit)
        .put("reason", item.reason)
}
