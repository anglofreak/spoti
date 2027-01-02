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

import com.music.spotui.wear.shared.RecognitionSignature
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Listens to [sound] and asks [lookup] which song it is, after 5, 9 and 12 seconds of sound, until
 * there is a match. The sound becomes a fingerprint ([RecognitionSignature]) as it comes in; only
 * that is given to [lookup].
 */
internal class SongListener(private val sound: SoundSource, private val lookup: SongLookup) {
    /**
     * The answer, or null when there is nothing to listen with. [onLevel] hears about 20 times a
     * second how loud it is, from 0 to 1, and [onHeard] when enough was heard and [sound] is closed.
     * When the caller is cancelled, [sound] is closed before this returns, and a request that is
     * under way is not waited for.
     */
    suspend fun listen(onLevel: (Float) -> Unit, onHeard: () -> Unit): LookupAnswer? = withContext(Dispatchers.IO) {
        var asking: Deferred<LookupAnswer>? = null
        try {
            if (!sound.open()) return@withContext null
            val heard = RecognitionSignature.Listening()
            val chunk = ShortArray(RecognitionSignature.SAMPLE_RATE / 20)
            val moments = ArrayDeque(ASK_AFTER_MS)
            var silent = 0
            while (heard.durationMs < MOST_MS) {
                currentCoroutineContext().ensureActive()
                asking?.takeIf { it.isCompleted }?.let { done ->
                    val answer = done.await()
                    if (answer != LookupAnswer.NoMatch) return@withContext answer
                    asking = null
                }
                if (asking == null && moments.isNotEmpty() && heard.durationMs >= moments.first()) {
                    while (moments.isNotEmpty() && heard.durationMs >= moments.first()) moments.removeFirst()
                    asking = ask(heard.signature())
                }
                val count = sound.read(chunk)
                // Another app took the microphone, or its service ended: no sound will come any more.
                if (count <= 0) return@withContext null
                heard.add(chunk, count)
                val level = levelOf(chunk, count)
                onLevel(level)
                silent = if (level == 0f) silent + 1 else 0
                // Not the quiet of a room: another app has the microphone, or it was switched off in the system.
                if (silent > 0 && silent % SILENT_CHUNKS == 0 && sound.isWithheld()) return@withContext null
            }
            sound.close()
            onHeard()
            asking?.await()?.let { if (it != LookupAnswer.NoMatch) return@withContext it }
            ask(heard.signature()).also { asking = it }.await()
        } finally {
            sound.close()
            asking?.cancel()
        }
    }

    /** Asks beside the listening. The request belongs to no caller, because it cannot be interrupted and nobody should wait for it. */
    private fun ask(signature: RecognitionSignature): Deferred<LookupAnswer> = CoroutineScope(Dispatchers.IO).async {
        // Silence has no peaks, and no service knows a song without any.
        if (signature.peakCount == 0) LookupAnswer.NoMatch else lookup.ask(signature.uri(), signature.durationMs)
    }

    private fun levelOf(samples: ShortArray, count: Int): Float {
        var peak = 0
        for (i in 0 until count) peak = maxOf(peak, abs(samples[i].toInt()))
        // Quiet music shows as well, as the ear hears it.
        return sqrt(peak / 32768f).coerceAtMost(1f)
    }

    private companion object {
        val ASK_AFTER_MS = listOf(5_000L, 9_000L)
        const val MOST_MS = 12_000L

        /** After how many twentieths of a second without any sound the source is asked for the reason. */
        const val SILENT_CHUNKS = 20
    }
}
