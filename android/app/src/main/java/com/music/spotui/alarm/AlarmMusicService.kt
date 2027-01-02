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
package com.music.spotui.alarm

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import com.music.spotui.cast.CastMediaServer
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.net.SharedHttp
import com.music.spotui.play.ChosenList
import com.music.spotui.play.ChosenSongs
import com.music.spotui.play.LocalShuffle
import com.music.spotui.queue.QueueTools
import com.music.spotui.radio.RadioDirectory
import com.music.spotui.tvsync.PhoneCacheCatalog
import com.music.spotui.tvsync.TvLanHttp
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Gives the alarm its music. It runs in the app's own process, where the files, the downloads and the
 * sources of songs are, and only while [AlarmService] is bound to it. The alarm asks for the songs once
 * and then reads each from an address on this phone.
 */
class AlarmMusicService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var server: AlarmSongServer? = null

    private val questions = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == LOAD) message.replyTo?.let { answerTo ->
            scope.launch {
                val found = withContext(Dispatchers.IO) { runCatching { songs() }.onFailure { Log.w(MusicAlarm.TAG, "no songs", it) }.getOrNull() }
                runCatching { answerTo.send(Message.obtain(null, SONGS).apply { data = found ?: Bundle() }) }
            }
        }
        true
    })

    override fun onBind(intent: Intent?): IBinder = questions.binder

    override fun onDestroy() {
        scope.cancel()
        server?.stop()
        super.onDestroy()
    }

    private suspend fun songs(): Bundle {
        val list = AlarmSettings.list(this)
        val songs = order(ChosenSongs.of(this, list, PATIENCE), list).take(MOST)
        val addresses = if (list.kind == ChosenList.Kind.RADIO) {
            val stream = if (SharedHttp.internetAllowed()) RadioDirectory.resolve(this, list.id)?.streamUrl.orEmpty() else ""
            if (stream.isEmpty()) return Bundle()
            listOf(stream)
        } else {
            server?.stop()
            AlarmSongServer(applicationContext, songs).also { server = it }.addresses
        }
        return Bundle().apply {
            putStringArray(ADDRESSES, addresses.toTypedArray())
            putStringArray(TITLES, songs.map { it.title }.toTypedArray())
            putStringArray(ARTISTS, songs.map { it.singer }.toTypedArray())
        }
    }

    /** Mixed where the list is; a song that lies on the phone goes first, and without a network all of those do. */
    private fun order(songs: List<SongsModel>, list: ChosenList): List<SongsModel> {
        if (list.inOrder || songs.size < 2) return songs
        val here = runCatching { idsOnPhone() }.getOrDefault(emptySet())
        return localFirst(LocalShuffle.order(songs), isOnline()) { it.isFile() || QueueTools.trackIdOf(it).orEmpty() in here }
    }

    private fun SongsModel.isFile() = CastMediaServer.isFile(url.trim())

    private fun idsOnPhone(): Set<String> =
        getDownloadedEntries(this).mapTo(HashSet()) { (song, _) -> song.spotifyTrackId } +
            PhoneCacheCatalog.entries(this).map { it.spotifyTrackId } - ""

    private fun isOnline(): Boolean {
        if (!SharedHttp.internetAllowed()) return false
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    companion object {
        const val LOAD = 1
        const val SONGS = 2
        const val ADDRESSES = "addresses"
        const val TITLES = "titles"
        const val ARTISTS = "artists"
        private const val PATIENCE = 25_000L

        /** More than half an hour of songs. */
        private const val MOST = 60

        /** [songs] with one that is [here] at the beginning, or all of those when the phone is not [online]. */
        internal fun <T> localFirst(songs: List<T>, online: Boolean, here: (T) -> Boolean): List<T> {
            if (!online) return songs.sortedBy { !here(it) }
            val first = songs.indexOfFirst(here)
            return if (first <= 0) songs else listOf(songs[first]) + songs.filterIndexed { at, _ -> at != first }
        }
    }
}

/**
 * Answers the alarm's player on an address that only this phone can reach and that holds a random
 * number, so that no other app finds the songs.
 */
internal class AlarmSongServer(private val context: Context, private val songs: List<SongsModel>) {
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val pool = ThreadPoolExecutor(0, 8, 20, TimeUnit.SECONDS, SynchronousQueue()) { Thread(it, "Spoti-alarm-song").apply { isDaemon = true } }

    val addresses: List<String> = songs.indices.map { "http://127.0.0.1:${socket.localPort}/$secret/$it" }

    init {
        Thread({ accept() }, "Spoti-alarm-accept").apply { isDaemon = true }.start()
    }

    fun stop() {
        runCatching { socket.close() }
        pool.shutdownNow()
    }

    private fun accept() {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            runCatching { pool.execute { answer(client) } }.onFailure { runCatching { client.close() } }
        }
    }

    private fun answer(client: Socket) = client.use {
        runCatching {
            client.soTimeout = 60_000
            val request = TvLanHttp.readRequest(BufferedInputStream(client.getInputStream())) ?: return@use
            val output = BufferedOutputStream(client.getOutputStream(), 64 * 1024)
            val song = songAt(request.path)
            if (song == null || request.method != "GET") {
                TvLanHttp.writeResponse(output, 404, contentType = "text/plain")
            } else {
                CastMediaServer.serveSong(context, song, request.header("range"), false, output, "the alarm", emptySet())
            }
            output.flush()
        }.onFailure { Log.d(MusicAlarm.TAG, "song ended: ${it.message}") }
    }

    internal fun songAt(path: String): SongsModel? {
        val parts = path.split('/')
        return if (parts.size == 3 && parts[1] == secret) parts[2].toIntOrNull()?.let(songs::getOrNull) else null
    }
}
