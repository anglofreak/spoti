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
import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import java.nio.ByteBuffer
import java.nio.ShortBuffer
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Reads the pictures of a Canvas video as small bitmaps, for the places that show one without
 * playing it in full: the previews card of an artist and the feed's cards before their video runs.
 *
 * The video comes through the feed's disk cache, so what is read here is there when the feed plays
 * it. The decoder works as fast as it can and is let go right after the last picture asked for.
 */
@OptIn(UnstableApi::class)
internal class CanvasReader(context: Context, private val url: String) {
    private val sources = ReelAudio.cachedSources(context.applicationContext)

    /** Serves the extractor from the cache, and fills the cache with what is not in it yet. */
    private class CachedVideo(private val sources: CacheDataSource.Factory, private val address: Uri) : MediaDataSource() {
        private var source: CacheDataSource? = null
        private var at = -1L
        private var length = -1L

        private fun open(position: Long): CacheDataSource {
            source?.close()
            val opened = sources.createDataSource()
            source = opened
            val rest = opened.open(DataSpec.Builder().setUri(address).setPosition(position).build())
            if (rest != C.LENGTH_UNSET.toLong()) length = position + rest
            at = position
            return opened
        }

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (length in 0..position) return -1
            val from = source?.takeIf { at == position } ?: open(position)
            val read = from.read(buffer, offset, size)
            if (read == C.RESULT_END_OF_INPUT) return -1
            at += read
            return read
        }

        override fun getSize(): Long = length

        override fun close() {
            source?.close()
            source = null
        }
    }

    /**
     * Gives [onPicture] the pictures of the video one after the other, each as [width] x [height] pixels
     * of the RGB 565 kind, with its time in milliseconds, until it returns false or the video ends. The
     * picture is cut to that shape around its middle. Throws when the video cannot be read.
     */
    suspend fun read(width: Int, height: Int, onPicture: (pixels: ShortArray, atMs: Long) -> Boolean) {
        val video = CachedVideo(sources, Uri.parse(url))
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(video)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            val scaler = PictureScaler(width, height)
            val info = MediaCodec.BufferInfo()
            var sent = false
            var going = true
            while (going) {
                currentCoroutineContext().ensureActive()
                if (!sent) sent = feed(codec, extractor)
                val out = codec.dequeueOutputBuffer(info, WAIT_US)
                if (out < 0) continue
                if (info.size > 0) codec.getOutputImage(out)?.use { going = onPicture(scaler.scale(it), info.presentationTimeUs / 1_000L) }
                codec.releaseOutputBuffer(out, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) going = false
            }
        } finally {
            codec?.let {
                runCatching { it.stop() }
                it.release()
            }
            extractor.release()
            video.close()
        }
    }

    /** Hands the decoder the next piece of the video when it has room, and returns whether that was the last. */
    private fun feed(codec: MediaCodec, extractor: MediaExtractor): Boolean {
        val slot = codec.dequeueInputBuffer(0)
        if (slot < 0) return false
        val size = extractor.readSampleData(codec.getInputBuffer(slot)!!, 0)
        if (size < 0) {
            codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return true
        }
        codec.queueInputBuffer(slot, 0, size, extractor.sampleTime, 0)
        extractor.advance()
        return false
    }

    companion object {
        private const val TAG = "SpotishitPreview"
        private const val WAIT_US = 5_000L

        /** The size of the first picture of a video: a third of a phone's screen, which is stretched over the card. */
        private const val STILL_WIDTH = 360
        private const val STILL_HEIGHT = 696

        /** The first picture of the video at [url], or null when it cannot be read. */
        suspend fun first(context: Context, url: String): Bitmap? = try {
            var still: Bitmap? = null
            CanvasReader(context, url).read(STILL_WIDTH, STILL_HEIGHT) { pixels, _ ->
                still = Bitmap.createBitmap(STILL_WIDTH, STILL_HEIGHT, Bitmap.Config.RGB_565).apply { copyPixelsFromBuffer(ShortBuffer.wrap(pixels)) }
                false
            }
            still
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "first picture of a canvas unavailable: ${e.javaClass.simpleName}")
            null
        }
    }
}

/** Makes [width] x [height] pictures out of decoded ones, whose brightness and colours lie in separate planes. */
internal class PictureScaler(private val width: Int, private val height: Int) {
    private val pixels = ShortArray(width * height)

    /** One plane of a decoded picture: a value every [step] bytes, a line every [stride] bytes. */
    class Plane(val data: ByteBuffer, val step: Int, val stride: Int)

    /** The picture in [image], cut to this shape around its middle. The array is used again for the next one. */
    fun scale(image: Image): ShortArray {
        val crop = image.cropRect
        val (y, u, v) = image.planes.map { Plane(it.buffer, it.pixelStride, it.rowStride) }
        return scale(y, u, v, crop.left, crop.top, crop.width(), crop.height())
    }

    fun scale(y: Plane, u: Plane, v: Plane, left: Int, top: Int, fullWidth: Int, fullHeight: Int): ShortArray {
        val scale = min(fullWidth / width.toFloat(), fullHeight / height.toFloat())
        val x0 = left + (fullWidth - width * scale) / 2f
        val y0 = top + (fullHeight - height * scale) / 2f
        // Pictures of this height and more use the colours of HD television, smaller ones those before it.
        val hd = min(fullWidth, fullHeight) >= HD
        val rv = if (hd) 1.793f else 1.596f
        val gu = if (hd) 0.213f else 0.392f
        val gv = if (hd) 0.533f else 0.813f
        val bu = if (hd) 2.112f else 2.017f
        val parts = if (scale >= 3f) 3 else if (scale >= 1.5f) 2 else 1
        for (row in 0 until height) for (column in 0 until width) {
            var light = 0
            for (i in 0 until parts) {
                val line = (y0 + (row + (i + 0.5f) / parts) * scale).toInt() * y.stride
                for (j in 0 until parts) light += y.data.get(line + (x0 + (column + (j + 0.5f) / parts) * scale).toInt() * y.step).toInt() and 0xFF
            }
            val cx = (x0 + (column + 0.5f) * scale).toInt() / 2
            val cy = (y0 + (row + 0.5f) * scale).toInt() / 2
            val cu = (u.data.get(cy * u.stride + cx * u.step).toInt() and 0xFF) - 128
            val cv = (v.data.get(cy * v.stride + cx * v.step).toInt() and 0xFF) - 128
            val l = 1.164f * (light / (parts * parts).toFloat() - 16f)
            val r = (l + rv * cv).toInt().coerceIn(0, 255)
            val g = (l - gu * cu - gv * cv).toInt().coerceIn(0, 255)
            val b = (l + bu * cu).toInt().coerceIn(0, 255)
            pixels[row * width + column] = ((r shr 3 shl 11) or (g shr 2 shl 5) or (b shr 3)).toShort()
        }
        return pixels
    }

    private companion object {
        const val HD = 720
    }
}
