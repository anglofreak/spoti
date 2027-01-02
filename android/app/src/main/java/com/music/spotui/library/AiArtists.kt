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

package com.music.spotui.library

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.data.AtomicFiles
import com.music.spotui.di.CurrentSongState
import com.music.spotui.net.SharedHttp
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONObject

/**
 * Artists whose music is made with AI, as a community list names them, for listeners who do not want
 * such songs among those the app chooses for them ([Offered]). What the listener chose, such as
 * their own playlists, Liked Songs, albums and searches, is never compared with it.
 *
 * The list is asked for when the switch is turned on, and then at most once a day while something is
 * chosen. It is kept as sorted numbers of 8 bytes, read when it is needed and let go afterwards, never on
 * the main thread, which looks at what was found about the artists of known songs ([known]). With the
 * switch off there is no file, no request and nothing in memory.
 *
 * How the list is kept fresh is adapted from Metrolist
 * (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/shared/src/commonMain/kotlin/com/metrolist/shared/settings/AiSlopBlocklist.kt),
 * Copyright (C) the Metrolist contributors, GNU General Public License version 3. The list is
 * spotify-ai-blocker by CennoxX (https://github.com/CennoxX/spotify-ai-blocker), MIT License; NOTICE.md
 * names those whose entries it has.
 */
object AiArtists {
    private const val TAG = "SpotishitAiArtists"

    /** The settings, among those of playback, which a backup holds and a paired TV gets. */
    const val PREFERENCES = "settings_prefs"
    const val KEY = "ai_block"
    const val KEY_ALLOWED = "ai_allowed"

    private const val SOURCE = "https://raw.githubusercontent.com/CennoxX/spotify-ai-blocker/main/SpotifyAiArtists.csv"
    private const val FILE = "ai-artists"
    private const val ARTIST = "spotify:artist:"
    private const val DAY_MS = 24 * 3_600_000L

    /** After a failed request the next one waits so long, also while there is no list whose day has to pass. */
    private const val PAUSE_MS = 60_000L
    private const val PATIENCE_S = 30L
    private const val LARGEST = 4L * 1024 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fileLock = Any()

    @Volatile
    private var on: Boolean? = null

    private val _allowed = MutableStateFlow<Map<String, String>?>(null)

    /** The list as numbers, while something that was chosen lately still holds it. */
    @Volatile
    private var held = WeakReference<LongArray>(null)

    @Volatile
    private var asking: Job? = null

    /** The look at the age of the list that was started last. */
    @Volatile
    private var looking: Job? = null

    /** Whether the artists of the known songs are about to be compared with the list. */
    private val comparing = AtomicBoolean()

    /** When the last request failed, by the clock that nobody sets. */
    @Volatile
    private var failedAt = -PAUSE_MS

    /** Counts what changes the answers of [judge], for those who keep one. */
    @Volatile
    var revision = 0
        private set

    /** Opens the list; tests replace it. */
    internal var source: () -> InputStream = ::download

    /** Told when the kept list is read; for tests. */
    internal var opened: () -> Unit = {}

    private fun prefs(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)

    /** Whether the switch "Block AI-generated music" is on. */
    @JvmStatic
    fun isOn(context: Context): Boolean = on ?: prefs(context).getBoolean(KEY, false).also { on = it }

    /** Turns the switch on or off. The song that plays goes on. */
    @JvmStatic
    fun set(context: Context, wanted: Boolean) {
        prefs(context).edit().putBoolean(KEY, wanted).apply()
        follow(context, wanted)
    }

    /** Reads the settings again, after a backup was restored or a phone sent its own. */
    @JvmStatic
    fun restored(context: Context) {
        _allowed.value = null
        follow(context, prefs(context).getBoolean(KEY, false))
    }

    private fun follow(context: Context, wanted: Boolean) {
        val app = context.applicationContext
        if (on == false && !wanted) return
        on = wanted
        revision++
        if (!wanted) {
            asking?.cancel()
            held = WeakReference(null)
            FirstArtists.forget()
            scope.launch { deleteUnlessOn(app) }
        } else if (!file(app).exists()) {
            // Turning the switch off removes the file, so there is none when it was just turned on.
            failedAt = -PAUSE_MS
            refresh(app)
        }
        CurrentSongState.shared?.offersChanged()
    }

    private fun deleteUnlessOn(context: Context) = synchronized(fileLock) {
        if (!isOn(context)) file(context).delete()
    }

    /** The artists of the list that may be chosen all the same: the name of each by its address. */
    fun allowed(context: Context): StateFlow<Map<String, String>?> {
        if (_allowed.value == null) _allowed.value = readAllowed(context)
        return _allowed
    }

    private fun readAllowed(context: Context): Map<String, String> = runCatching {
        val saved = JSONObject(prefs(context).getString(KEY_ALLOWED, null) ?: return emptyMap())
        saved.keys().asSequence().associateWith { saved.optString(it) }
    }.getOrDefault(emptyMap())

