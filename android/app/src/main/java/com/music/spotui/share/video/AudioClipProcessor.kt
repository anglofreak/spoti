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
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import com.music.spotui.cache.CachedSong
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.di.SongPlayer
import com.music.spotui.drive.DriveStreams
import com.music.spotui.karaoke.KaraokeDecoder
import com.music.spotui.karaoke.KaraokeInput
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.stream.ClipSound
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.PluginProviderBridge
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.ProviderBridge
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext

/**
 * Pure audio slicing, fade-in/fade-out, and resampling math for lyric video soundtracks.
 */
object AudioClipMath {
    const val FADE_IN_MS = 50
    const val FADE_OUT_MS = 300
    const val TARGET_BITRATE = 192_000

    /**
     * Picks the AAC output sample rate: preserves 44.1 kHz or 48 kHz directly and resamples any
     * other input rate to 48 kHz.
     */
    fun outputSampleRate(inputRate: Int): Int = when (inputRate) {
        44_100, 48_000 -> inputRate
        else -> 48_000
    }

    /**
     * Linear fade multiplier in `[0f, 1f]` for [sampleIndex] within a clip of [totalSamples] at
     * [sampleRate] Hz, applying [fadeInMs] at the start and [fadeOutMs] at the end.
     */
    fun fadeGain(
        sampleIndex: Long,
        totalSamples: Long,
        sampleRate: Int,
        fadeInMs: Int = FADE_IN_MS,
        fadeOutMs: Int = FADE_OUT_MS,
    ): Float {
        if (totalSamples <= 0L || sampleRate <= 0) return 0f
        if (sampleIndex < 0L || sampleIndex >= totalSamples) return 0f
        val fadeInSamples = (fadeInMs.toLong() * sampleRate) / 1_000L
        val fadeOutSamples = (fadeOutMs.toLong() * sampleRate) / 1_000L
        var gain = 1f
        if (fadeInSamples > 0L && sampleIndex < fadeInSamples) {
            gain = minOf(gain, sampleIndex.toFloat() / fadeInSamples.toFloat())
        }
        val remaining = totalSamples - 1L - sampleIndex
        if (fadeOutSamples > 0L && remaining < fadeOutSamples) {
            gain = minOf(gain, remaining.toFloat() / fadeOutSamples.toFloat())
        }
        return gain.coerceIn(0f, 1f)
    }

    /** Fades the first [frames] pairs of [pcm], which stand at [index] of a clip of [total], in and out at its ends. */
    fun fade(pcm: ShortArray, frames: Int, index: Long, total: Long, sampleRate: Int) {
        for (i in 0 until frames) {
            val gain = fadeGain(index + i, total, sampleRate)
            if (gain == 1f) continue
            pcm[i * 2] = (pcm[i * 2] * gain).roundToInt().toShort()
            pcm[i * 2 + 1] = (pcm[i * 2 + 1] * gain).roundToInt().toShort()
        }
    }

    /** Resamples interleaved stereo float arrays when [inRate] differs from [outRate]. */
    fun resampleStereo(
        left: FloatArray,
        right: FloatArray,
        frames: Int,
        inRate: Int,
        outRate: Int,
    ): Triple<FloatArray, FloatArray, Int> {
        if (inRate == outRate || frames <= 1) return Triple(left, right, frames)
        val outFrames = ((frames.toLong() * outRate) / inRate).toInt().coerceAtLeast(1)
        val outL = FloatArray(outFrames)
        val outR = FloatArray(outFrames)
        val step = inRate.toDouble() / outRate.toDouble()
        for (i in 0 until outFrames) {
            val pos = i * step
            val idx = pos.toInt().coerceIn(0, frames - 1)
            val next = (idx + 1).coerceAtMost(frames - 1)
            val frac = (pos - idx).toFloat()
            outL[i] = left[idx] + (left[next] - left[idx]) * frac
            outR[i] = right[idx] + (right[next] - right[idx]) * frac
        }
        return Triple(outL, outR, outFrames)
    }
}

/** One packet of an encoder, ready for a [android.media.MediaMuxer]. */
internal class EncodedPacket(
    val data: ByteArray,
    val ptsUs: Long,
    val flags: Int,
)

/** All of the picture or the sound of a clip, encoded. */
internal class EncodedTrack(
    val format: MediaFormat,
    val packets: List<EncodedPacket>,
)

/**
 * Resolves a readable [KaraokeInput] for [song] without touching protected streams.
 *
 * Uses the active player's [KaraokeInput] when [song] is the currently playing track; otherwise
 * checks local files, downloaded copies on the phone, and cached copies in [com.music.spotui.cache.PlaybackCache].
 */
internal object ShareAudioResolver {

