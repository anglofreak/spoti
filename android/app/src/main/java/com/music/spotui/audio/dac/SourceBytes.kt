/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from BitChord's BitPerfectAudioSink (Copyright (C) 2026 BitChord Project,
 * Apache License 2.0).
 */
package com.music.spotui.audio.dac

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The latest [capacity] bytes that were recorded; the oldest go first. */
internal class RecentBytes(val capacity: Int) {
    private val ring = ByteBuffer.allocateDirect(capacity)
    private var end = 0

    var size = 0
        private set

    fun clear() {
        end = 0
        size = 0
    }

    /** Records [count] bytes of [source] from [from] on, without moving its position. */
    fun record(source: ByteBuffer, from: Int, count: Int) {
        var left = minOf(count, capacity)
        var at = from + count - left
        size = minOf(capacity, size + left)
        val view = source.duplicate()
        while (left > 0) {
            val run = minOf(left, capacity - end)
            view.limit(at + run)
            view.position(at)
            ring.position(end)
            ring.put(view)
            end = (end + run) % capacity
            at += run
            left -= run
        }
    }

    /** Appends the latest [count] bytes to [target], the oldest of them first. */
    fun copyLast(count: Int, target: ByteBuffer) {
        require(count in 0..size) { "only $size bytes recorded" }
        var at = if (count == 0) 0 else (end - count + capacity) % capacity
        var left = count
        while (left > 0) {
            val run = minOf(left, capacity - at)
            val view = ring.duplicate()
            view.limit(at + run)
            view.position(at)
            target.put(view)
            at = (at + run) % capacity
            left -= run
        }
    }
}

/**
 * Cuts the silence that lossy formats add before the first and after the last sample of a song, so that
 * songs follow each other without a gap. The last samples are held back until the next song says that
 * they are to be dropped.
 */
internal class EdgeTrim(private val frameBytes: Int, delayFrames: Int, paddingFrames: Int) {
    private var startBytes = maxOf(delayFrames, 0) * frameBytes
    private val paddingBytes = maxOf(paddingFrames, 0) * frameBytes
    private var endBytes = paddingBytes
    private var held = ByteArray(0)
    private var used = false

    /** Whether samples pass unchanged from here on. */
    val idle: Boolean get() = startBytes == 0 && endBytes == 0

    /** The frames still to be cut at the start, and those to be cut at the end. */
    val startFrames: Int get() = startBytes / frameBytes
    val endFrames: Int get() = endBytes / frameBytes
    val heldFrames: Int get() = held.size / frameBytes

    /** What was held back so far. */
    fun heldBytes(): ByteArray = held

    /** Takes all of [input] and returns what of it, and of the samples held back before, is to be played now. */
    fun take(input: ByteBuffer): ByteBuffer {
        used = true
        val cut = minOf(startBytes, input.remaining())
        startBytes -= cut
        input.position(input.position() + cut)
        val whole = held.size + input.remaining()
        val out = ByteBuffer.allocateDirect(maxOf(whole - endBytes, 0)).order(ByteOrder.nativeOrder())
        val fromHeld = minOf(held.size, out.capacity())
        out.put(held, 0, fromHeld)
        val rest = ByteArray(whole - out.capacity())
        val stays = held.size - fromHeld
        held.copyInto(rest, 0, fromHeld, held.size)
        val limit = input.limit()
        input.limit(input.position() + out.remaining())
        out.put(input)
        input.limit(limit)
        input.get(rest, stays, input.remaining())
        held = rest
        out.flip()
        return out
    }

    /** Drops what is held back, because the song ended, and returns how many frames these were. */
    fun drop(): Int = heldFrames.also {
        held = ByteArray(0)
        endBytes = 0
    }

    /** After a jump, the start is not cut again, unless nothing was played since the song was set up. */
    fun flush() {
        held = ByteArray(0)
        endBytes = paddingBytes
        if (used) startBytes = 0
    }
}
