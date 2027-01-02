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


package com.music.spotui.ui.podcast

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyPodcastTopic
import com.metrolist.spotify.models.SpotifyTopicShows
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Where the page "Choose podcasts" gets its subjects and shows. Tests give it their own. */
internal interface TopicSource {
    suspend fun topics(): Result<List<SpotifyPodcastTopic>>

    suspend fun first(topic: SpotifyPodcastTopic): Result<SpotifyTopicShows>

    suspend fun more(section: String, offset: Int): Result<SpotifyTopicShows>

    /** The subjects and shows of the catalog. */
    class Catalog(private val context: Context) : TopicSource {
        override suspend fun topics() = asked { Spotify.podcastTopics() }

        override suspend fun first(topic: SpotifyPodcastTopic) = asked { Spotify.topicShows(topic.uri) }

        override suspend fun more(section: String, offset: Int) = asked { Spotify.moreTopicShows(section, offset) }

        private suspend fun <T> asked(ask: suspend () -> Result<T>): Result<T> = withContext(Dispatchers.IO) {
            SpotifyTokenProvider.ensurePublicCatalogToken(context)
            ask()
        }
    }
}

/** The shows of one [topic] on the page: those that are [shown], and what is known about the ones after them. */
internal class TopicRow(val topic: SpotifyPodcastTopic) {
    var shown by mutableStateOf<List<ShowInfo>>(emptyList())

    /** The first answer is here. */
    var read by mutableStateOf(false)

    /** There are no more shows than the [shown] ones. */
    var complete by mutableStateOf(false)

    val waiting = ArrayDeque<ShowInfo>()
    var section = ""
    var offset = 0
    var total = 0
    val turn = Mutex()
}

/**
 * The page "Choose podcasts": the subjects, the shows of each as far as they were looked at, and the shows the
 * listener picked. The picks are followed when the page is left with "Done". All of it runs on the main thread.
 */
internal class ChoosePodcasts(private val source: TopicSource) : ViewModel() {
    /** The subjects, or null until they are read. */
    var rows by mutableStateOf<List<TopicRow>?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var reading = false

    /** Shows that were found with the search field; they stand before the subjects. */
    val found = mutableStateListOf<ShowInfo>()

    /** What the listener changed, by the id of the show: true to follow it, false to unfollow it. */
    private var picks by mutableStateOf<Map<String, Pair<ShowInfo, Boolean>>>(emptyMap())

    fun read() {
        if (reading || rows != null) return
        reading = true
        failed = false
        viewModelScope.launch {
            source.topics().onSuccess { rows = it.map(::TopicRow) }.onFailure { failed = true }
            reading = false
        }
    }

    /** Whether [show] has a check: it was picked, or the listener follows it already. */
    fun isOn(show: ShowInfo, followed: Set<String>): Boolean = picks[show.id]?.second ?: (show.id in followed)

    fun turn(show: ShowInfo, followed: Set<String>) {
        val on = !isOn(show, followed)
        // The map keeps the order in which the shows were picked.
        picks = if (on == show.id in followed) picks - show.id else picks - show.id + (show.id to (show to on))
    }

    /** Puts a [show] of the search before the subjects, with a check. */
    fun add(show: ShowInfo, followed: Set<String>) {
        found.removeAll { it.id == show.id }
        found.add(0, show)
        if (!isOn(show, followed)) turn(show, followed)
    }

    /** What is to be changed in the library, with the show that shall be on top last. */
    fun changes(): List<Pair<ShowInfo, Boolean>> = picks.values.toList()

    /**
     * Shows at least [count] shows of [row], as far as there are any. A show that stands under another subject
     * already is left out. When an answer fails, the row stays as it is and is asked for again the next time.
     */
    suspend fun fill(row: TopicRow, count: Int) = row.turn.withLock {
        while (row.shown.size + row.waiting.size < count && !row.complete) {
            val part = when {
                !row.read -> source.first(row.topic)
                row.offset < row.total && row.section.isNotEmpty() -> source.more(row.section, row.offset)
                else -> null
            }?.getOrElse { return@withLock }
            if (part == null || part.read == 0) {
                row.complete = true
                break
            }
            if (!row.read) {
                row.section = part.section
                row.total = part.total
            }
            row.offset += part.read
            val elsewhere = rows.orEmpty().flatMapTo(HashSet()) { other -> other.shown.map { it.id } + other.waiting.map { it.id } }
            part.shows.filter { elsewhere.add(it.id) }.mapTo(row.waiting) { it.info() }
            row.read = true
        }
        val more = (count - row.shown.size).coerceIn(0, row.waiting.size)
        if (more > 0) row.shown += List(more) { row.waiting.removeFirst() }
    }

    companion object {
        /** The changes are made to their end also when the page is closed. */
        private val changing = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        /** Follows and unfollows the shows of [changes], one after the other. */
        fun apply(context: Context, changes: List<Pair<ShowInfo, Boolean>>) {
            val app = context.applicationContext
            changing.launch {
                val missed = changes.count { (show, follow) -> !Podcasts.setFollowed(app, show, follow) }
                if (missed > 0) AppNotice.error(Lang.t("Couldn't update your library"))
            }
        }
    }
}

internal fun SpotifyHomeFeedItem.Show.info() = ShowInfo(id, name, publisher, "", imageUrl.orEmpty(), followed = false)
