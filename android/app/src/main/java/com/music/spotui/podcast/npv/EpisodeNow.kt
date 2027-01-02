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
package com.music.spotui.podcast.npv

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What Now Playing shows for the playing podcast episode besides the player: its description
 * and release date, the show (with its follow state), the read-along transcript, the chapters
 * and the listener comments. Each part is loaded on its own and stays null or empty when the
 * service has none or the request fails, so its section is simply left out.
 *
 * The parts of the last few episodes are kept in memory, so returning to Now Playing or going
 * back to an earlier episode shows them at once.
 */
object EpisodeNow {
    private const val TAG = "SpotishitEpisodeNow"
    private const val KEPT = 6

    /** The extras of one episode. */
    data class Extras(
        val episodeId: String,
        val title: String = "",
        val description: String = "",
        /** The description with its links, as [EpisodeText] reads it. */
        val html: String = "",
        val releaseIso: String = "",
        val durationMs: Long = 0L,
        val show: ShowInfo? = null,
        val transcript: Transcript? = null,
        val chapters: List<Chapter> = emptyList(),
        /** True when the chapters were read from timestamps in the description. */
        val chaptersFromDescription: Boolean = false,
        val comments: CommentPage? = null,
        val commentsLoaded: Boolean = false,
        val loaded: Boolean = false,
    )

    /** The extras of the playing episode, or null while no episode is shown. */
    var current by mutableStateOf<Extras?>(null)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val kept = LinkedHashMap<String, Extras>()
    private var job: Job? = null

    /** Counts the changes of [kept], so that a page that reads [known] sees each of them. */
    private var changes by mutableIntStateOf(0)

    /** The episodes whose comments are being read. */
    private val asking = HashSet<String>()

    /** What is known of [episodeId] at this moment. Read in a composition, it follows every change. */
    fun known(episodeId: String): Extras? {
        changes
        return synchronized(kept) { kept[episodeId] }
    }

    /** The id of the episode in [request] (`episode:<id>`), or null for any other item. */
    fun episodeId(request: String?): String? =
        request?.takeIf { it.startsWith("episode:") }?.removePrefix("episode:")?.substringBefore('?')?.takeIf { it.isNotBlank() }

    /** Shows the extras of [episodeId], loading what is not yet known. */
    fun show(context: Context, episodeId: String) {
        if (current?.episodeId == episodeId && (current?.commentsLoaded == true || job?.isActive == true)) return
        val known = synchronized(kept) { kept[episodeId] }
        current = known ?: Extras(episodeId)
        if (known?.loaded == true && known.commentsLoaded) return
        job?.cancel()
        val app = context.applicationContext
        job = scope.launch {
            // The episode's own page may have read everything but the comments already.
            if (known?.loaded != true) load(app, episodeId)
            readComments(app, episodeId)
        }
    }

    /**
     * The extras of [episodeId] for its own page, without changing what Now Playing shows: the
     * kept ones, or first the description and the show and then the chapters and the transcript
     * as well. Now Playing uses the same copy when the episode plays later.
     */
    fun page(context: Context, episodeId: String): Flow<Extras> = flow {
        // The same episode may be loading for Now Playing at this moment.
        if (current?.episodeId == episodeId) job?.takeIf { it.isActive && current?.loaded != true }?.join()
        val known = synchronized(kept) { kept[episodeId] }
        if (known?.loaded != true) load(context.applicationContext, episodeId) { emit(it) }
        synchronized(kept) { kept[episodeId] }?.let { emit(it) }
    }.flowOn(Dispatchers.Main.immediate)

    private fun publish(next: Extras) {
        synchronized(kept) {
            kept.remove(next.episodeId)
            kept[next.episodeId] = next
            while (kept.size > KEPT) kept.remove(kept.keys.first())
        }
        changes++
        if (current?.episodeId == next.episodeId) current = next
    }

    private fun update(episodeId: String, change: (Extras) -> Extras) {
        val base = synchronized(kept) { kept[episodeId] } ?: current?.takeIf { it.episodeId == episodeId } ?: Extras(episodeId)
        publish(change(base))
    }

    /** The chapter list of an episode ([body]), the [names] and [pictures] of its chapters, and whether any is [named]. */
    private class Listed(val body: String?, val names: Map<String, String>, val pictures: Map<String, String>, val named: Boolean)