    /** Where the player reads [song], or null when it plays something else. Main thread, because it asks the player. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun playing(song: SongsModel?): KaraokeInput? {
        val item = SongPlayer.activeExoPlayer()?.currentMediaItem ?: return null
        return if (matchesCurrent(song, item.mediaId)) KaraokeInput.of(item) else null
    }

    /** Where [song] can be read: from what is [playing] when that is readable, else from a copy on the phone. Blocking. */
    fun resolve(context: Context, song: SongsModel?, playing: KaraokeInput?): KaraokeInput? {
        if (playing?.readable == true) return playing
        if (song == null) return null

        // Local file or content URI on the device.
        val rawUrl = song.url
        if (rawUrl.startsWith("content://", ignoreCase = true) || rawUrl.startsWith("file://", ignoreCase = true)) {
            return KaraokeInput(Uri.parse(rawUrl), null, readable = true)
        }
        if (rawUrl.startsWith("/") && File(rawUrl).isFile) {
            return KaraokeInput(Uri.fromFile(File(rawUrl)), null, readable = true)
        }

        // Downloaded copy on the phone.
        val saved = runCatching {
            savedPlaybackPath(context, song, song.url)?.let { DownloadFolder.asFile(context, it) }
        }.getOrNull()
        if (saved != null && saved.isFile && saved.length() > 0L) {
            return KaraokeInput(Uri.fromFile(saved), null, readable = true)
        }

        // Playback cache copy.
        val cached = runCatching {
            val tier = PluginRoutes.downloadTier(context)
            CachedSong.find(context, song, tier) { true }
                ?: CachedSong.find(context, song, "320") { true }
        }.getOrNull()
        if (cached != null) {
            return KaraokeInput(Uri.parse("karaoke://cache"), cached.key, readable = true)
        }
        return null
    }

    /**
     * A file of [song] for a song whose source only plays it: the copy in the listener's Google Drive, else one from their
     * other sources. Null when none of them has it. The file belongs to the caller.
     */
    suspend fun fetch(context: Context, song: SongsModel): File? {
        val job = currentCoroutineContext()[Job]
        val folder = File(context.cacheDir, "plugin-downloads")
        val drive = DriveStreams.download(context, song.spotifyTrackId, PluginContract.Quality.HIGH, folder, { job?.isActive == false }) { _, _ -> }
        drive?.stagingFile?.let { return it }
        val sources = ProviderBridge.current() as? PluginProviderBridge ?: return null
        return sources.fetchFile(context, song, PluginContract.Quality.HIGH, losslessOnly = false, accepts = { true }, alone = true) { _, _ -> }
            .getOrNull()?.stagingFile
    }

    private fun matchesCurrent(song: SongsModel?, mediaId: String): Boolean {
        if (song == null) return true
        val currentReq = SongPlayer.currentRequest
        if (currentReq != null && currentReq == song.url) return true
        if (song.spotifyTrackId.isNotBlank() && mediaId.contains(song.spotifyTrackId)) return true
        return false
    }
}

/**
 * Decodes `[startMs, endMs)` of a readable [KaraokeInput] using [KaraokeDecoder], has it sound as the listener hears the
 * song ([ClipSound]), applies the 50 ms fade-in and 300 ms fade-out, and encodes it as stereo AAC-LC at 44.1 or 48 kHz,
 * 192 kbps.
 */
internal object AudioClipEncoder {
    private const val TAG = "ShareAudioEncoder"
    private const val TIMEOUT_US = 10_000L

    /** How much of the song before the clip the effects are given, so its reverb already sounds at the start. */
    private const val LEAD_MS = 1_500L

