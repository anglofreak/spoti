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
 * Adapted from BitChord's BitPerfectRoutingSink (Copyright (C) 2026 BitChord Project,
 * Apache License 2.0).
 */
package com.music.spotui.audio.dac

import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.music.spotui.audio.OtherSound
import com.music.spotui.audio.OutputDelay
import java.nio.ByteBuffer

/**
 * The audio output of a player: [delegate], which plays through Android with the app's sound settings, or
 * [dac], which plays the song unchanged. The choice is made for every song and again when a DAC, a setting
 * or an effect changes. With no DAC in use this class only passes every call on.
 *
 * Between songs, what the one output holds is heard before the other starts. Within a song, the rest that
 * the DAC had not played goes on through Android from the same sample. When the DAC fails, the song goes on
 * the same way.
 */
class OutputSink internal constructor(
    /** Media3's own output. The Direct source reads its audio track. */
    @JvmField val delegate: AudioSink,
    private val dac: DacSink,
    private val outputs: DacOutputs,
    private val delay: OutputDelay = OutputDelay(),
    /** Whether the song has an effect of its own or is sung to, which only [delegate] can play. */
    private val needsEffects: () -> Boolean = { false },
) : ForwardingAudioSink(delegate) {
    private class Setup(val format: Format, val bufferSize: Int, val channels: IntArray?)

    private enum class Way { ANDROID, DAC }

    private var setup: Setup? = null
    private var way = Way.ANDROID

    /** The output that still plays the end of the song before; nothing is written until it is done. */
    private var leaving: Way? = null

    /** What the DAC had not played of the song when it left it; it goes to [delegate] first. */
    private var rest: DacSink.Rest? = null

    /** It is the end of the song before [setup]. */
    private var isRestBefore = false

    /** How many frames of the song's start an encoder added that are not cut yet, and whether it was begun. */
    private var startFrames = 0
    private var isBegun = false

    /** The buffer the DAC had taken a part of then, and the time its other part starts at. */
    private var partBuffer: ByteBuffer? = null
    private var partUs = 0L

    /** The last buffer was not taken completely; the renderer brings it again. */
    private var current: ByteBuffer? = null

    /** It was refused because the DAC is not back with Android yet. */
    private var waitsForDac = false
    private var playing = false
    private var volume = 1f

    /** The part of the volume that the listener lets the device in use have (see `DeviceLevel`); 1 is all of it. */
    @Volatile
    private var limit = 1f

    /** The volume that [delegate] has. */
    private var given = 1f

    /** What [play] turned down before the main thread could look; 1 otherwise. Belongs to the playback thread. */
    private var beginning = 1f
    private val later = onPlaybackThread()

    // What the choice was made with.
    private var changes = outputs.changes()
    private var effects = false

    override fun setListener(listener: AudioSink.Listener) {
        dac.listener = listener
        super.setListener(listener)
    }

    override fun supportsFormat(format: Format): Boolean = goesToDac(format) || super.supportsFormat(format)

    /** What tells a decoder that it may give 24-bit sound, which decoders write as floating-point samples. */
    override fun getFormatSupport(format: Format): Int =
        if (goesToDac(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else super.getFormatSupport(format)

    private fun goesToDac(format: Format): Boolean = !needsAndroid() && dac.accepts(format)

    private fun needsAndroid(): Boolean = needsEffects() || super.getPlaybackParameters() != PlaybackParameters.DEFAULT

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        val next = Setup(inputFormat, specifiedBufferSize, outputChannels)
        setup = next
        later.bind()
        if (given != allowed()) giveVolume()
        startFrames = inputFormat.encoderDelay
        isBegun = false
        delay.configured(inputFormat)
        look()
        val wanted = choose(next)
        if (wanted == Way.DAC) {
            dac.configure(inputFormat)
        } else {
            if (!effects) outputs.passedOver(inputFormat.sampleRate)
            // The parts that listen to the sound belong to both outputs, so the first has to be done with them.
            if (way == Way.ANDROID && leaving == null) super.configure(inputFormat, specifiedBufferSize, outputChannels)
        }
        turnTo(wanted)
    }

    private fun choose(next: Setup): Way {
        val remaps = next.channels?.withIndex()?.any { (to, from) -> to != from } == true
        return if (!remaps && !effects && dac.accepts(next.format)) Way.DAC else Way.ANDROID
    }

    /** Takes note of what the choice depends on; true when it changed. */
    private fun look(): Boolean {
        val changesNow = outputs.changes()
        val effectsNow = needsAndroid()
        if (changesNow == changes && effectsNow == effects) return false
        changes = changesNow
        effects = effectsNow
        return true
    }

    private fun turnTo(wanted: Way) {
        if (wanted == way) return
        val before = way
        way = wanted
        if (leaving == null) leaving = before
        // At once when nothing is left to hear, and otherwise with the next sound.
        if (!isHeard()) finishLeaving()
    }

    /** Lets the output before finish; true once the present one can be used. */
    private fun finishLeaving(): Boolean {
        val before = leaving ?: return true
        if (before == Way.ANDROID) {
            delegate.playToEndOfStream()
            if (!delegate.isEnded()) return false
            delegate.reset()
        } else {
            try {
                dac.end()
                if (!dac.isEnded()) return false
                dac.close()
            } catch (error: DacException) {
                Log.w(TAG, "a song ends through Android: ${error.message}")
                val left = dac.takeRest(failed = true)
                dac.close()
                if (left != null && left.sound.hasRemaining()) {
                    leaving = null
                    way = Way.ANDROID
                    playRest(left, isBefore = true)
                    return true
                }
            }
        }
        leaving = null
        settle()
        return true
    }

    /** Sets the chosen output up after the other one is done. */
    private fun settle() {
        val now = setup ?: return
        if (way == Way.DAC) {
            dac.configure(now.format)
            return
        }
        super.configure(now.format, now.bufferSize, now.channels)
        if (playing) super.play()
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean = try {
        play(buffer, presentationTimeUs, encodedAccessUnitCount)
    } catch (error: AudioSink.ConfigurationException) {
        throw AudioSink.InitializationException(error.message ?: "output refused", AudioTrack.STATE_UNINITIALIZED, error.format, false, error)
    }

    private fun play(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        // Android's output takes the rest of a buffer before anything else.
        if (playing && (way == Way.DAC || current == null) && look()) chooseAgain()
        if (!finishLeaving()) return false
        current = buffer
        val taken = if (way == Way.DAC) {
            try {
                dac.handleBuffer(buffer, presentationTimeUs)
            } catch (error: DacException) {
                Log.w(TAG, "the song goes on through Android: ${error.message}")
                leaveDac(failed = true)
                toAndroid(buffer, presentationTimeUs, encodedAccessUnitCount)
            }
        } else {
            toAndroid(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        if (taken) {
            current = null
            partBuffer = null
            delay.written(presentationTimeUs)
        }
        return taken
    }

    private fun toAndroid(buffer: ByteBuffer, timeUs: Long, accessUnits: Int): Boolean {
        if (!writeRest()) return false
        val before = buffer.remaining()
        return super.handleBuffer(buffer, if (buffer === partBuffer) partUs else timeUs, accessUnits).also { taken(before - buffer.remaining()) }
    }

    /** [delegate] took [bytes] of the song. */
    private fun taken(bytes: Int) {
        if (bytes == 0) return
        isBegun = true
        if (startFrames == 0) return
        val now = setup?.format ?: return
        startFrames = maxOf(0, startFrames - bytes / maxOf(1, DacPcm.bytesPerSample(now.pcmEncoding) * now.channelCount))
    }

    /** Gives [delegate] what the DAC had not played; true once nothing of it is left and it takes more. */
    private fun writeRest(): Boolean {
        // A muted player must not take the DAC away from the one that is heard.
        waitsForDac = playing && volume > 0f && outputs.ordinaryOutputWaits(dac.demand)
        if (waitsForDac) return false
        val left = rest ?: return true
        if (left.sound.hasRemaining()) {
            val before = left.sound.remaining()
            val done = super.handleBuffer(left.sound, left.startUs, 1)
            if (!isRestBefore) taken(before - left.sound.remaining())
            if (!done) return false
        }
        rest = null
        if (isRestBefore) setup?.let { super.configure(it.format, it.bufferSize, it.channels) }
        return true
    }

    /** The song that plays goes to the other output, or stays with the one it has. */
    private fun chooseAgain() {
        val now = setup ?: return
        val wanted = choose(now)
        when {
            wanted == way -> if (way == Way.DAC) dac.reconsider()
            wanted == Way.ANDROID -> if (leaving == null) leaveDac(failed = false) else turnTo(wanted)
            else -> {
                val format = now.format.buildUpon().setEncoderDelay(startFrames).build()
                setup = Setup(format, now.bufferSize, now.channels)
                dac.configure(format)
                turnTo(wanted)
            }
        }
    }

    /** Goes on through Android in the middle of a song. */
    private fun leaveDac(failed: Boolean) {
        val left = dac.takeRest(failed)
        way = Way.ANDROID
        if (left == null) return settle()
        if (!left.isSongBefore) {
            startFrames = left.format.encoderDelay
            isBegun = left.startUs != C.TIME_UNSET
            if (current != null && isBegun) {
                partBuffer = current
                partUs = left.endUs
            }
        }
        playRest(left, left.isSongBefore)
    }

    /** Has [delegate] play what the DAC had left; the next sound goes to it after that. */
    private fun playRest(left: DacSink.Rest, isBefore: Boolean) {
        rest = left
        isRestBefore = isBefore
        super.configure(left.format, 0, null)
        if (playing) super.play()
    }

    override fun playToEndOfStream() {
        delay.ended(getCurrentPositionUs(false))
        try {
            if (!finishLeaving()) return
            if (way == Way.DAC) {
                try {
                    dac.end()
                    return
                } catch (error: DacException) {
                    leaveDac(failed = true)
                }
            }
            if (writeRest()) super.playToEndOfStream()
        } catch (error: AudioSink.ConfigurationException) {
            throw AudioSink.WriteException(AudioTrack.ERROR_DEAD_OBJECT, error.format, true)
        } catch (error: AudioSink.InitializationException) {
            throw AudioSink.WriteException(AudioTrack.ERROR_DEAD_OBJECT, error.format, true)
        }
    }

    override fun isEnded(): Boolean {
        if (leaving != null || rest != null) return false
        if (way == Way.ANDROID) return super.isEnded()
        return try {
            dac.isEnded()
        } catch (error: DacException) {
            runCatching { leaveDac(failed = true) }
            false
        }
    }

    /**
     * Whether playback can start or go on. A DAC is opened when the player starts, and a player starts only
     * when this is true, so a buffer that waits for an output counts.
     */
    override fun hasPendingData(): Boolean = current != null && (way == Way.DAC || waitsForDac) || isHeard()

    /** Whether something is left to hear of what was written. */
    private fun isHeard(): Boolean =
        rest != null || if ((leaving ?: way) == Way.DAC) dac.hasPendingData() else super.hasPendingData()

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = if ((leaving ?: way) == Way.DAC) dac.positionUs() else super.getCurrentPositionUs(sourceEnded)
        if (playing) delay.reads.read(position)
        delay.heard(position)
        return position
    }

    override fun play() {
        playing = true
        later.bind()
        begin(OtherSound.beginning())
        OtherSound.plays(this, true)
        dac.play()
        if ((leaving ?: way) == Way.ANDROID) super.play()
    }

    override fun pause() {
        playing = false
        OtherSound.plays(this, false)
        delay.reads.stopped()
        dac.pause()
        super.pause()
    }

    override fun handleDiscontinuity() = if (way == Way.DAC) dac.handleDiscontinuity() else super.handleDiscontinuity()

    override fun flush() {
        delay.flushed()
        current = null
        partBuffer = null
        var isOldFormat = rest != null && isRestBefore
        rest = null
        if (leaving != null) {
            // Its song is over with the jump.
            if (leaving == Way.ANDROID) delegate.reset() else dac.close()
            leaving = null
            isOldFormat = true
        }
        if (isOldFormat) runCatching { settle() }.onFailure { Log.w(TAG, "output not set up", it) }
        if (way == Way.DAC) dac.flush() else super.flush()
        // After a jump the start is not cut again.
        if (isBegun) startFrames = 0
    }

    override fun reset() {
        delay.flushed()
        playing = false
        OtherSound.plays(this, false)
        setup = null
        current = null
        partBuffer = null
        rest = null
        leaving = null
        way = Way.ANDROID
        dac.close()
        super.reset()
    }

    override fun release() {
        OtherSound.plays(this, false)
        dac.close()
        super.release()
    }

    override fun setVolume(volume: Float) {
        this.volume = volume
        dac.setVolume(volume)
        giveVolume()
    }

    /** Keeps what Android plays below [factor] of the volume. The DAC gets the songs unchanged. Any thread. */
    fun limit(factor: Float) {
        if (limit == factor) return
        limit = factor
        // Before the first song there is nothing to turn down, and no thread to do it on.
        later.post(0) { if (given != allowed()) giveVolume() }
    }

    /** The volume that [play] began with is no longer needed: [limit] holds the right one. Any thread. */
    fun followed() {
        later.post(0) { begin(1f) }
    }

    private fun begin(share: Float) {
        if (beginning == share) return
        beginning = share
        giveVolume()
    }

    private fun allowed(): Float = volume * minOf(limit, beginning)

    private fun giveVolume() {
        given = allowed()
        super.setVolume(OtherSound.audible(given))
    }

    override fun getAudioTrackBufferSizeUs(): Long = if (way == Way.DAC) dac.bufferUs() else super.getAudioTrackBufferSizeUs()

    companion object {
        private const val TAG = "SpotishitDac"

        internal fun onPlaybackThread(): DacSink.Later = object : DacSink.Later {
            @Volatile
            private var handler: Handler? = null

            override fun bind() {
                if (handler == null) handler = Looper.myLooper()?.let(::Handler)
            }

            override fun post(delayMs: Long, task: () -> Unit): () -> Unit {
                val target = handler ?: return {}
                val run = Runnable(task)
                target.postDelayed(run, delayMs)
                return { target.removeCallbacks(run) }
            }
        }
    }
}
