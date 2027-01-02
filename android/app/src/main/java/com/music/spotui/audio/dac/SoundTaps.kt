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
package com.music.spotui.audio.dac

import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer

/**
 * The parts of a player's sound chain that only listen: the copy for the song cache and the measuring for
 * moving bars and backgrounds. Sound on its way to a DAC does not go through the chain, so these parts
 * are given it here. [repeated] is called when some of it will reach them a second time.
 */
internal class SoundTaps(private val processors: List<AudioProcessor>, private val repeated: () -> Unit = {}) {
    fun configure(rate: Int, channels: Int, encoding: Int) = processors.forEach { tap ->
        // One that does not take the format is not active.
        runCatching { tap.configure(AudioProcessor.AudioFormat(rate, channels, encoding)) }
        tap.flush(AudioProcessor.StreamMetadata.DEFAULT)
    }

    /** Gives [count] bytes of [source] from [from] on to every part, without moving its position. */
    fun feed(source: ByteBuffer, from: Int, count: Int) = processors.forEach { tap ->
        if (!tap.isActive) return@forEach
        val view = source.duplicate().order(source.order())
        view.limit(from + count)
        view.position(from)
        tap.queueInput(view)
        // Their result is the same sound, which goes to the DAC from [source].
        tap.output
    }

    fun flush() = processors.forEach { it.flush(AudioProcessor.StreamMetadata.DEFAULT) }

    fun reset() = processors.forEach { it.reset() }

    fun repeats() = repeated()
}