    /** Reads everything but the comments. [onText] receives the description and the show before the slower parts. */
    private suspend fun load(app: Context, episodeId: String, onText: suspend (Extras) -> Unit = {}) {
        val signedIn = withContext(Dispatchers.IO) { SpotifyTokenProvider.ensureToken(app) }
        if (!signedIn) withContext(Dispatchers.IO) { SpotifyTokenProvider.ensurePublicCatalogToken(app) }
        val details = scope.async(Dispatchers.IO) { Podcasts.details(episodeId).getOrNull() }
        val npv = scope.async(Dispatchers.IO) { Spotify.episodeNowPlaying(episodeId).getOrNull() }
        val transcript = scope.async(Dispatchers.IO) {
            if (!signedIn) null
            // Read here as well: the transcript of a long episode keeps a slow phone busy for some time.
            else EpisodeParsers.transcript(Spotify.episodeTranscript(episodeId).onFailure { Log.d(TAG, "transcript: ${it.message}") }.getOrNull())
        }
        val listed = scope.async(Dispatchers.IO) {
            if (!signedIn) return@async null
            val list = Spotify.episodeChapters(episodeId).onFailure { Log.d(TAG, "chapters: ${it.message}") }.getOrNull()
            val unnamed = EpisodeParsers.unnamedChapters(list)
            val addresses = EpisodeParsers.chapterAddresses(list)
            val pictures = async {
                if (addresses.isEmpty()) emptyMap()
                else Spotify.chapterPictures(addresses).onFailure { Log.d(TAG, "chapter pictures: ${it.message}") }.getOrNull().orEmpty()
            }
            val names = if (unnamed.isEmpty()) emptyMap()
            else Spotify.chapterNames(unnamed).onFailure { Log.w(TAG, "chapter names: ${it.message}") }.getOrNull().orEmpty()
            // Without a single name the times in the description, which have one each, say more.
            Listed(list, names, pictures.await(), named = unnamed.isEmpty() || names.isNotEmpty())
        }
        val episode = details.await()
        val npvShow = EpisodeParsers.npvShow(npv.await())
        val showId = episode?.showId?.ifBlank { null } ?: npvShow?.id
        val show = showId?.let { id ->
            withContext(Dispatchers.IO) { Podcasts.show(app, id).getOrNull() }
                ?: npvShow?.let { ShowInfo(it.id, it.name, it.publisher, it.description, it.cover, Podcasts.followed.value?.any { s -> s.id == it.id } == true) }
        }
        val durationMs = episode?.durationMs ?: 0L
        val description = npvShow?.episodeDescription?.ifBlank { null } ?: EpisodeParsers.plain(episode?.description.orEmpty())
        val text = Extras(
            episodeId = episodeId,
            title = episode?.name.orEmpty(),
            description = description,
            html = episode?.htmlDescription?.ifBlank { null } ?: npvShow?.episodeHtml?.ifBlank { null } ?: episode?.description.orEmpty(),
            releaseIso = episode?.releaseDate.orEmpty(),
            durationMs = durationMs,
            show = show,
        )
        onText(text)
        val list = listed.await()
        val fromList = EpisodeParsers.chaptersFromList(list?.body, durationMs, list?.names.orEmpty(), list?.pictures.orEmpty())
        val captions = transcript.await()
        val fromText = if (fromList.isEmpty() || list?.named == false) EpisodeParsers.chaptersFromDescription(episode?.description.orEmpty().ifBlank { description }, durationMs) else emptyList()
        update(episodeId) {
            it.copy(
                title = text.title,
                description = text.description,
                html = text.html,
                releaseIso = text.releaseIso,
                durationMs = durationMs,
                show = show,
                transcript = captions,
                chapters = fromText.ifEmpty { fromList },
                chaptersFromDescription = fromText.isNotEmpty(),
                // Without an answer (no connection) the next page or Now Playing asks again.
                loaded = episode != null || npvShow != null,
            )
        }
    }

    /** Reads the comments on [episodeId] unless they are known, for its own page. */
    fun loadComments(context: Context, episodeId: String) {
        if (synchronized(kept) { kept[episodeId]?.commentsLoaded } == true || !asking.add(episodeId)) return
        val app = context.applicationContext
        scope.launch {
            try {
                readComments(app, episodeId)
            } finally {
                asking.remove(episodeId)
            }
        }
    }

    private suspend fun readComments(app: Context, episodeId: String) {
        val signedIn = withContext(Dispatchers.IO) { SpotifyTokenProvider.ensureToken(app) }
        if (signedIn && PodcastExtras.showComments(app)) {
            val page = withContext(Dispatchers.IO) {
                Spotify.episodeComments(episodeId).onFailure { Log.d(TAG, "comments: ${it.message}") }.getOrNull()
            }
            update(episodeId) { it.copy(comments = EpisodeParsers.comments(page), commentsLoaded = true) }
        } else {
            update(episodeId) { it.copy(commentsLoaded = true) }
        }
    }

