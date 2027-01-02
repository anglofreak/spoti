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
package com.music.spotui.share.video

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.karaoke.KaraokeInput
import com.music.spotui.net.MeteredNetwork
import com.music.spotui.share.ShareTarget
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Makes the videos of one open share sheet. A video is begun as soon as the listener rests on it, so that a tap on Save or
 * on an app finds it finished, or nearly so. One that is being saved is finished after the sheet has closed. Main thread.
 */
internal class ShareVideoMaker(private val context: Context, private val target: ShareTarget) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val playing = target.audioInput ?: ShareAudioResolver.playing(target.song)

    /** The song as it can be read without asking a source for it. */
    private val near = scope.async(Dispatchers.IO, CoroutineStart.LAZY) { ShareAudioResolver.resolve(app, target.song, playing) }

    /** Where the sound comes from, looked for once for all videos of the sheet; null when no source has the song. */
    private val source = scope.async(Dispatchers.IO, CoroutineStart.LAZY) { near.await() ?: fromSources() }

    /** The file that a source delivered for the sound. */
    @Volatile
    private var fetched: File? = null

    private class Making(val spec: LyricVideoSpec) {
        val stopped = AtomicBoolean(false)
        val picture = mutableFloatStateOf(0f)
        val sound = mutableFloatStateOf(0f)
        lateinit var file: Deferred<File?>
    }

    private var making by mutableStateOf<Making?>(null)
    private var resting: LyricVideoSpec? = null

    /** The taps that wait for the video, by the name of their button; true for those that go on without the sheet. */
    private val waiting = mutableStateMapOf<String, Boolean>()
    private val taps = HashMap<String, Job>()

    /** Whether the sheet has closed; only a video that is being saved goes on then. */
    var closed = false
        private set

    /** Whether the video turned out to have no sound, as no source has the song. */
    var silent by mutableStateOf(false)
        private set

    /** How much of the video that the button [tap] waits for is made, or null when it does not wait. */
    fun progress(tap: String): Float? {
        if (tap !in waiting) return null
        val now = making ?: return 0f
        return now.picture.floatValue * PICTURE_PART + now.sound.floatValue * (1f - PICTURE_PART)
    }

    /** Begins [spec] ahead of a tap, unless its sound would have to come over a network that is paid for by use. */
    fun prepare(spec: LyricVideoSpec) {
        resting = spec
        scope.launch {
            if (near.await() == null && MeteredNetwork.isMetered(app)) return@launch
            if (resting === spec) make(spec)
        }
    }

    /** The listener has left the video: one that nobody waits for is not finished. */
    fun rest() {
        resting = null
        if (waiting.isEmpty() && making?.file?.isCompleted == false) stop()
    }

    /** Hands [then] the finished video [spec] for the button [tap]. With [keeps], also after the sheet has closed. */
    fun take(spec: LyricVideoSpec, tap: String, keeps: Boolean = false, then: suspend (File) -> Unit) {
        if (tap in waiting) return
        val now = make(spec)
        waiting[tap] = keeps
        taps[tap] = scope.launch {
            try {
                val file = now.file.await()
                if (file != null) then(file) else if (!now.stopped.get()) AppNotice.error(Lang.t("Couldn't make the video"))
            } finally {
                waiting -= tap
                taps -= tap
                if (closed && waiting.isEmpty()) end()
            }
        }
    }

    /** The sheet has closed. */
    fun close() {
        closed = true
        resting = null
        waiting.filterValues { !it }.keys.toList().forEach { taps[it]?.cancel() }
        if (waiting.isEmpty()) end()
    }

    private fun end() {
        stop()
        scope.cancel()
        fetched?.delete()
    }

    private fun stop() {
        making?.stopped?.set(true)
        making = null
    }

    private fun make(spec: LyricVideoSpec): Making {
        making?.takeIf { it.spec == spec }?.let { return it }
        stop()
        val now = Making(spec)
        making = now
        now.file = scope.async {
            val began = SystemClock.elapsedRealtime()
            fun since() = SystemClock.elapsedRealtime() - began
            val sound = async(Dispatchers.IO) {
                val input = source.await()
                val track = input?.let { AudioClipEncoder.encode(app, it, spec.startMs, spec.endMs, spec.sound, now.stopped::get) }
                now.sound.floatValue = 1f
                Log.i(TAG, if (track == null) "no sound after ${since()} ms" else "sound after ${since()} ms, ${if (fetched == null) "of the song as it plays" else "from another source"}")
                track
            }
            val picture = withContext(Dispatchers.IO) {
                LyricVideoEncoder.encode(context, spec, now.stopped) { now.picture.floatValue = it }
            }
            Log.i(TAG, "picture after ${since()} ms")
            val track = if (picture == null) null else sound.await()
            val file = if (picture == null || now.stopped.get()) null else withContext(Dispatchers.IO) { LyricVideoEncoder.write(app, picture, track) }
            if (file != null) silent = track == null
            // A video that failed is tried again with the next tap.
            if (file == null && making === now) making = null
            file
        }
        return now
    }

    private suspend fun fromSources(): KaraokeInput? {
        val song = target.song ?: return null
        val file = try {
            withTimeoutOrNull(FETCH_MS) { ShareAudioResolver.fetch(app, song) }
        } catch (stopped: CancellationException) {
            throw stopped
        } catch (error: Exception) {
            Log.w(TAG, "No source delivered the sound", error)
            null
        } ?: return null
        fetched = file
        return KaraokeInput(android.net.Uri.fromFile(file), null, readable = true)
    }

    private companion object {
        const val TAG = "ShareVideo"

        /** How much of the time a video takes is its picture's. */
        const val PICTURE_PART = 0.85f

        /** How long the listener's sources have to deliver the song; without it the video is made without sound. */
        const val FETCH_MS = 60_000L
    }
}