    /** Allows the artist with this catalog [id], called [name], or takes that back when [name] is null. */
    @JvmStatic
    fun allow(context: Context, id: String, name: String?) {
        val now = LinkedHashMap(allowed(context).value.orEmpty())
        if (name == null) now.remove(ARTIST + id) else now[ARTIST + id] = name
        prefs(context).edit().apply { if (now.isEmpty()) remove(KEY_ALLOWED) else putString(KEY_ALLOWED, JSONObject(now as Map<*, *>).toString()) }.apply()
        _allowed.value = now
        revision++
        CurrentSongState.shared?.offersChanged()
    }

    /** The allowed artists as pairs of catalog id and name, in the order of their names. */
    @JvmStatic
    fun allowedArtists(context: Context): List<Pair<String, String>> =
        allowed(context).value.orEmpty().map { (address, name) -> address.removePrefix(ARTIST) to name }.sortedBy { it.second.lowercase() }

    /** What the list says about artists at this moment. It can hold the whole list, so nobody keeps it. */
    class Judge internal constructor(private val allowed: Set<Long>, private val listed: (Long) -> Boolean) {
        /** Whether songs whose first artist is [artist], a number of [CatalogNumbers], stay out of what is chosen. */
        fun leavesOut(artist: Long): Boolean = artist != 0L && listed(artist) && artist !in allowed

        fun leavesOut(artistId: String?): Boolean = leavesOut(CatalogNumbers.of(artistId))
    }

    private fun allowedNumbers(context: Context): Set<Long> =
        allowed(context).value.orEmpty().keys.mapTo(HashSet()) { CatalogNumbers.of(it.removePrefix(ARTIST)) }

    /**
     * What was found about the first artists of the songs in [FirstArtists], or null while the switch
     * is off. It reads no file, so the main thread asks here.
     */
    fun known(context: Context): Judge? =
        if (isOn(context) && !com.music.spotui.room.RoomGate.suppressesQueueFilters()) Judge(allowedNumbers(context), FirstArtists::isListed) else null

    /** Asks for a newer list when the last request is a day old or there is no list. Any thread; nobody waits for it. */
    fun askIfOld(context: Context) {
        if (!isOn(context)) return
        val app = context.applicationContext
        looking = scope.launch { if (isOld(app)) refresh(app) }
    }

    private fun isOld(context: Context): Boolean = file(context).run {
        length() == 0L || length() % Long.SIZE_BYTES != 0L || abs(System.currentTimeMillis() - lastModified()) >= DAY_MS
    }

    /** Finds out whether the list names [artist], of whom a song has just become known; for the main thread a moment later. */
    internal fun noted(context: Context, artist: Long) {
        if (Looper.myLooper() == Looper.getMainLooper()) return compareSoon(context)
        val listed = held.get() ?: read(context)?.also { held = WeakReference(it) } ?: return
        if (listed.binarySearch(artist) >= 0) FirstArtists.mark(artist)
    }

    private fun compareSoon(context: Context) {
        if (!comparing.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            comparing.set(false)
            compare(app)
        }
    }

    /** Compares the artists of all known songs with the list, and looks at the queue again when that tells more. It reads a file. */
    internal fun compare(context: Context) {
        if (!isOn(context)) return
        val listed = held.get() ?: read(context)?.also { held = WeakReference(it) } ?: return
        if (FirstArtists.compare(listed)) CurrentSongState.shared?.offersChanged()
    }

    /**
     * What the list says, or null while the switch is off or there is no list yet. When the last
     * request is a day old a newer list is asked for, unless [asks] is false; nobody waits for it.
     * It reads a file, so it is not for the main thread, see [known].
     */
    @JvmStatic
    @JvmOverloads
    fun judge(context: Context, asks: Boolean = true): Judge? {
        if (!isOn(context) || com.music.spotui.room.RoomGate.suppressesQueueFilters()) return null
        val listed = held.get() ?: read(context)?.also { held = WeakReference(it) }
        if (asks && (listed == null || isOld(context))) refresh(context)
        if (listed == null) return null
        return Judge(allowedNumbers(context)) { listed.binarySearch(it) >= 0 }
    }

    /** Whether the community list names the artist [id], allowed or not. It reads a file. */
    fun names(context: Context, id: String): Boolean {
        if (!isOn(context)) return false
        val listed = held.get() ?: read(context) ?: return false
        return listed.binarySearch(CatalogNumbers.of(id)) >= 0
    }

    /** The kept list, or null when there is none or it is damaged. */
    private fun read(context: Context): LongArray? {
        opened()
        val bytes = synchronized(fileLock) { runCatching { AtomicFiles.readBytes(file(context)) }.getOrNull() } ?: return null
        if (bytes.isEmpty() || bytes.size % Long.SIZE_BYTES != 0) return null
        val listed = LongArray(bytes.size / Long.SIZE_BYTES).also { ByteBuffer.wrap(bytes).asLongBuffer().get(it) }
        return listed.takeIf { (1 until it.size).all { i -> it[i] > it[i - 1] } }
    }

