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

package com.music.spotui.audio

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.Keep
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.audio.PcmAudioUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.BooleanSupplier
import kotlin.math.min

/** How much of a song's beginning a player that waits with it keeps, which fills the time until it is started. */
private const val HEAD_MS = 750L

/** With less than this of the next song there would be a pause after all. */
private const val LEAST_MS = 200L

/** How long Media3 fades a new output in (`DefaultAudioSink.AUDIO_OUTPUT_VOLUME_RAMP_TIME_MS`). */
private const val RAMP_MS = 20L

/** How often the output is filled until the next player starts, and after how many times it rests. */
private const val WAIT_MS = 100L
private const val WAITS = 10

/** Guards all outputs: a song is written by its own player's thread, behind one that another thread writes. */
private val LOCK = Any()

/**
 * The audio outputs of one player, which the next song's player can go on with, so that its first
 * sample follows the last one of the song before.
 *
 * Every song has a player of its own, and every player opens an output. An output that is started when
 * the song before has been heard to its end needs some time until it sounds, on Bluetooth headphones up
 * to half a second, and songs that run into each other on an album are torn apart by it. The player
 * that waits with the next song has the beginning of it decoded already. When the last sample of a song
 * is written, that beginning is written behind it into the same output ([join]). The next player is
 * still started when the end has been heard, and then goes on with the output that plays its song.
 *
 * It needs decoded sound of the same kind in both songs. In all other cases, and when the listener
 * leaves a song before its end, each player keeps the output it opened.
 */
@UnstableApi
internal class SeamlessOutput {
    private var part: Part? = null
    private var follower: SeamlessOutput? = null
    private var wanted: () -> Boolean = { false }

