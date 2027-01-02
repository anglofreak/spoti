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

package com.music.spotui.podcast

import java.io.File
import java.io.RandomAccessFile

/**
 * Writes an MP3 file without some of its frames, for a downloaded episode whose host joined other
 * recordings into it. Nothing is encoded again: the frames that stay are copied as they are, so the
 * episode's own frames follow each other as in the file that its publisher made.
 *
 * A Xing or Info header names the number of frames and bytes and holds a table for seeking; all three
 * are made for the shorter file. A file with a VBRI header is left alone.
 */
internal object Mp3Cut {
    /**
     * Writes [source] without the frames in [parts] to [target]. [frames] was read from [source]. Returns whether
     * [target] is complete and holds exactly the other frames; it is deleted otherwise.
     */
    fun write(source: File, frames: Mp3FrameHashes, parts: List<IntRange>, target: File): Boolean {
        val cuts = parts.filter { !it.isEmpty() }.sortedBy { it.first }
        if (cuts.isEmpty() || cuts.first().first < 0 || cuts.last().last >= frames.count || frames.headerName == "VBRI") return false
        if (cuts.zipWithNext().any { (a, b) -> b.first <= a.last }) return false
        val done = runCatching {
            copy(source, frames, cuts, target)
            if (frames.headerName.isNotEmpty()) writeHeader(target, frames, cuts)
            holds(target, frames, cuts)
        }.getOrDefault(false)
        if (!done) target.delete()
        return done
    }

    /** The bytes of [parts], each up to the next frame that stays, so tags between joined files go with them. */
    private fun bytesOf(frames: Mp3FrameHashes, parts: List<IntRange>): List<LongRange> = parts.map {
        frames.offset(it.first) until if (it.last + 1 < frames.count) frames.offset(it.last + 1) else frames.endOffset
    }

    private fun copy(source: File, frames: Mp3FrameHashes, cuts: List<IntRange>, target: File) {
        RandomAccessFile(source, "r").use { input ->
            RandomAccessFile(target, "rw").use { output ->
                output.setLength(0L)
                var from = 0L
                fun keepTo(end: Long) {
                    while (from < end) {
                        val moved = input.channel.transferTo(from, end - from, output.channel)
                        check(moved > 0L) { "the file ended early" }
                        from += moved
                    }
                }
                for (cut in bytesOf(frames, cuts)) {
                    keepTo(cut.first)
                    from = cut.last + 1
                }
                keepTo(input.length())
                output.fd.sync()
            }
        }
    }

    private fun writeHeader(target: File, frames: Mp3FrameHashes, cuts: List<IntRange>) {
        val gone = bytesOf(frames, cuts)
        val left = frames.count - cuts.sumOf { it.last - it.first + 1 }
        check(left > 0)
        val start = frames.headerOffset
        val total = frames.endOffset - start - gone.sumOf { it.last - it.first + 1 }
        RandomAccessFile(target, "rw").use { file ->
            file.seek(start + frames.headerInset + 4)
            val flags = file.readInt()
            if (flags and HAS_FRAMES != 0) file.writeInt(left)
            if (flags and HAS_BYTES != 0) file.writeInt(total.toInt())
            if (flags and HAS_TABLE != 0) {
                val table = ByteArray(TABLE)
                for (percent in 0 until TABLE) {
                    // The frame that plays at this share of the shorter file, and its place there.
                    var index = (left.toLong() * percent / TABLE).toInt()
                    for (cut in cuts) if (cut.first <= index) index += cut.last - cut.first + 1
                    val place = frames.offset(index) - start - gone.filter { it.last < frames.offset(index) }.sumOf { it.last - it.first + 1 }
                    table[percent] = (place * 256 / total).coerceIn(0, 255).toByte()
                }
                file.write(table)
            }
            file.fd.sync()
        }
    }

    /** Whether [target] holds the frames of [frames] that stay, in their order, and no others. */
    private fun holds(target: File, frames: Mp3FrameHashes, cuts: List<IntRange>): Boolean {
        val written = read(target) ?: return false
        var at = 0
        var index = 0
        for (cut in cuts + listOf(frames.count until frames.count + 1)) {
            while (index < cut.first) {
                if (at >= written.count || written.hash(at) != frames.hash(index)) return false
                at++
                index++
            }
            index = cut.last + 1
        }
        return at == written.count
    }

    /** The frames of [file], or null when it is not an MP3 file. */
    fun read(file: File): Mp3FrameHashes? {
        val frames = Mp3FrameHashes()
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                frames.feed(buffer, 0, count)
                if (frames.unsupported) return null
            }
        }
        frames.finish()
        return frames.takeIf { it.count > 0 && !it.unsupported }
    }

    private const val HAS_FRAMES = 1
    private const val HAS_BYTES = 2
    private const val HAS_TABLE = 4
    private const val TABLE = 100
}