    @Synchronized
    private fun refresh(context: Context) {
        if (asking?.isActive == true) return
        if (SystemClock.elapsedRealtime() - failedAt < PAUSE_MS) return
        val app = context.applicationContext
        asking = scope.launch { renew(app) }
    }

    /** Asks for the list. The one that is kept stays without an answer, or with one of fewer than half of its artists. */
    internal fun renew(context: Context) {
        val before = read(context)
        val found = runCatching {
            source().use(::parse).also {
                if (it.isEmpty() || it.size * 2 < (before?.size ?: 0)) throw IOException("the list has ${it.size} artists")
            }
        }.onFailure { Log.w(TAG, "the list was not taken: ${it.message}") }.getOrNull()
        synchronized(fileLock) {
            // The switch may have been turned off meanwhile.
            if (!isOn(context)) return
            if (found == null) {
                failedAt = SystemClock.elapsedRealtime()
                // The time of the file is that of the last request, whatever its answer was.
                if (before != null) file(context).setLastModified(System.currentTimeMillis())
                return
            }
            val bytes = ByteBuffer.allocate(found.size * Long.SIZE_BYTES).also { it.asLongBuffer().put(found) }.array()
            runCatching { AtomicFiles.writeBytes(file(context), bytes) }.onFailure {
                Log.w(TAG, "the list was not stored: ${it.message}")
                failedAt = SystemClock.elapsedRealtime()
                return
            }
        }
        Log.i(TAG, "${found?.size} artists")
        held = WeakReference(found)
        if (found != null) FirstArtists.compare(found)
        revision++
        CurrentSongState.shared?.offersChanged()
    }

    /** A plain request, which says nothing about the listener or the app. */
    private fun download(): InputStream {
        val client = SharedHttp.base.newBuilder().callTimeout(PATIENCE_S, TimeUnit.SECONDS).build()
        val answer = client.newCall(Request.Builder().url(SOURCE).build()).execute()
        if (answer.isSuccessful) return answer.body.byteStream()
        answer.close()
        throw IOException("answer ${answer.code}")
    }

    /**
     * The artists that the lines of [stream] name, each with its catalog id behind the last comma. A
     * line without a valid id does not count. No more is read than a list may have, whatever length the
     * answer states.
     */
    internal fun parse(stream: InputStream): LongArray {
        var found = LongArray(16_384)
        var count = 0
        val limited = object : InputStream() {
            var left = LARGEST
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(into: ByteArray, from: Int, length: Int): Int =
                stream.read(into, from, length).also { left -= it; if (left < 0) throw IOException("the list is too long") }
        }
        limited.bufferedReader().forEachLine { line ->
            val number = CatalogNumbers.of(line.substringAfterLast(',').filterNot { it == '"' || it.isWhitespace() })
            if (number == 0L) return@forEachLine
            if (count == found.size) found = found.copyOf(count * 2)
            found[count++] = number
        }
        found.sort(0, count)
        var kept = 0
        for (i in 0 until count) if (i == 0 || found[i] != found[i - 1]) found[kept++] = found[i]
        return found.copyOf(kept)
    }

    /** Forgets everything but the stored settings, as a new start of the app would; for tests. */
    internal fun reopen() {
        asking?.cancel()
        asking = null
        on = null
        _allowed.value = null
        held = WeakReference(null)
        failedAt = -PAUSE_MS
        source = ::download
        opened = {}
        FirstArtists.forget()
    }

    /** Waits for a running request; for tests. */
    internal suspend fun settle() {
        looking?.join()
        asking?.join()
    }
}

/** Catalog ids as numbers, which need less space than their 22 letters. */
object CatalogNumbers {
    private const val LETTERS = 22
    private const val HALF = 0xFFFFFFFFL

    /**
     * The first 64 of the 128 bits that [id] stands for, or 0 when it is no catalog id. Two of a
     * million ids share a number with a chance of about one in forty million.
     */
    fun of(id: String?): Long {
        if (id == null || id.length != LETTERS) return 0
        // The value in four parts of 32 bits, the highest first.
        var a = 0L
        var b = 0L
        var c = 0L
        var d = 0L
        for (char in id) {
            val digit = when (char) {
                in '0'..'9' -> char - '0'
                in 'a'..'z' -> char - 'a' + 10
                in 'A'..'Z' -> char - 'A' + 36
                else -> return 0
            }
            d = d * 62 + digit
            c = c * 62 + (d ushr 32)
            b = b * 62 + (c ushr 32)
            a = a * 62 + (b ushr 32)
            d = d and HALF
            c = c and HALF
            b = b and HALF
            // The value would need more than 128 bits, which no id does.
            if (a > HALF) return 0
        }
        return (a shl 32) or b
    }
}