    fun encode(
        context: Context,
        input: KaraokeInput,
        startMs: Long,
        endMs: Long,
        sound: ClipSound,
        cancelled: () -> Boolean,
    ): EncodedTrack? {
        if (!input.readable || endMs <= startMs || cancelled()) return null
        val durationMs = endMs - startMs
        var encoder: MediaCodec? = null
        return try {
            KaraokeDecoder(context, input, mayFetch = true, cancelled).use { decoder ->
                decoder.open()
                val inRate = decoder.sampleRate
                if (inRate <= 0) return null
                val outRate = AudioClipMath.outputSampleRate(inRate)
                val clipStartSample = (startMs * outRate) / 1_000L
                val clipEndSample = clipStartSample + (durationMs * outRate) / 1_000L
                val heardFrom = (clipStartSample - LEAD_MS * outRate / 1_000L).coerceAtLeast(0L)
                // A song that plays faster fills less time, and so does its clip.
                val finishedSamples = ((clipEndSample - clipStartSample) / sound.speed).toLong()
                if (finishedSamples <= 0L) return null

                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, outRate, 2).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, AudioClipMath.TARGET_BITRATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32_768)
                }
                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    start()
                }
                val enc = encoder!!
                val packets = ArrayList<EncodedPacket>()
                var outFormat: MediaFormat? = null
                val info = MediaCodec.BufferInfo()

                // AAC-LC encoders prepend ~2048 priming samples (2 AAC frames) before sample 0 emerges.
                // Flushing 2048 tail samples and shifting output PTS by -primerUs keeps A/V aligned within one frame.
                val primerSamples = 2048L
                val primerUs = (primerSamples * 1_000_000L) / outRate.toLong()
                var droppedFirstPts = -1L

                fun drain(endOfStream: Boolean) {
                    while (!cancelled()) {
                        val idx = enc.dequeueOutputBuffer(info, if (endOfStream) TIMEOUT_US else 0L)
                        when {
                            idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                                if (!endOfStream) return
                            }
                            idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                outFormat = enc.outputFormat
                            }
                            idx >= 0 -> {
                                val buf = enc.getOutputBuffer(idx)
                                val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                                if (buf != null && info.size > 0 && !isConfig) {
                                    val shiftedPts = info.presentationTimeUs - primerUs
                                    if (shiftedPts >= 0L) {
                                        if (droppedFirstPts < 0L) droppedFirstPts = shiftedPts
                                        val copy = ByteArray(info.size)
                                        buf.position(info.offset)
                                        buf.get(copy)
                                        packets += EncodedPacket(
                                            data = copy,
                                            ptsUs = shiftedPts - droppedFirstPts,
                                            flags = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv(),
                                        )
                                    }
                                }
                                val done = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                                enc.releaseOutputBuffer(idx, false)
                                if (done) return
                            }
                        }
                    }
                }

                var encodedFrames = 0L
                fun feedPcm(pcm16: ShortArray, stereoFrames: Int) {
                    var offsetFrames = 0
                    while (offsetFrames < stereoFrames && !cancelled()) {
                        val inIdx = enc.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx < 0) {
                            drain(false)
                            continue
                        }
                        val buf = enc.getInputBuffer(inIdx)!!
                        buf.clear()
                        buf.order(ByteOrder.LITTLE_ENDIAN)
                        val maxFrames = buf.capacity() / 4
                        val take = minOf(maxFrames, stereoFrames - offsetFrames)
                        val startShort = offsetFrames * 2
                        for (i in 0 until take * 2) {
                            buf.putShort(pcm16[startShort + i])
                        }
                        val ptsUs = (encodedFrames * 1_000_000L) / outRate.toLong()
                        enc.queueInputBuffer(inIdx, 0, take * 4, ptsUs, 0)
                        encodedFrames += take
                        offsetFrames += take
                        drain(false)
                    }
                }

                fun take(pcm16: ShortArray, frames: Int) {
                    val fitting = minOf(frames.toLong(), finishedSamples - encodedFrames).toInt()
                    AudioClipMath.fade(pcm16, fitting, encodedFrames, finishedSamples, outRate)
                    feedPcm(pcm16, fitting)
                }

                decoder.seek((startMs - LEAD_MS).coerceAtLeast(0L) * 1_000L)
                var clip: ClipSound.Clip? = null
                var nextExpectedSample = -1L

                while (!cancelled()) {
                    var stopLoop = false
                    val hasMore = decoder.next { rawL, rawR, rawFrames, ptsUs ->
                        if (rawFrames <= 0) return@next
                        val (l, r, frames) = AudioClipMath.resampleStereo(rawL, rawR, rawFrames, inRate, outRate)
                        // Anchor sample counter to decoded presentation time so SEEK_TO_PREVIOUS_SYNC is sample-accurate.
                        val ptsSample = (ptsUs * outRate) / 1_000_000L
                        val blockStart = if (nextExpectedSample < 0L || kotlin.math.abs(ptsSample - nextExpectedSample) > outRate / 20) {
                            ptsSample
                        } else {
                            nextExpectedSample
                        }
                        nextExpectedSample = blockStart + frames

                        val from = maxOf(blockStart, heardFrom)
                        val to = minOf(blockStart + frames, clipEndSample)
                        if (from < to) {
                            val now = clip ?: sound.begin(outRate, (clipStartSample - from).coerceAtLeast(0L).toInt()).also { clip = it }
                            now.add(l, r, (from - blockStart).toInt(), (to - from).toInt(), ::take)
                        }
                        if (blockStart + frames >= clipEndSample) stopLoop = true
                    }
                    if (!hasMore || stopLoop) break
                }
                clip?.end(::take)

                if (cancelled() || encodedFrames == 0L) return null

                // Flush 2048 silent tail frames so the last 42 ms of audio clears the AAC encoder pipeline.
                val tailSilence = ShortArray(primerSamples.toInt() * 2)
                feedPcm(tailSilence, primerSamples.toInt())

                // Signal end of stream and drain remaining AAC packets.
                while (!cancelled()) {
                    val inIdx = enc.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val ptsUs = (encodedFrames * 1_000_000L) / outRate.toLong()
                        enc.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        break
                    }
                    drain(false)
                }
                drain(true)

                val finalFormat = outFormat ?: return null
                if (packets.isEmpty() || cancelled()) null else EncodedTrack(finalFormat, packets)
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Audio clip encoding failed; continuing without sound", error)
            null
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
        }
    }
}
