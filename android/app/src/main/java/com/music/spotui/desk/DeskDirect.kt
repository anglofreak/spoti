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

package com.music.spotui.desk

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import java.io.FileOutputStream
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Sends Direct and extension playback of this phone to a linked computer when the listener
 * allows it there. The computer resolves the track with its own Spotify session and Widevine or
 * TunePat key, and the phone reads the decrypted bytes back over the encrypted link as a pipe.
 */
object DeskDirect {
    private const val PREFS = "spotishit_desks"
    private const val KEY = "direct_from_pc"
    private const val TAG = "SpotishitComputer"

    fun enabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun setEnabled(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }

    fun failure(providerId: String, message: String): PluginHostResult.Failure =
        PluginHostResult.Failure(
            PluginHostError.PluginReported(
                providerId,
                PluginError(code = PluginContract.ErrorCode.ERROR_NOT_FOUND, message = message),
            ),
        )

    fun log(message: String, error: Throwable? = null) {
        if (error == null) Log.w(TAG, message) else Log.w(TAG, message, error)
    }
}

/**
 * The computer as a stream source, while the listener switched it on and a computer is linked.
 * It uses a pipe rather than an address because the bytes come over the link, not from a server
 * on the telephone.
 */
class ComputerDirectProvider(private val context: Context) : BuiltInProvider {
    override val providerId: String = ProviderDefaults.COMPUTER_ID
    override val displayName: String = "Computer"
    override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.STREAM)
    override val defaultPriority: Int = 200

    override fun supportsQuality(qualityTier: String): Boolean = DeskDirect.enabled(context) && DeskLink.active

    override suspend fun matchTrack(track: TrackDescriptor): PluginHostResult<MatchResult> {
        val id = track.spotifyTrackId
        if (id.isNullOrBlank() && track.title.isBlank()) return failure("no track")
        return PluginHostResult.Success(MatchResult(matched = true, providerTrackId = id, matchedTitle = track.title, displayLabel = displayName))
    }

    override suspend fun resolveStream(track: TrackDescriptor, previousMatch: MatchResult?): PluginHostResult<StreamResult> = withContext(Dispatchers.IO) {
        val session = DeskLink.all().firstOrNull { it.open } ?: return@withContext failure("no computer is connected")
        val query = JSONObject()
            .put("spotifyId", track.spotifyTrackId.orEmpty())
            .put("title", track.title)
            .put("artist", track.artists.firstOrNull().orEmpty())
            .put("album", track.album.orEmpty())
            .put("durationMs", track.durationMs)
        try {
            val answer = session.ask("pc-open", query, OPEN_MS)
            val id = answer.optString("id")
            if (id.isBlank()) return@withContext failure(answer.optString("error", "the computer gave no sound"))
            val size = answer.optLong("size", -1L)
            val mime = answer.optString("mime", "audio/mp4")
            val label = answer.optString("label", "Computer")
            val pipe = ParcelFileDescriptor.createPipe()
            val read = pipe[0]
            val write = pipe[1]
            Thread({
                var done = false
                try {
                    FileOutputStream(write.fileDescriptor).use { output ->
                        var at = 0L
                        while (size < 0L || at < size) {
                            val want = if (size > 0) min(PIECE.toLong(), size - at).toInt() else PIECE
                            val bytes = runBlocking { session.piece("pc-read", JSONObject().put("file", id).put("at", at).put("length", want), READ_MS) }
                            if (bytes.isEmpty()) break
                            output.write(bytes)
                            at += bytes.size
                        }
                        done = true
                    }
                } catch (error: Throwable) {
                    DeskDirect.log("computer stream ended: ${error.message}", error)
                } finally {
                    runCatching { write.close() }
                    if (!done) runCatching { read.close() }
                    runCatching { runBlocking { session.ask("pc-close", JSONObject().put("file", id), 2_000L) } }
                }
            }, "SpotishitComputerStream").apply { isDaemon = true }.start()
            val audio = AudioMetadata(
                mimeType = mime,
                qualityLabel = answer.optString("quality", label).ifBlank { label },
                contentLengthBytes = size,
            )
            PluginHostResult.Success(
                StreamResult(
                    status = PluginContract.StreamStatus.OK,
                    transportType = PluginContract.TransportType.PIPE_FD,
                    streamUrl = null,
                    streamFd = read,
                    seekable = false,
                    expiresAtEpochMs = System.currentTimeMillis() + 15 * 60_000L,
                    audio = audio,
                    nowPlayingLabel = answer.optString("source", "Computer").ifBlank { "Computer" },
                ),
            )
        } catch (error: Throwable) {
            failure(error.message ?: "the computer did not answer")
        }
    }

    private fun failure(message: String): PluginHostResult.Failure = DeskDirect.failure(providerId, message)

    private companion object {
        const val PIECE = 512 * 1024
        const val OPEN_MS = 180_000L
        const val READ_MS = 45_000L
    }
}
