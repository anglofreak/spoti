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

package com.music.spotui.podcast.watch

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.DefaultDashChunkSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyEpisodeVideo
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.cache.ThermalGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.net.DataMode
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodeVideos
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.npv.EpisodeParsers
import com.music.spotui.podcast.npv.Transcript
import com.music.spotui.power.PowerMode
import com.music.spotui.ui.components.visibleDelay
import com.music.spotui.vibes.Vibes
import com.music.spotui.video.VideoBandwidth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The preview in a list of episodes: the card in view shows the episode's video without sound and the words that
 * are spoken, beside the player, which keeps its song and its place. With the sound turned on, music that plays is
 * paused and goes on when the sound is turned off or the page is left. There is one player for all cards, and it
 * exists only while a card uses it. Main thread.
 */
@Stable
@OptIn(UnstableApi::class)
internal class EpisodePreview(context: Context, private val scope: CoroutineScope) {
    /**
     * A moment of an episode that runs over and over, and [sound], a file with its sound for an episode without a
     * video. When [video] names a short video of its own, that one runs instead.
     */
    class Clip(val startMs: Long, val endMs: Long, val sound: String, val video: String)

    private val app = context.applicationContext

    /** The id of the episode whose card is in view, or null. */
    var active by mutableStateOf<String?>(null)
        private set

    /** Whether the picture of the active card is drawn. */
    var seen by mutableStateOf(false)
        private set

    /** The width of the picture divided by its height. */
    var aspect by mutableFloatStateOf(16f / 9f)
        private set

    /** Whether the previews are heard. It holds for the next cards, too. */
    var loud by mutableStateOf(false)
        private set

    /** What is spoken now in the active card, or null. */
    var caption by mutableStateOf<CaptionLine?>(null)
        private set

    /** The place of the active card in its episode, in whole seconds. */
    var second by mutableLongStateOf(0L)
        private set

    private var episode: EpisodeInfo? = null
    private var clip: Clip? = null
    private var startMs = 0L
    private var view: TextureView? = null
    private var player: ExoPlayer? = null
    private var job: Job? = null
    private var pausedMusic = false

    /** The card's clip is an excerpt, whose time is not that of the episode. */
    private var excerpt = false

    /** When the words of an episode without a picture began to pass, or 0. */
    private var silentSince = 0L

    /** Whether the player was made to play by this card. */
    private var begun = false

    /** Makes [next] the card in view, whose episode was heard up to [heardMs]; null when there is none. With a [clip] only that moment runs. */
    fun show(next: EpisodeInfo?, heardMs: Long = 0L, clip: Clip? = null) {
        if (next?.id == active) return
        end()
        active = next?.id
        episode = next
        this.clip = clip
        startMs = clip?.startMs ?: heardMs
        second = startMs / 1000
        if (next == null) return
        // A page of moments was opened to watch them, so they need not ask whether they may run.
        val asked = loud || clip != null
        if (asked || (next.playable && startsAlone())) start(if (asked) 0L else SETTLE_MS)
    }

    /** Whether the phone may play a preview nobody asked for: not while it saves power or data, and not when it is warm. */
    private fun startsAlone(): Boolean =
        !Vibes.reducedMotion(app) && !DataMode.saverNow(app) && PowerMode.heatFloor(app) == ThermalGuard.NONE

    /** Turns the sound of the previews on or off; [on] is the episode whose card was tapped. */
    fun toggleSound(on: EpisodeInfo, heardMs: Long, clip: Clip? = null) {
        val same = on.id == active
        if (same && loud) return hush()
        loud = true
        if (SongPlayer.playsOrWaits()) {
            SongPlayer.pause()
            pausedMusic = true
        }
        if (!same) return show(on, heardMs, clip)
        val running = player
        // The words of a card without a picture passed in silence; its excerpt begins now.
        if (running == null || (!on.video && clip == null)) start(0L) else sound(running)
    }

    /** Turns the sound off. Music that was paused for it goes on unless [goOn] is false, as when another song was started. */
    fun hush(goOn: Boolean = true) {
        if (!loud) return
        loud = false
        player?.let { if (excerpt && clip == null) letGo() else sound(it) }
        if (pausedMusic && goOn) SongPlayer.play()
        pausedMusic = false
    }

    /** Ends everything, as when the page or the app is left. */
    fun rest() {
        hush()
        end()
        active = null
        episode = null
    }

    /** Where the active card is in its episode when its picture ran, for a start of the episode from there; else null. */
    fun placeMs(): Long? = if (seen || excerpt) at() else null

    /** How much of the active card's moment has run, from 0 to 1. */
    fun through(): Float {
        val clip = clip ?: return 0f
        if (clip.video.isNotEmpty()) return player?.takeIf { it.duration > 0 }?.let { it.currentPosition.toFloat() / it.duration } ?: 0f
        val at = at() ?: return 0f
        return ((at - clip.startMs).toFloat() / (clip.endMs - clip.startMs)).coerceIn(0f, 1f)
    }

    /** Where the player is in the episode, or null when its excerpt does not say where it was taken from. */
    private fun at(): Long? {
        val position = player?.currentPosition ?: return null
        return if (excerpt) clip?.takeIf { it.video.isEmpty() }?.let { it.startMs + position } else position
    }

    /** The active card shows the picture on [target]. */
    fun draw(target: TextureView) {
        view = target
        player?.setVideoTextureView(target)
    }