    /** Wraps the outputs of [provider] that take decoded sound. */
    fun wrap(provider: AudioOutputProvider): AudioOutputProvider = object : ForwardingAudioOutputProvider(provider) {
        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
            val output = super.getAudioOutput(config)
            val isPlain = Util.isEncodingLinearPcm(config.encoding) && !config.isOffload && !config.isTunneling &&
                !config.usePlaybackParameters
            val made = if (isPlain) Part(output, config) else null
            synchronized(LOCK) { part = made }
            return made ?: output
        }
    }

    /** Has the song of [next] follow the one that plays here, if [wanted] says so when that one is written. */
    fun join(next: SeamlessOutput, wanted: () -> Boolean) = synchronized(LOCK) {
        follower = next
        this.wanted = wanted
    }

    /** Takes back [join], also when the next song was written already and the end of this one is not heard yet. */
    fun part() = synchronized<Unit>(LOCK) {
        follower = null
        part?.cutNext()
    }

    /** Whether the song that waits here is heard already, in the output of the one before. */
    fun isHeard(): Boolean = synchronized(LOCK) { part?.isHeard() == true }

    /** One song in an output. */
    private inner class Part(private val own: AudioOutput, private val config: AudioOutputProvider.OutputConfig) : AudioOutput {
        private val frameSize = Util.getPcmFrameSize(config.encoding, Integer.bitCount(config.channelMask))
        private val handler = Handler(checkNotNull(Looper.myLooper()))
        private val listeners = CopyOnWriteArrayList<AudioOutput.Listener>()
        private val bufferFrames = own.bufferSizeInFrames
        private val session = own.audioSessionId
        private var device: AudioDeviceInfo? = null
        private var volume = 1f

        /** The output this song is written to: [own], or the one of the song before. */
        private var out = own

        /** How many frames of [out] belong to the songs before this one, and how many bytes to this one. */
        private var base = 0L
        private var written = 0L

        /** The frame that was written last. */
        private val last = ByteArray(frameSize)

        /** The beginning of the song, kept until it plays. [out] has [sent] bytes of it, and [own] has [ownSent]. */
        private var head: ByteBuffer? = null
        private var sent = 0
        private var ownSent = 0

        /** Its player started it, has written all of it, or gave it up. */
        private var played = false
        private var stopped = false
        private var released = false
        private var toldRelease = false

        /** What comes after the last sample was decided. */
        private var ended = false

        /** The song that is written behind this one, and the one this song is written behind. */
        private var next: Part? = null
        private var before: Part? = null

        /** The end was heard, and the output belongs to [next]. */
        private var passed = false

        /** The next song is in the output but does not follow after all, so the output is stopped at the end. */
        private var cut = false

        private var waits = 0
        private var resting = false

        /** Keeps the output filled until this song's player starts, and has it rest when that does not happen. */
        private val wait = object : Runnable {
            override fun run() {
                synchronized(LOCK) {
                    if (played || released || out === own) return
                    if (++waits > WAITS) {
                        resting = true
                        out.pause()
                        return
                    }
                    runCatching { pump() }
                    handler.postDelayed(this, WAIT_MS)
                }
            }
        }

        init {
            own.addListener(object : AudioOutput.Listener {
                override fun onPositionAdvancing(playoutStartSystemTimeMs: Long) =
                    listeners.forEach { it.onPositionAdvancing(playoutStartSystemTimeMs) }

                override fun onOffloadDataRequest() = Unit
                override fun onOffloadPresentationEnded() = Unit
                override fun onUnderrun() = listeners.forEach { it.onUnderrun() }

                // That the own output was given up for the one of the song before is no news for the player.
                override fun onReleased() {
                    if (released) tellReleased()
                }
            })
        }

        /** Called by name; see `ProtectedPlatformProbe`. */
        @Keep
        fun getAudioTrack(): AudioTrack? = (out as? AudioTrackAudioOutput)?.audioTrack

        fun isHeard(): Boolean = !played && out !== own && before?.passed != false

        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            synchronized(LOCK) {
                if (!played) {
                    keep(buffer)
                    pump()
                    return !buffer.hasRemaining()
                }
                if (!pump()) return false
                val from = buffer.position()
                val isTaken = out.write(buffer, encodedAccessUnitCount, presentationTimeUs)
                count(buffer, from)
                return isTaken
            }
        }

        /** Copies as much of [buffer] as still belongs to the beginning. */
        private fun keep(buffer: ByteBuffer) {
            val kept = head ?: ByteBuffer.allocateDirect((config.sampleRate * HEAD_MS / 1_000L).toInt() * frameSize).also { head = it }
            val some = buffer.duplicate()
            some.limit(buffer.position() + min(buffer.remaining(), kept.remaining()))
            kept.put(some)
            buffer.position(some.position())
        }

        /** Writes what [out] does not have of [head] yet; true when it has all. */
        private fun pump(): Boolean {
            val kept = head ?: return true
            if (sent < kept.position()) {
                val rest = kept.duplicate()
                rest.limit(kept.position())
                rest.position(sent)
                out.write(rest, 1, 0L)
                count(rest, sent)
                sent = rest.position()
            }
            val isDone = sent == kept.position()
            if (isDone && played) head = null
            return isDone
        }

        /** Takes note of what [out] took of [buffer], which was at [from]. */
        private fun count(buffer: ByteBuffer, from: Int) {
            val to = buffer.position()
            written += to - from
            if (to - from >= frameSize) for (i in last.indices) last[i] = buffer.get(to - frameSize + i)
        }

        override fun play() {
            synchronized(LOCK) {
                if (passed) return
                val isFirst = !played
                // The listener went on to this song before the end of the other one.
                if (before?.passed == false) comeBack()
                played = true
                if (isFirst && out !== own) {
                    handler.removeCallbacks(wait)
                    own.release()
                    out.setVolume(volume)
                    if (resting) out.play()
                    listeners.forEach { it.onPositionAdvancing(System.currentTimeMillis()) }
                } else {
                    out.play()
                }
                finish()
            }
        }

        override fun pause() {
            synchronized(LOCK) {
                when {
                    passed -> Unit
                    played -> out.pause()
                    else -> own.pause()
                }
            }
        }

        override fun stop() {
            val goesOn = synchronized(LOCK) { follower } != null && runCatching(wanted).getOrDefault(false)
            synchronized(LOCK) {
                if (stopped) return
                stopped = true
                if (!goesOn) follower = null
                finish()
            }
        }

        /** After the last sample, the next song follows or the output ends. */
        private fun finish() {
            if (!stopped || !played || ended) return
            // A failed write is reported by the next one that the player makes itself.
            if (!runCatching { pump() }.getOrDefault(false)) return
            ended = true
            val following = follower?.part
            follower = null
            if (following == null || !following.follow(this)) out.stop()
        }

        /** Writes the beginning of this song behind [song], if it can be heard there. */
        private fun follow(song: Part): Boolean {
            val kept = head ?: return false
            val fits = !played && !released && out === own && device == song.device &&
                config.encoding == song.config.encoding && config.sampleRate == song.config.sampleRate &&
                config.channelMask == song.config.channelMask && config.audioAttributes == song.config.audioAttributes &&
                kept.position() >= config.sampleRate * LEAST_MS / 1_000L * frameSize
            if (!fits) return false
            ownSent = sent
            endRamp(kept, song.last)
            out = song.out
            base = song.base + song.written / frameSize
            written = 0L
            sent = 0
            before = song
            song.next = this
            if (runCatching { pump() }.isFailure) {
                comeBack()
                return false
            }
            Log.i(TAG, "the next song follows in the same output")
            return true
        }

        /** Gives this song its own output back; the one before ends without it. */
        private fun comeBack() {
            handler.removeCallbacks(wait)
            before?.let {
                it.next = null
                it.cut = true
            }
            before = null
            out = own
            base = 0L
            sent = ownSent
            written = ownSent.toLong()
            resting = false
        }

        /** The song that follows here is not the next one after all. */
        fun cutNext() {
            if (!passed) next?.comeBack()
        }

        /**
         * Takes back that Media3 fades the first [RAMP_MS] of an output in: it prevents a click after
         * silence, and behind another song it would be a hole. The first quarter of a millisecond is too
         * quiet to be restored and becomes a line from [end], the last frame of the song before.
         */
        private fun endRamp(kept: ByteBuffer, end: ByteArray) {
            val ramp = (config.sampleRate * RAMP_MS / 1_000L).toInt()
            val line = ramp / 80
            if (line == 0 || kept.position() / frameSize <= ramp) return
            val samples = Integer.bitCount(config.channelMask)
            val sampleSize = frameSize / samples
            val bytes = kept.duplicate().order(ByteOrder.nativeOrder())
            val endBytes = ByteBuffer.wrap(end).order(ByteOrder.nativeOrder())

            fun read(frame: Int, sample: Int): Long {
                bytes.position(frame * frameSize + sample * sampleSize)
                val value = PcmAudioUtil.readAs32BitIntPcm(bytes, config.encoding).toLong()
                // 16-bit samples were rounded down, and for a quiet negative one that is a long way.
                val whole = if (config.encoding == C.ENCODING_PCM_16BIT && value < 0) value + 0xFFFF else value
                return (whole * ramp / frame).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
            }

            fun write(frame: Int, sample: Int, value: Long) {
                bytes.position(frame * frameSize + sample * sampleSize)
                PcmAudioUtil.write32BitIntPcm(bytes, value.toInt(), config.encoding)
            }

            for (sample in 0 until samples) {
                for (frame in line until ramp) write(frame, sample, read(frame, sample))
                bytes.position(line * frameSize + sample * sampleSize)
                val to = PcmAudioUtil.readAs32BitIntPcm(bytes, config.encoding).toLong()
                val from = PcmAudioUtil.readAs32BitIntPcm(endBytes, config.encoding).toLong()
                for (frame in 0 until line) write(frame, sample, from + (to - from) * (frame + 1) / (line + 1))
            }
        }

        override fun getPositionUs(): Long {
            synchronized(LOCK) {
                if (!played) return 0L
                val length = Util.sampleCountToDurationUs(written / frameSize, config.sampleRate)
                if (passed) return length
                finish()
                val heard = (out.positionUs - Util.sampleCountToDurationUs(base, config.sampleRate)).coerceAtLeast(0L)
                val following = next
                if (following == null && !cut) return heard
                if (heard < length) {
                    following?.let { runCatching { it.pump() } }
                    return heard
                }
                if (following == null) {
                    out.pause()
                } else {
                    passed = true
                    following.handler.post(following.wait)
                }
                return length
            }
        }

        override fun setVolume(volume: Float) {
            synchronized(LOCK) {
                this.volume = volume
                when {
                    passed -> Unit
                    played -> out.setVolume(volume)
                    else -> own.setVolume(volume)
                }
            }
        }

        override fun release() {
            synchronized(LOCK) {
                released = true
                if (part === this) part = null
                handler.removeCallbacks(wait)
                // A song that waits behind one that is not over leaves it, and so does one behind this song.
                if (before?.passed == false) comeBack()
                cutNext()
                before?.next = null
                next?.before = null
                before = null
                next = null
                if (!passed) out.release()
                if (!played && out !== own) own.release()
                // An output that another player opened tells this one nothing.
                if (passed || out !== own) handler.post(::tellReleased)
            }
        }

        private fun tellReleased() {
            if (toldRelease) return
            toldRelease = true
            listeners.forEach { it.onReleased() }
        }

        override fun flush() = out.flush()
        override fun isOffloadedPlayback(): Boolean = false
        override fun getAudioSessionId(): Int = session
        override fun getSampleRate(): Int = config.sampleRate
        override fun getBufferSizeInFrames(): Long = bufferFrames
        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
        override fun isStalled(): Boolean = synchronized(LOCK) { played && !passed && out.isStalled }
        override fun setPlaybackParameters(playbackParams: PlaybackParameters) = Unit
        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
        override fun setOffloadEndOfStream() = Unit
        override fun setPlayerId(playerId: PlayerId) = own.setPlayerId(playerId)
        override fun attachAuxEffect(effectId: Int) = own.attachAuxEffect(effectId)
        override fun setAuxEffectSendLevel(level: Float) = own.setAuxEffectSendLevel(level)

        override fun addListener(listener: AudioOutput.Listener) {
            listeners += listener
        }

        override fun removeListener(listener: AudioOutput.Listener) {
            listeners -= listener
        }

        override fun setPreferredDevice(preferredDevice: AudioDeviceInfo?) {
            synchronized(LOCK) {
                device = preferredDevice
                if (!passed) out.setPreferredDevice(preferredDevice)
            }
        }
    }

    companion object {
        private const val TAG = "SpotishitAudio"
        private val outputs = Collections.synchronizedMap(WeakHashMap<ExoPlayer, SeamlessOutput>())

        /** Notes that [player] plays through [output]. */
        fun belongs(player: ExoPlayer, output: SeamlessOutput) {
            outputs[player] = output
        }

        /**
         * Has the song that [next] waits with begin with the sample after the last one of [playing]. Whether
         * it still is the next song is asked of [wanted] on a playback thread, when [playing] has written
         * its last sample.
         */
        @JvmStatic
        fun join(playing: ExoPlayer, next: ExoPlayer, wanted: BooleanSupplier) {
            val following = outputs[next] ?: return
            outputs[playing]?.join(following, wanted::getAsBoolean)
        }

        /** Has no song follow the one of [playing] after all. */
        fun part(playing: ExoPlayer) = outputs[playing]?.part()

        /** Whether the song of [next] is heard already, so that its player only has to be started. */
        @JvmStatic
        fun isHeard(next: ExoPlayer): Boolean = outputs[next]?.isHeard() == true
    }
}
