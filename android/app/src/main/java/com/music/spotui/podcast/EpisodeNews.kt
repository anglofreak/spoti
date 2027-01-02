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

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.music.spotui.R
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.releases.NewReleases
import com.music.spotui.stream.Lang
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Announces and downloads the new episodes of the podcasts for which the listener asked for it
 * ([ShowOptions]). They come from the account's "What's New" feed, one request for all followed
 * podcasts, which the background check for new releases makes and which the Library reads anyway.
 * Every episode is dealt with once; those that came out before the choice are left alone.
 */
internal object EpisodeNews {
    private const val TAG = "EpisodeNews"
    private const val PREFS = "spotishit_show_options"
    private const val KEY_KNOWN = "known"
    private const val CHANNEL = "spotishit_new_episodes"
    private const val GROUP = "spotishit.new_episodes"
    private const val MAX_KNOWN = 300
    private const val MAX_SHOWN = 8

    /** An episode that came out this long before the choice still counts, for the clock of the feed. */
    private const val SLACK_MS = 60_000L

    /** An episode found later than this after its release is no news. */
    private const val MAX_AGE_MS = 14L * 24 * 60 * 60_000

    private val turn = Mutex()

    /** The request for the new episodes; tests replace it. */
    @Volatile
    internal var source: suspend () -> Result<List<SpotifyEpisodeDetails>> = { Spotify.newEpisodes() }

    /** Whether a check in the background is of use. */
    fun wanted(context: Context): Boolean = ShowOptions.watchesAny(context)

    /** Reads the feed and deals with what is new in it. */
    suspend fun check(context: Context) {
        val app = context.applicationContext
        if (!wanted(app) || !SpotifyTokenProvider.ensureToken(app)) return
        source().onSuccess { take(app, it) }.onFailure { Log.w(TAG, "new episodes not read: ${it.message}") }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** [take] on its own, for a [feed] that a page has read. */
    fun takeLater(context: Context, feed: List<SpotifyEpisodeDetails>) {
        if (wanted(context)) scope.launch { take(context, feed) }
    }

    /** What of a feed is to be announced and what is to be downloaded. */
    internal class Found(val told: List<SpotifyEpisodeDetails>, val loaded: List<SpotifyEpisodeDetails>)

    internal fun find(
        feed: List<SpotifyEpisodeDetails>,
        known: Set<String>,
        now: Long,
        tellsSince: (String) -> Long,
        downloadsSince: (String) -> Long,
    ): Found {
        val fresh = feed.filter { it.id.isNotBlank() && it.id !in known && it.playable }.distinctBy { it.id }
        fun since(from: (String) -> Long) = fresh.filter { episode ->
            val start = from(episode.showId)
            val out = PodcastExtras.releaseMs(episode.releaseDate)
            start > 0L && out > start - SLACK_MS && now - out in -SLACK_MS..MAX_AGE_MS
        }
        return Found(since(tellsSince), since(downloadsSince))
    }

    /** Deals with the new episodes in [feed], which was read for this or for another purpose. */
    suspend fun take(context: Context, feed: List<SpotifyEpisodeDetails>) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (!wanted(app)) return@withContext
        turn.withLock {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val known = readKnown(prefs.getString(KEY_KNOWN, null))
            val found = find(feed, known.toSet(), System.currentTimeMillis(), { ShowOptions.tellsSince(app, it) }, { ShowOptions.downloadsSince(app, it) })
            val dealt = (found.told + found.loaded).map { it.id }.distinct()
            if (dealt.isEmpty()) return@withLock
            // Noted first: an episode that fails is better missed than announced at every check.
            prefs.edit().putString(KEY_KNOWN, JSONArray((known + dealt).takeLast(MAX_KNOWN)).toString()).apply()
            for ((show, episodes) in found.loaded.groupBy { it.showId }) loadAll(app, show, episodes)
            if (found.told.isNotEmpty()) tell(app, found.told)
            Log.i(TAG, "${found.told.size} announced, ${found.loaded.size} downloaded")
        }
    }

    private fun readKnown(raw: String?): List<String> = runCatching {
        JSONArray(raw ?: "[]").let { list -> (0 until list.length()).map(list::getString) }
    }.getOrDefault(emptyList())

    /** Downloads the new [episodes] of [show] and removes the oldest ones that were downloaded this way, so that as many stay as the listener chose. */
    private suspend fun loadAll(app: Context, show: String, episodes: List<SpotifyEpisodeDetails>) {
        val limit = ShowOptions.limit(app)
        val fresh = episodes.sortedBy { it.releaseDate }.let { if (limit > 0) it.takeLast(limit) else it }
        for (episode in fresh) load(app, Podcasts.infoOf(app, episode))
        val all = ShowOptions.loaded(app, show) + fresh.map { it.id }
        val old = if (limit > 0) tooMany(all, limit) { PodcastProgress.entry(app, it) } else emptyList()
        ShowOptions.setLoaded(app, show, (all - old.toSet()).takeLast(MAX_KNOWN))
        SavedEpisodes.drop(app, old)
    }

    /** Which of [episodes], oldest first, are more than [limit]. One that was begun and not finished stays. */
    internal fun tooMany(episodes: List<String>, limit: Int, entry: (String) -> PodcastProgress.Entry?): List<String> =
        episodes.dropLast(limit).filter { id -> entry(id).let { it == null || it.played || it.positionMs <= 0L } }

    /** Saves the episode in "Your Episodes" and on the phone, and waits until it is there, so that the background job lasts as long. */
    private suspend fun load(app: Context, episode: EpisodeInfo) {
        YourEpisodes.set(app, episode.id, save = true)
        val done = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) { EpisodeDownloads.startByItself(app, episode.song) { done.complete(it) } }
        done.await()
    }

    @SuppressLint("MissingPermission")
    private fun tell(app: Context, episodes: List<SpotifyEpisodeDetails>) {
        if (!NewReleases.canNotify(app)) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, Lang.t("New episodes"), NotificationManager.IMPORTANCE_DEFAULT))
        }
        val compat = NotificationManagerCompat.from(app)
        fun build() = NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_stat_new_release).setAutoCancel(true).setGroup(GROUP)
        for (episode in episodes.take(MAX_SHOWN)) {
            val open = Intent(Intent.ACTION_VIEW, Uri.parse(EpisodePages.link(episode.id)))
                .setClassName(app, "com.music.spotui.stream.LinkActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pending = PendingIntent.getActivity(app, episode.id.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val note = build()
                .setContentTitle(Lang.format("New episode from {}", episode.showName))
                .setContentText(episode.name)
                .setContentIntent(pending)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            cover(app, pictureOf(episode.images, COVER_PX))?.let(note::setLargeIcon)
            runCatching { compat.notify(episode.id.hashCode(), note.build()) }
        }
        if (episodes.size > 1) {
            val all = build().setContentTitle(Lang.t("New episodes")).setContentText(episodes.map { it.showName }.distinct().joinToString(", ").take(120)).setGroupSummary(true)
            runCatching { compat.notify(GROUP.hashCode(), all.build()) }
        }
    }

    private const val COVER_PX = 256

    private fun cover(app: Context, url: String) = if (url.isBlank()) null else {
        runCatching { com.bumptech.glide.Glide.with(app).asBitmap().load(url).submit(COVER_PX, COVER_PX).get(15, TimeUnit.SECONDS) }.getOrNull()
    }
}
