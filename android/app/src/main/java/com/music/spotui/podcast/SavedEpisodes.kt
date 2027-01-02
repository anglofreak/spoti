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

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifySavedEpisode
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.home.following.FollowingFeed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** When an episode that was heard to the end leaves "Your Episodes": [afterMs] later, or never by itself when that is null. */
internal enum class PlayedEpisodes(val label: String, val afterMs: Long?) {
    MANUALLY("Manually", null),
    FINISHED("When finished", 0L),
    DAY("After 24 hours", 24L * 60 * 60_000),
    TWO_DAYS("After 2 days", 2L * 24 * 60 * 60_000),
    WEEK("After 1 week", 7L * 24 * 60 * 60_000),
}

/**
 * The episodes in the account's "Your Episodes", as its page lists them: the one added last first. The
 * account keeps them as a playlist that has the same id for everybody. The list is asked for when the
 * page is opened and stored for the next time ([FollowingFeed.Part]); whether a single episode is in it
 * is the matter of [YourEpisodes].
 */
internal object SavedEpisodes {
    private const val TAG = "YourEpisodes"
    const val LIST_ID = "37i9dQZF1FgnTBfUlzkeKt"
    private const val PREFS = "spotishit_your_episodes"
    private const val KEY_PLAYED = "played"

    /** The rows of one request, and how many of the list are read at most. */
    private const val PAGE = 100
    private const val MOST = 1_000

    /** Whether the playlist [id], which may be a whole address, is "Your Episodes". */
    fun isList(id: String?): Boolean = id != null && id.endsWith(LIST_ID)

    val list = FollowingFeed.Part("your-episodes", FollowingFeed::episodeJson, FollowingFeed::episode, ::read)

    /** Counts the episodes added here, so that an open page asks for the list again. */
    var added by mutableIntStateOf(0)
        private set

    /** The request for a page of the list; tests replace it. */
    @Volatile
    internal var source: suspend (offset: Int) -> Result<com.metrolist.spotify.models.SpotifyPaging<SpotifySavedEpisode>> =
        { offset -> Spotify.playlistEpisodes(LIST_ID, PAGE, offset) }

    /** The request for those episodes that have a video; tests replace it. */
    @Volatile
    internal var videos: suspend (List<String>) -> Result<Set<String>> = { ids -> if (ids.isEmpty()) Result.success(emptySet()) else Spotify.episodesWithVideo(ids) }

    private suspend fun read(context: Context): List<EpisodeInfo>? {
        if (!SpotifyTokenProvider.ensureToken(context)) return null
        val rows = ArrayList<SpotifySavedEpisode>()
        var offset = 0
        do {
            val page = source(offset).onFailure { Log.w(TAG, "episodes not read: ${it.message}") }.getOrNull() ?: return null
            rows += page.items
            offset += PAGE
        } while (offset < page.total && offset < MOST)
        val saved = YourEpisodes.learn(rows.map { it.episode.id })
        val episodes = newestFirst(rows).filter { it.id in saved }
        // The list does not say which episodes can be watched.
        val videos = videos(episodes.map { it.id }).onFailure { Log.w(TAG, "videos not read: ${it.message}") }.getOrNull()
            ?: list.cached.orEmpty().filter { it.video }.mapTo(HashSet()) { it.id }
        return episodes.map { Podcasts.infoOf(context, it.copy(video = it.video || it.id in videos)) }
    }

    /** The episodes of [rows], the one added last first; rows of the same time come as the account lists them. */
    internal fun newestFirst(rows: List<SpotifySavedEpisode>): List<SpotifyEpisodeDetails> =
        rows.sortedByDescending { it.addedAt }.map { it.episode }.distinctBy { it.id }

    /** How many episodes the list holds when [episodeId] is [saved] in it or not, or null while the list is not known. */
    fun count(episodeId: String, saved: Boolean): Int? = list.cached?.let { episodes ->
        episodes.count { it.id != episodeId } + if (saved) 1 else 0
    }

    /** Follows a change made with [YourEpisodes]: an episode taken out leaves the list, and one added has it asked for again. */
    suspend fun changed(context: Context, episodeId: String, saved: Boolean) {
        list.restore(context)
        list.edit(context, outdated = saved) { episodes -> if (saved) episodes else episodes.filterNot { it.id == episodeId } }
        if (saved) added++
    }

    // ----------------------------------------------------------------------------------------
    // Played episodes

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun played(context: Context): PlayedEpisodes = prefs(context).getString(KEY_PLAYED, null).let { name -> PlayedEpisodes.entries.firstOrNull { it.name == name } ?: PlayedEpisodes.MANUALLY }

    fun setPlayed(context: Context, choice: PlayedEpisodes) {
        prefs(context).edit().putString(KEY_PLAYED, choice.name).apply()
        tidyLater(context)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val turn = Mutex()

    /** Takes the episodes that were heard long enough ago out of the list, if the listener wants that. */
    fun tidyLater(context: Context) {
        if (played(context).afterMs != null) scope.launch { tidy(context.applicationContext) }
    }

    internal suspend fun tidy(app: Context) = turn.withLock {
        val after = played(app).afterMs ?: return@withLock
        val episodes = list.restore(app).orEmpty()
        val now = System.currentTimeMillis()
        // The account does not say when an episode was finished on another device, so its time begins now.
        for (episode in episodes) PodcastProgress.entry(app, episode.id)?.takeIf { it.played && it.updatedAt <= 0L && after > 0L }
            ?.let { PodcastProgress.setPlayed(app, episode.id, true, episode.durationMs) }
        val playing = PodcastProgress.progressKey(SongPlayer.currentRequest)
        drop(app, episodes.map { it.id }.filter { id -> id != playing && heardOut(PodcastProgress.entry(app, id), after, now) })
    }

    /** Whether the episode of [entry] was finished at least [after] milliseconds before [now]. */
    internal fun heardOut(entry: PodcastProgress.Entry?, after: Long, now: Long): Boolean = entry?.played == true && now - entry.updatedAt >= after

    /** Takes [episodes] out of the list and removes their files. */
    suspend fun drop(app: Context, episodes: List<String>) = withContext(Dispatchers.IO) {
        for (id in episodes) {
            if (!YourEpisodes.set(app, id, save = false)) continue
            val song = Podcasts.songOf(SpotifyEpisodeDetails(id = id))
            runCatching { DownloadDeletion.delete(app, DownloadDeletion.targetsFor(app, listOf(song))) }.onFailure { Log.w(TAG, "file not removed: ${it.message}") }
        }
        if (episodes.isNotEmpty()) Log.i(TAG, "${episodes.size} episodes left the list by themselves")
    }
}