    fun leave(target: TextureView) {
        player?.clearVideoTextureView(target)
        if (view === target) view = null
    }

    private fun end() {
        job?.cancel()
        job = null
        letGo()
        caption = null
        silentSince = 0L
        begun = false
    }

    private fun letGo() {
        seen = false
        excerpt = false
        player?.release()
        player = null
    }

    private fun start(afterMs: Long) {
        val shown = episode ?: return
        job?.cancel()
        letGo()
        job = scope.launch {
            coroutineScope {
                val words = async { transcript(shown.id) }
                val source = async { source(shown) }
                delay(afterMs)
                val ready = source.await()
                if (ready != null) play(ready) else if (shown.playable) silentSince = SystemClock.elapsedRealtime()
                var transcript: Transcript? = null
                launch { transcript = words.await() }
                follow { transcript }
            }
        }
    }

    /** What the card of [shown] plays: its video, or with the sound on an excerpt of an episode without one. */
    private suspend fun source(shown: EpisodeInfo): MediaSource? {
        clip?.video?.ifEmpty { null }?.let { name ->
            excerpt = true
            return withContext(Dispatchers.IO) { Spotify.episodeVideo(name).getOrNull() }?.let(::pictures)
        }
        val video = if (shown.video) EpisodeVideos.find(app, shown.id) else null
        if (video != null) return pictures(video)
        if (!loud && clip == null) return null
        val address = clip?.sound?.ifEmpty { null } ?: withContext(Dispatchers.IO) { Podcasts.details(shown.id).getOrNull()?.previewUrl?.ifBlank { null } ?: Podcasts.audioUrl(app, shown.id)?.first }
        excerpt = address != null
        return address?.let { ProgressiveMediaSource.Factory(calls()).createMediaSource(MediaItem.fromUri(it)) }
    }

    private fun pictures(video: SpotifyEpisodeVideo): MediaSource? {
        val sizes = EpisodeManifest.sizes(video, if (BackgroundBudget.unmetered(app)) HEIGHT else METERED_HEIGHT)
        val manifest = EpisodeManifest.of(video, sizes, sound = true) ?: return null
        return DashMediaSource.Factory(DefaultDashChunkSource.Factory(calls()), null).createMediaSource(manifest)
    }

    private fun calls() = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)

    private suspend fun transcript(id: String): Transcript? = withContext(Dispatchers.IO) {
        val clip = clip ?: return@withContext EpisodeParsers.transcript(Spotify.episodeTranscript(id).getOrNull())
        if (clip.video.isNotEmpty()) null else EpisodeParsers.words(Spotify.episodeWords(id, clip.startMs, clip.endMs).getOrNull())
    }

    private fun play(source: MediaSource) {
        val made = build()
        player = made
        sound(made)
        view?.let(made::setVideoTextureView)
        made.setMediaSource(source, if (excerpt) 0L else startMs)
        if (excerpt && clip != null) made.repeatMode = Player.REPEAT_MODE_ONE
        made.playWhenReady = true
        made.prepare()
        begun = true
    }

    /** Has [player] sound or not. The sound of a silent preview is not even loaded, except where there is nothing else to play. */
    private fun sound(player: ExoPlayer) {
        player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), loud)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !loud && !excerpt).build()
        player.volume = if (loud) 1f else 0f
    }

    private fun build(): ExoPlayer {
        val built = ExoPlayer.Builder(app)
            .setLoadControl(
                DefaultLoadControl.Builder().setBufferDurationsMs(LOAD_MS, LOAD_MS, START_MS, AGAIN_MS).setPrioritizeTimeOverSizeThresholds(true).build(),
            )
            .setBandwidthMeter(VideoBandwidth.meter(app))
            .setHandleAudioBecomingNoisy(true)
            .build()
        built.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (player === built) seen = true
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (player === built && size.width > 0 && size.height > 0) aspect = size.width * size.pixelWidthHeightRatio / size.height
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // Another app took the sound, or the headphones were pulled out.
                if (!playWhenReady && loud && player === built && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                    hush(goOn = false)
                    if (player === built) built.playWhenReady = true
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && player === built) hush()
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "preview of ${episode?.id} failed: ${error.errorCodeName}")
                if (player === built) letGo()
            }
        })
        return built
    }

    /** Follows the place in the episode with the words and the clock of the card. */
    private suspend fun follow(words: () -> Transcript?) {
        while (true) {
            val at = when {
                player != null -> at()
                silentSince > 0L -> startMs + SystemClock.elapsedRealtime() - silentSince
                else -> null
            }
            if (at != null && begun) second = at / 1000
            clip?.let { if (at != null && !excerpt && at >= it.endMs) player?.seekTo(it.startMs) }
            // A picture that is still being loaded has no words yet.
            caption = if (at == null || (begun && !seen && !excerpt)) null else words()?.captionAt(at)
            visibleDelay(STEP_MS)
        }
    }

    private companion object {
        const val TAG = "SpotishitVideo"

        /** How long a card is in view before its picture moves. */
        const val SETTLE_MS = 900L
        const val STEP_MS = 80L

        const val HEIGHT = 720
        const val METERED_HEIGHT = 320

        const val LOAD_MS = 12_000
        const val START_MS = 500
        const val AGAIN_MS = 1_500
    }
}