    /** Loads the next page of comments on [episodeId], if there is one. */
    fun moreComments(episodeId: String) {
        val token = synchronized(kept) { kept[episodeId] }?.comments?.nextToken ?: return
        scope.launch {
            val page = withContext(Dispatchers.IO) { EpisodeParsers.comments(Spotify.episodeComments(episodeId, token).getOrNull()) } ?: return@launch
            update(episodeId) { now ->
                val before = now.comments ?: return@update now
                now.copy(comments = before.copy(comments = (before.comments + page.comments).distinctBy { it.uri }, nextToken = page.nextToken))
            }
        }
    }

    /** Loads the replies to [comment] on [episodeId]. Each page is shown as soon as it is there. */
    fun loadReplies(episodeId: String, comment: EpisodeComment) {
        scope.launch {
            val all = mutableListOf<CommentReply>()
            var token: String? = null
            do {
                val page = withContext(Dispatchers.IO) { EpisodeParsers.replies(Spotify.commentReplies(comment.uri, token).getOrNull()) } ?: break
                all += page.replies
                token = page.nextToken
                val shown = all.distinctBy { it.uri }
                // A later answer may hold fewer replies than are shown already, when both were asked for twice.
                replaceComment(episodeId, comment.uri) { if (shown.size < it.replies.size) it else it.copy(replies = shown, replyCount = maxOf(it.replyCount, shown.size)) }
            } while (token != null && all.size < 200)
        }
    }

    private fun replaceComment(episodeId: String, uri: String, change: (EpisodeComment) -> EpisodeComment) {
        update(episodeId) { now ->
            val page = now.comments ?: return@update now
            now.copy(comments = page.copy(comments = page.comments.map { if (it.uri == uri) change(it) else it }))
        }
    }

    /**
     * Sets the account's reaction to [comment] to [emoji], or takes it back when null. The count changes at once
     * and is put back when the service refuses the change.
     */
    fun react(episodeId: String, comment: EpisodeComment, emoji: String?) {
        if (comment.myReaction == emoji) return
        val difference = (if (emoji != null) 1 else 0) - (if (comment.myReaction != null) 1 else 0)
        replaceComment(episodeId, comment.uri) { it.copy(myReaction = emoji, reactions = (comment.reactions + difference).coerceAtLeast(0)) }
        scope.launch {
            val ok = withContext(Dispatchers.IO) { Spotify.setCommentReaction(comment.uri, emoji).getOrNull() } == true
            if (!ok) {
                replaceComment(episodeId, comment.uri) { it.copy(myReaction = comment.myReaction, reactions = comment.reactions) }
                AppNotice.error(Lang.t("Couldn't update the reaction"))
            }
        }
    }

    /**
     * Publishes [text] as a comment on [episodeId], or as a reply to [replyTo], under the
     * signed-in account, then reloads the comments so the new one appears. [done] receives
     * whether it was published. Only called when the listener sends what they wrote.
     */
    fun send(context: Context, episodeId: String, text: String, replyTo: EpisodeComment?, done: (Boolean) -> Unit) {
        val body = text.trim()
        if (body.isEmpty()) return
        val app = context.applicationContext
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                SpotifyTokenProvider.ensureToken(app) && (
                    if (replyTo != null) Spotify.addCommentReply(replyTo.uri, body).getOrNull() == true
                    else Spotify.addEpisodeComment(episodeId, body).getOrNull() == true
                    )
            }
            done(ok)
            if (!ok) {
                AppNotice.error(Lang.t("Couldn't post your comment"))
                return@launch
            }
            if (replyTo != null) {
                loadReplies(episodeId, replyTo)
            } else {
                val page = withContext(Dispatchers.IO) { EpisodeParsers.comments(Spotify.episodeComments(episodeId).getOrNull()) }
                if (page != null) update(episodeId) { it.copy(comments = page) }
            }
        }
    }

    /** Follows or unfollows the show of the shown episode. */
    fun follow(context: Context, on: Boolean) {
        val shown = current ?: return
        val show = shown.show ?: return
        update(shown.episodeId) { it.copy(show = show.copy(followed = on)) }
        scope.launch {
            val ok = Podcasts.setFollowed(context.applicationContext, show, on)
            if (!ok) update(shown.episodeId) { it.copy(show = show) }
        }
    }

    /** Forgets every kept episode, for example after the account changes. */
    fun clear() {
        job?.cancel()
        synchronized(kept) { kept.clear() }
        current = null
    }
}
