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
package com.music.spotui.recognize

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.recognize.LookupAnswer.Why
import com.music.spotui.net.ActiveNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the page shows. The texts are not translated yet. */
internal sealed interface RecognizeState {
    data object Idle : RecognizeState

    /** The microphone is on, or was until enough was [heard]. */
    data class Listening(val heard: Boolean) : RecognizeState

    /** [track] plays the song; it is null while it is looked for ([looking]) and when it was not found. */
    data class Found(val song: NamedSong, val track: SongsModel?, val looking: Boolean) : RecognizeState

    /** No song, and [text] says why. */
    data class Empty(val text: String) : RecognizeState
}

/**
 * Listens for the page and keeps what it found as long as the page is in the back stack. The
 * microphone is on only between [start] and the answer, [stop] or a phone call. Main thread.
 */
internal class RecognizeModel(
    private val context: Context,
    private val music: OwnMusic = PlayerMusic(context),
    private val sound: () -> SoundSource = ::Microphone,
    private val lookup: SongLookup = SongLookup.service,
    private val find: suspend (NamedSong) -> SongsModel? = { FoundSongs.find(context, it) },
    private val files: CoroutineDispatcher = Dispatchers.IO,
    private val online: () -> Boolean = { isOnline(context) },
) : ViewModel() {
    var state by mutableStateOf<RecognizeState>(RecognizeState.Idle)
        private set

    /** How loud it is, from 0 to 1. For drawing only: it changes 20 times a second. */
    var level by mutableFloatStateOf(0f)
        private set

    /** The songs that were heard before, the last one first. */
    var heard by mutableStateOf<List<HeardSong>>(emptyList())
        private set

    private var listening: Job? = null
    private var finding: Job? = null
    private val changes = Mutex()

    init {
        change { HeardSongs.all(context) }
    }

    /** Puts what [edit] makes of the list into [heard], one change after the other. A change is finished also when the page is left meanwhile. */
    private fun change(edit: () -> List<HeardSong>) {
        viewModelScope.launch {
            withContext(NonCancellable) { changes.withLock { heard = withContext(files) { edit() } } }
        }
    }

    fun start() {
        val before = listening
        if (before?.isActive == true) return
        finding?.cancel()
        if (music.inCall()) {
            state = RecognizeState.Empty(NO_MICROPHONE)
            return
        }
        state = RecognizeState.Listening(heard = false)
        listening = viewModelScope.launch {
            // One that was only just stopped still gives the microphone back and lets the music go on.
            before?.join()
            val watch = launch {
                while (isActive) {
                    delay(LOOK_MS)
                    // A call takes the microphone, and music that the listener starts would be heard instead of the room.
                    if (music.inCall() || state == RecognizeState.Listening(heard = false) && music.plays()) stop()
                }
            }
            val answer = try {
                hear()
            } finally {
                level = 0f
            }
            watch.cancel()
            show(answer)
        }
    }

    /** Hears and asks. The app's own music is paused while the microphone is on. Null without a microphone. */
    private suspend fun hear(): LookupAnswer? {
        var paused = music.pause()
        fun goOn() {
            if (paused) music.goOn()
            paused = false
        }
        try {
            // What was already handed to the loudspeaker sounds a little longer.
            if (paused) delay(FADES_MS)
            return SongListener(sound(), lookup).listen(
                onLevel = { now -> level = maxOf(now, level * FALLS) },
                onHeard = {
                    viewModelScope.launch {
                        if (state is RecognizeState.Listening) state = RecognizeState.Listening(heard = true)
                        // The last answer can take long on a slow network, and nothing is heard any more.
                        goOn()
                    }
                },
            )
        } finally {
            goOn()
        }
    }

    /** Ends the listening at once, if it goes on. */
    fun stop() {
        if (listening?.isActive != true) return
        listening?.cancel()
        state = RecognizeState.Idle
    }

    private fun show(answer: LookupAnswer?) {
        when (answer) {
            null -> state = RecognizeState.Empty(NO_MICROPHONE)
            LookupAnswer.NoMatch -> state = RecognizeState.Empty("No match found")
            is LookupAnswer.Failed -> state = RecognizeState.Empty(textOf(answer.why))
            is LookupAnswer.Match -> found(answer.song)
        }
    }

    private fun textOf(why: Why) = when (why) {
        Why.TOO_MANY -> "Too many tries. Wait a minute and try again."
        Why.SERVICE -> SERVICE_SILENT
        Why.UNREACHABLE -> if (online()) SERVICE_SILENT else "You're offline"
    }

    private fun found(song: NamedSong) {
        state = RecognizeState.Found(song, track = null, looking = true)
        val at = System.currentTimeMillis()
        // Kept before the search, which can take a while or be left.
        change { HeardSongs.add(context, HeardSong(at, song)) }
        finding = viewModelScope.launch {
            val track = trackOf(song)
            state = RecognizeState.Found(song, track, looking = false)
            if (track != null) change { HeardSongs.replace(context, heardAs(track, at, song)) }
        }
    }

    private suspend fun trackOf(song: NamedSong): SongsModel? = try {
        find(song)
    } catch (stopped: CancellationException) {
        throw stopped
    } catch (failed: Exception) {
        Log.w(TAG, "the song could not be looked for: ${failed.javaClass.simpleName}")
        null
    }

    private fun heardAs(track: SongsModel, at: Long, song: NamedSong) = HeardSong(
        at, NamedSong(track.title, track.singer, track.album, song.isrc, track.coverUri.ifEmpty { song.cover }), track.spotifyTrackId, track.url, track.id,
        picture = pictureOf(track, song).takeIf { it != track.coverUri }.orEmpty(),
    )

    /** Gives [use] the song of a row of [heard], which is looked for now when it was not found before, or null. */
    fun withTrack(row: HeardSong, use: (SongsModel?) -> Unit) {
        row.track()?.let { return use(it) }
        viewModelScope.launch {
            val track = trackOf(row.song)
            use(track)
            if (track != null) change { HeardSongs.replace(context, heardAs(track, row.at, row.song)) }
        }
    }

    fun forget(row: HeardSong) = change { HeardSongs.remove(context, row.at) }

    fun forgetAll() {
        heard = emptyList()
        change { HeardSongs.clear(context) }
    }

    private companion object {
        const val TAG = "SpotishitRecognize"
        const val SERVICE_SILENT = "The recognition service is not answering"
        const val NO_MICROPHONE = "The microphone is not available"

        /** How often is looked whether something ends the listening. */
        const val LOOK_MS = 200L
        const val FADES_MS = 250L

        /** How much of the loudness is left after a twentieth of a second without sound. */
        const val FALLS = 0.86f
    }
}

/** Whether the phone has a connection, so that a missing answer is not its fault. */
private fun isOnline(context: Context): Boolean = runCatching {
    context.getSystemService(ConnectivityManager::class.java)?.let(ActiveNetwork::capabilities)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}.getOrDefault(false)
