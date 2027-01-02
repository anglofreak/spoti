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

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Moves the MP4 `moov` atom ahead of `mdat` (fast-start layout) and shifts every `stco`/`co64`
 * chunk offset by `moov`'s size so messaging apps and players can start reading immediately.
 *
 * If the file already has `moov` before `mdat` or uses an unexpected layout, [moveMoovToFront]
 * returns false and leaves [output] untouched so the caller can keep the original file.
 */
internal object Mp4FastStart {
    private const val ATOM_FTYP = 0x66747970
    private const val ATOM_MOOV = 0x6D6F6F76
    private const val ATOM_MDAT = 0x6D646174
    private const val ATOM_TRAK = 0x7472616B
    private const val ATOM_MDIA = 0x6D646961
    private const val ATOM_MINF = 0x6D696E66
    private const val ATOM_STBL = 0x7374626C
    private const val ATOM_STCO = 0x7374636F
    private const val ATOM_CO64 = 0x636F3634

    private data class Atom(val type: Int, val offset: Long, val size: Long)

    fun moveMoovToFront(input: File, output: File): Boolean = runCatching {
        val length = input.length()
        if (length < 16L) return false
        val atoms = ArrayList<Atom>()
        RandomAccessFile(input, "r").use { raf ->
            var pos = 0L
            val header = ByteArray(16)
            while (pos + 8L <= length) {
                raf.seek(pos)
                if (raf.read(header, 0, 8) != 8) return false
                val bb = ByteBuffer.wrap(header, 0, 8).order(ByteOrder.BIG_ENDIAN)
                val rawSize = bb.int.toLong() and 0xFFFFFFFFL
                val type = bb.int
                val size = when (rawSize) {
                    0L -> length - pos
                    1L -> {
                        if (pos + 16L > length || raf.read(header, 8, 8) != 8) return false
                        ByteBuffer.wrap(header, 8, 8).order(ByteOrder.BIG_ENDIAN).long
                    }
                    else -> rawSize
                }
                if (size < 8L || pos + size > length) return false
                atoms += Atom(type, pos, size)
                pos += size
            }
            if (pos != length) return false

            val moovIdx = atoms.indexOfFirst { it.type == ATOM_MOOV }
            val mdatIdx = atoms.indexOfFirst { it.type == ATOM_MDAT }
            if (moovIdx < 0 || mdatIdx < 0 || moovIdx < mdatIdx) return false
            val moovAtom = atoms[moovIdx]
            if (moovAtom.size > 16L * 1024L * 1024L) return false

            val moovBytes = ByteArray(moovAtom.size.toInt())
            raf.seek(moovAtom.offset)
            raf.readFully(moovBytes)

            val delta = moovAtom.size
            if (!shiftChunkOffsets(moovBytes, 0, moovBytes.size, delta)) return false

            // Write ftyp (and any atoms before mdat except moov), then moov, then remaining atoms.
            val before = atoms.filterIndexed { i, atom -> i < mdatIdx && atom.type != ATOM_MOOV }
            val after = atoms.filterIndexed { i, atom -> i >= mdatIdx && atom.type != ATOM_MOOV }
            val buf = ByteArray(64 * 1024)
            FileOutputStream(output).use { out ->
                for (atom in before) copyAtom(raf, atom, out, buf)
                out.write(moovBytes)
                for (atom in after) copyAtom(raf, atom, out, buf)
            }
            true
        }
    }.getOrDefault(false)

    private fun copyAtom(raf: RandomAccessFile, atom: Atom, out: FileOutputStream, buf: ByteArray) {
        raf.seek(atom.offset)
        var remaining = atom.size
        while (remaining > 0L) {
            val read = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (read <= 0) error("Unexpected EOF")
            out.write(buf, 0, read)
            remaining -= read
        }
    }

    private fun shiftChunkOffsets(data: ByteArray, start: Int, end: Int, delta: Long): Boolean {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        var pos = start
        while (pos + 8 <= end) {
            val rawSize = bb.getInt(pos).toLong() and 0xFFFFFFFFL
            val type = bb.getInt(pos + 4)
            val headerLen: Int
            val size: Long
            if (rawSize == 1L) {
                if (pos + 16 > end) return false
                size = bb.getLong(pos + 8)
                headerLen = 16
            } else {
                size = if (rawSize == 0L) (end - pos).toLong() else rawSize
                headerLen = 8
            }
            if (size < headerLen || pos + size > end) return false
            val atomEnd = (pos + size).toInt()
            val bodyStart = pos + headerLen
            when (type) {
                ATOM_MOOV, ATOM_TRAK, ATOM_MDIA, ATOM_MINF, ATOM_STBL -> {
                    if (!shiftChunkOffsets(data, bodyStart, atomEnd, delta)) return false
                }
                ATOM_STCO -> {
                    if (bodyStart + 8 > atomEnd) return false
                    val count = bb.getInt(bodyStart + 4)
                    if (count < 0 || bodyStart + 8L + count.toLong() * 4L > atomEnd) return false
                    for (i in 0 until count) {
                        val entryPos = bodyStart + 8 + i * 4
                        val oldVal = bb.getInt(entryPos).toLong() and 0xFFFFFFFFL
                        val newVal = oldVal + delta
                        if (newVal > 0xFFFFFFFFL) return false
                        bb.putInt(entryPos, newVal.toInt())
                    }
                }
                ATOM_CO64 -> {
                    if (bodyStart + 8 > atomEnd) return false
                    val count = bb.getInt(bodyStart + 4)
                    if (count < 0 || bodyStart + 8L + count.toLong() * 8L > atomEnd) return false
                    for (i in 0 until count) {
                        val entryPos = bodyStart + 8 + i * 8
                        val oldVal = bb.getLong(entryPos)
                        bb.putLong(entryPos, oldVal + delta)
                    }
                }
            }
            pos = atomEnd
        }
        return true
    }
}
