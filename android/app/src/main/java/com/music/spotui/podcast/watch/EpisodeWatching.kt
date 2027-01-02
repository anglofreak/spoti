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
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.spotify.models.SpotifyEpisodeVideo
import com.music.spotui.di.SongPlayer
import com.music.spotui.net.DataMode
import com.music.spotui.podcast.EpisodeVideos
import com.music.spotui.podcast.InsertedAds
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.tvsync.TvMode
import com.music.spotui.update.AppNotice
import com.music.spotui.video.MusicVideoMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whether episodes that have a video are watched or only heard. An episode that is watched plays the sound of its
 * video in the main player, so its transcript, chapters and picture share one timeline, and [MusicVideoMode] shows
 * the picture. The choice made on Now Playing holds for the next episodes as well.
 *
 * With Data saver on a metered connection, and for a downloaded episode, the video plays only when the listener asks
 * for it. State is read and changed on the main thread.
 */
object EpisodeWatching {
    private const val TAG = "SpotishitVideo"
    private const val PREFS = "spotishit_episode_video"
    private const val KEY_WATCH = "watch"
    private const val KEY_SUBTITLES = "subtitles"

    /** How long the start of an episode waits to learn of its video, and how long when the listener asked for the video. */
    private const val LOOKUP_MS = 3_000L
    private const val ASKED_LOOKUP_MS = 15_000L

    /** Episodes of which it is known whether they have a video; the oldest are forgotten beyond this. */
    private const val KEPT = 60

    private val offered = mutableStateMapOf<String, Boolean>()
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    /** The episode whose video the listener asked for, and the one whose video could not be played. */
    private var asked: String? = null
    private var failed: String? = null

    /** The episode that is being switched to its video, or null. */
    var switching by mutableStateOf<String?>(null)
        private set

    private var subtitlesOn by mutableStateOf<Boolean?>(null)

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether [episodeId] is known to have a video that can be shown here. In a Jam everybody only hears it. */
    fun offers(episodeId: String): Boolean = offered[episodeId] == true && !com.music.spotui.room.RoomUi.sessionActive

    /** Whether the listener watches episodes that have a video. On at first, as in the official app. */
    fun watches(context: Context): Boolean = prefs(context).getBoolean(KEY_WATCH, true)

    internal fun setWatches(context: Context, on: Boolean) = prefs(context).edit().putBoolean(KEY_WATCH, on).apply()

    /** Whether the words that are spoken are shown over the picture. Off at first. */
    fun subtitles(context: Context): Boolean =
        subtitlesOn ?: prefs(context).getBoolean(KEY_SUBTITLES, false).also { subtitlesOn = it }

    fun setSubtitles(context: Context, on: Boolean) {
        subtitlesOn = on
        prefs(context).edit().putBoolean(KEY_SUBTITLES, on).apply()
    }

    /** Whether this device shows the video of an episode now: a TV or a speaker that plays the sound has no part in it. */
    private fun possible(context: Context): Boolean = !TvMode.isTv(context) && !MusicVideoMode.casting() && !DataMode.offlineNow() && !com.music.spotui.room.RoomGate.suppressesPodcastVideo()

    /** Asks whether [episodeId] has a video, for the switch on Now Playing. */
    fun look(context: Context, episodeId: String) {
        if (episodeId.isBlank() || episodeId in offered || !possible(context)) return
        val app = context.applicationContext
        scope.launch { note(episodeId, EpisodeVideos.find(app, episodeId) ?: return@launch note(episodeId, null)) }
    }

    private fun note(episodeId: String, video: SpotifyEpisodeVideo?) {
        if (offered.size >= KEPT && episodeId !in offered) offered.keys.take(KEPT / 2).toList().forEach(offered::remove)
        // Without an answer from the service nothing is known yet, so a later look asks again.
        if (video != null) offered[episodeId] = true else if (EpisodeVideos.known(episodeId) == false) offered[episodeId] = false
    }

    /**
     * The video that a start of [episodeId] plays, or null when the episode is only heard. [saved] tells that the
     * episode was downloaded.
     */
    internal suspend fun forStart(context: Context, episodeId: String, saved: Boolean): SpotifyEpisodeVideo? {
        if (failed != null && failed != episodeId) failed = null
        if (failed == episodeId || !possible(context)) return null
        val wanted = asked == episodeId
        if (!watches(context) || !wanted && (saved || DataMode.savingNow(context))) return null
        val video = withTimeoutOrNull(if (wanted) ASKED_LOOKUP_MS else LOOKUP_MS) { EpisodeVideos.find(context, episodeId) }
        note(episodeId, video)
        return video?.takeIf { it.sounds.isNotEmpty() }
    }

    /** The listener chose the picture of [episodeId], which is about to play: its video is shown, also when the episode is downloaded. */
    internal fun wish(context: Context, episodeId: String) {
        setWatches(context, true)
        if (failed == episodeId) failed = null
        if (!DataMode.savingNow(context)) asked = episodeId
    }

    /** The video of [episodeId] could not be played: its sound comes from the usual source until the listener asks again. */
    internal fun failed(episodeId: String) {
        failed = episodeId
        if (asked == episodeId) asked = null
    }

    /**
     * Watches the episode that plays as [query] from the moment it has reached. Its sound goes on; when it does not
     * come from the video yet, the video's sound is blended in at the same moment.
     */
    fun watch(context: Context, query: String) {
        if (com.music.spotui.room.RoomGate.suppressesPodcastVideo()) return
        val id = EpisodeNow.episodeId(query) ?: return
        val app = context.applicationContext
        setWatches(app, true)
        failed = null
        asked = id
        if (MusicVideoMode.showEpisode(query, true) || switching == id) return
        if (MusicVideoMode.casting()) return AppNotice.show("Videos play on this phone only")
        switching = id
        scope.launch {
            try {
                val video = withTimeoutOrNull(ASKED_LOOKUP_MS) { EpisodeVideos.find(app, id) }
                if (SongPlayer.currentRequest != query) return@launch
                if (video == null) return@launch AppNotice.show("The video couldn't be loaded")
                Log.i(TAG, "switch to the video of episode $id")
                val place = InsertedAds.catalogClock()
                SongPlayer.blendRestart(app, query, toVideo = true, place)
                MusicVideoMode.episodeSounds(query)
            } finally {
                if (switching == id) switching = null
            }
        }
    }

    /** Only hears the episode that plays as [query]: the picture goes and the same sound plays on. */
    fun hear(context: Context, query: String) {
        setWatches(context, false)
        asked = null
        MusicVideoMode.showEpisode(query, false)
    }
}
