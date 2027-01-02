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
package com.music.spotui.alarm

import android.content.Context
import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.music.spotui.audio.SoundSupply
import com.music.spotui.stream.PlaybackFfmpeg
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayList
import kotlin.math.abs

/**
 * The music of the alarm: a small player of its own on the phone's alarm volume. The app's player with
 * its queue, its sound settings and whatever device it plays on is not touched.
 *
 * Songs that cannot be played are left out. After several of them it waits a little between two tries,
 * and it goes on trying for as long as the alarm rings.
 */
@OptIn(UnstableApi::class)
internal class AlarmPlayer(context: Context, private val handler: Handler, private val onSong: () -> Unit) {
    private val meter = LevelMeter()
    private var failures = 0
    private var wanted = false

    private val player: ExoPlayer = ExoPlayer.Builder(context, renderers(context))
        .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http())))
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_ALARM).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            // The service holds the focus. Another app that takes it does not stop an alarm.
            false,
        )
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()

    private val again = Runnable {
        player.prepare()
        player.playWhenReady = wanted
    }

    init {
        SoundSupply.follow(player)
        player.volume = 0f
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Log.w(MusicAlarm.TAG, "song ${player.currentMediaItemIndex} does not play: ${error.errorCodeName}")
                failures++
                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
                handler.removeCallbacks(again)
                handler.postDelayed(again, if (failures < QUICK_TRIES && player.mediaItemCount > failures) 0L else REST)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = onSong()
        })
    }

    /** The title and the artist of the song. */
    val song: Pair<String, String>?
        get() = player.currentMediaItem?.mediaMetadata?.run { title?.toString().orEmpty() to artist?.toString().orEmpty() }?.takeIf { it.first.isNotBlank() }

    fun load(items: List<MediaItem>) {
        failures = 0
        handler.removeCallbacks(again)
        player.setMediaItems(items)
        player.prepare()
        player.playWhenReady = wanted
    }

    fun play(on: Boolean) {
        if (wanted == on) return
        wanted = on
        player.playWhenReady = on
    }

    fun volume(level: Float) {
        player.volume = level
    }

    /** Whether something that can be heard was played since the last call. */
    fun heard(): Boolean = meter.take().also { if (it) failures = 0 }

    fun release() {
        handler.removeCallbacks(again)
        player.release()
    }

    private fun http() = DefaultHttpDataSource.Factory()
        .setUserAgent("Spoti")
        // Radio stations often send on from one protocol to the other.
        .setAllowCrossProtocolRedirects(true)
        // The phone may still have to find the song with its sources before it answers.
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(45_000)

    private fun renderers(context: Context) = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatAudio: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(TeeAudioProcessor(meter))).build()

        override fun buildAudioRenderers(
            context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
            audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
        ) {
            super.buildAudioRenderers(
                context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out,
            )
            PlaybackFfmpeg.add(out, eventHandler, eventListener, audioSink)
        }
    }

    private companion object {
        const val QUICK_TRIES = 6
        const val REST = 10_000L
    }
}

/** Notes whether the samples that go to the output are loud enough to wake somebody at the volume of an alarm. */
@OptIn(UnstableApi::class)
internal class LevelMeter : TeeAudioProcessor.AudioBufferSink {
    @Volatile private var loud = false

    fun take(): Boolean = loud.also { loud = false }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = Unit

    override fun handleBuffer(buffer: ByteBuffer) {
        if (loud) return
        // The output has turned every format into 16 bits by here.
        val samples = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
        // Every eighth sample is enough to tell music from silence.
        for (at in 0 until samples.limit() step 8) {
            if (abs(samples.get(at).toInt()) > AUDIBLE) {
                loud = true
                return
            }
        }
    }

    private companion object {
        /** Three hundredths of the full level, 30 dB below the loudest: quieter music is not heard in the next room, nor by a sleeper. */
        const val AUDIBLE = 1_000
    }
}
