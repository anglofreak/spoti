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

package com.music.spotui.hide

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyCollection
import com.metrolist.spotify.SpotifyCollection.Entry
import com.metrolist.spotify.SpotifyCollection.Listing
import com.music.spotui.AppUse
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.LikeQueue
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.di.CurrentSongState
import com.music.spotui.library.BlockedArtists
import com.music.spotui.tvsync.TvMode
import com.music.spotui.update.NetworkNoticeStore
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** The account's side of [ChoiceSync]; tests replace it. */
internal interface ChoiceService {
    /** A name for the signed-in account that stays the same after a new sign-in. */
    suspend fun user(): Result<String>
    suspend fun all(name: String): Result<Listing>
    suspend fun changes(name: String, token: String): Result<Listing?>

    /** Sends nothing once [current] says that another account is signed in. */
    suspend fun write(name: String, entries: List<Entry>, current: () -> Boolean): Result<Unit>
    suspend fun names(uris: List<String>): Result<Map<String, String>>
}

/**
 * Keeps the listener's choices ([ChoiceStore], [BlockedArtists]) the same on this phone and in the
 * account. Once in every start of the app, after its first page, what changed in the account is
 * read; choices made here are sent right away, or when there is a connection again. Everything runs
 * behind the choice, which is in force on the phone before.
 */
internal object ChoiceSync {
    private const val TAG = "SpotishitChoices"

    /** The first page and the first song go first. */
    private const val START_DELAY_MS = 4_000L
    private const val FIRST_WAIT_MS = 30_000L
    private const val LONGEST_WAIT_MS = 10 * 60_000L

    /** Several taps in a row, such as a choice and its Undo, are sent together. */
    private const val TOGETHER_MS = 1_200L
    private const val PER_REQUEST = 100
    private const val KEPT_UNWANTED = 100

    /** How often reading is tried again in one start of the app. */
    private const val MOST_READS = 4

    /** The sets the phone follows. The others only take choices: what they change is seen in the recommendations. */
    private val FOLLOWED = listOf(SpotifyCollection.HIDDEN, SpotifyCollection.TASTE)
    private val SENT_ONLY = listOf(SpotifyCollection.SNOOZED, SpotifyCollection.NOT_INTERESTED)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val passing = Mutex()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    var started = false
        private set

    /** The account whose changes were read in this process. */
    @Volatile
    private var readFor: HomeCache.Scope? = null

    @Volatile
    internal var service: ChoiceService = CollectionService

    /** Reads the choices of the account that is signed in and starts to keep them the same. Phone only. */
    fun start(context: Context) {
        val app = context.applicationContext
        if (started || TvMode.isTv(app)) return
        started = true
        HomeCache.addRetireListener(Runnable { runCatching { accountChanged(app) }.onFailure { Log.w(TAG, "account not followed", it) } })
        scope.launch {
            ChoiceStore.open(app)
            ArtistSync.follow(app, ChoiceStore.owner.orEmpty())
            CurrentSongState.shared?.checkHidden()
        }
        AppUse.whenUsed {
            scope.launch {
                delay(START_DELAY_MS)
                launch { NetworkNoticeStore.state.map { LikeQueue.isOffline(it) }.distinctUntilChanged().collect { offline -> if (!offline) wake() } }
                wake()
                work(app)
            }
        }
    }

    private fun accountChanged(app: Context) {
        ChoiceStore.open(app)
        ChoiceStore.follow(app)
        ArtistSync.follow(app, ChoiceStore.owner.orEmpty())
        CurrentSongState.shared?.checkHidden()
        wake()
    }

    fun wake() {
        if (started) wakeups.trySend(Unit)
    }

    private suspend fun work(app: Context) {
        var reads = 0
        for (signal in wakeups) {
            var wait = FIRST_WAIT_MS
            while (!LikeQueue.offline()) {
                delay(TOGETHER_MS)
                val reading = readFor != HomeCache.scope(app)
                if (reading && reads >= MOST_READS && !waiting(app)) break
                val done = runCatching { pass(app) }.onFailure { Log.w(TAG, "pass failed: ${it.javaClass.simpleName}") }.getOrDefault(false)
                if (done) {
                    reads = 0
                    if (!waiting(app)) break
                } else {
                    if (reading) reads++
                    withTimeoutOrNull(wait) { wakeups.receive() }
                    wait = (wait * 2).coerceAtMost(LONGEST_WAIT_MS)
                }
            }
        }
    }

    private fun waiting(app: Context): Boolean {
        if (HomeCache.accountOwner(app).isEmpty()) return false
        val all = ChoiceStore.open(app)
        return all.artists.changedAt.isNotEmpty() || all.sets.values.any { it.waiting.isNotEmpty() }
    }

    /** Reads and sends once. False when something is left to do. */
    internal suspend fun pass(app: Context): Boolean = passing.withLock {
        val account = HomeCache.scope(app)
        if (account.owner.isEmpty()) return true
        // The choices of the account that has just signed in are not read yet.
        if (ChoiceStore.open(app).let { ChoiceStore.owner } != account.owner) return false
        val current = { HomeCache.isCurrent(app, account.key, account.generation) }
        val reading = readFor != account
        if (!reading && !waiting(app)) return true
        if (!tokenReady(app) || !current()) return false
        if (reading && !knowUser(app, account.owner, current)) return false

        var whole = true
        for (name in FOLLOWED) {
            if (reading && !read(app, name, account.owner, current)) whole = false
        }
        for (name in FOLLOWED + SENT_ONLY) if (!send(app, name, account.owner, current)) whole = false
        if ((reading || ChoiceStore.open(app).artists.changedAt.isNotEmpty()) && !artists(app, account.owner, current)) whole = false
        if (whole && reading && current()) readFor = account
        return whole
    }

    /** Whether a request can be made for the account; tests replace it. */
    internal var tokenReady: suspend (Context) -> Boolean = { SpotifyTokenProvider.ensureToken(it) }

    /** Learns which account this is, to find what an earlier sign-in of it left waiting. */
    private suspend fun knowUser(app: Context, owner: String, current: () -> Boolean): Boolean {
        if (ChoiceStore.open(app).user.isNotEmpty()) return true
        val user = service.user().getOrNull() ?: return false
        if (!current()) return false
        ChoiceStore.adoptEarlier(app, owner, user)
        val names = ChoiceStore.open(app).artists.kept
        if (names.isNotEmpty()) names.forEach { BlockedArtists.set(app, it.id, it.name, blocked = true, byListener = false) }
        return ChoiceStore.change(app, owner) { it.copy(user = user, artists = it.artists.copy(kept = emptyList())) }
    }

    /**
     * What changed since [token], or everything; the second value says which. Null without an answer.
     * The token ends an answer, so one without it can be cut off: it is not used when it would change
     * something, which for a whole set means that the phone [holds] some of it.
     */
    private suspend fun changes(name: String, token: String, holds: Boolean): Pair<Listing, Boolean>? {
        if (token.isNotEmpty()) {
            val answer = service.changes(name, token)
            if (answer.isFailure) return null
            answer.getOrNull()?.let { since -> return (since to false).takeIf { since.token.isNotEmpty() || since.entries.isEmpty() } }
        }
        return service.all(name).getOrNull()?.takeIf { it.token.isNotEmpty() || !holds }?.let { it to true }
    }

    private suspend fun read(app: Context, name: String, owner: String, current: () -> Boolean): Boolean {
        val held = ChoiceStore.open(app)[name]
        val (answer, whole) = changes(name, held.token, held.choices.isNotEmpty()) ?: return false
        if (!current()) return false
        ChoiceStore.change(app, owner) { it.with(name, it[name].merged(answer, whole)) }
        if (name == SpotifyCollection.HIDDEN) CurrentSongState.shared?.checkHidden()
        return true
    }

    private suspend fun send(app: Context, name: String, owner: String, current: () -> Boolean): Boolean {
        for (choices in ChoiceStore.open(app)[name].waiting.chunked(PER_REQUEST)) {
            if (!current()) return false
            val answer = service.write(name, choices.map(Choice::entry), current)
            if (!current()) return false
            if (answer.isFailure && !refused(answer.exceptionOrNull())) return false
            ChoiceStore.change(app, owner) { all ->
                val set = all[name].sent(choices, answer.isSuccess)
                // What only the recommendations need is not kept once the account has it. Home may show
                // a stored page for a while, so it leaves out the last cards that were not wanted.
                val kept = if (name == SpotifyCollection.NOT_INTERESTED) set.held.sortedByDescending { it.at }.take(KEPT_UNWANTED).mapTo(HashSet()) { it.key } else emptySet()
                all.with(name, if (name in SENT_ONLY) set.copy(choices = set.choices.filter { (key, it) -> it.place == Choice.Place.WAITING || key in kept }) else set)
            }
        }
        return true
    }

    /** Whether the account answered that it does not take the request, so that sending it again changes nothing. */
    private fun refused(error: Throwable?): Boolean =
        (error as? Spotify.SpotifyException)?.statusCode?.let { it in 400..499 && it != 401 && it != 408 && it != 429 } == true

    private suspend fun artists(app: Context, owner: String, current: () -> Boolean): Boolean {
        val state = ChoiceStore.open(app).artists
        val (answer, whole) = changes(SpotifyCollection.ARTISTS, state.token, state.agreed.isNotEmpty()) ?: return false
        val plan = ArtistSync.plan(state, BlockedArtists.open(app), answer, whole)
        val names = if (plan.block.isEmpty()) emptyMap() else {
            service.names(plan.block.map { ArtistSync.ARTIST + it }).getOrNull()?.mapKeys { it.key.removePrefix(ArtistSync.ARTIST) } ?: return false
        }
        val untold = HashSet<String>()
        for (entries in plan.send.chunked(PER_REQUEST)) {
            if (!current()) return false
            val sent = service.write(SpotifyCollection.ARTISTS, entries, current)
            if (sent.isFailure && !refused(sent.exceptionOrNull())) return false
            // An artist the account does not take stays blocked on this phone.
            if (sent.isFailure) entries.mapTo(untold) { it.uri.removePrefix(ArtistSync.ARTIST) }
        }
        if (!current()) return false
        val agreed = ArtistSync.apply(app, plan, names) - untold
        return ChoiceStore.change(app, owner) {
            val now = it.artists
            it.copy(
                artists = now.copy(
                    token = answer.token.ifEmpty { now.token },
                    agreed = agreed,
                    // An artist changed while this ran is looked at again.
                    changedAt = now.changedAt.filter { (id, at) -> state.changedAt[id] != at },
                ),
            )
        }
    }

    /** Forgets that something was read; for tests. */
    internal fun resetForTest() {
        readFor = null
        service = CollectionService
        tokenReady = { SpotifyTokenProvider.ensureToken(it) }
    }
}

/** The account's collection sets. */
private object CollectionService : ChoiceService {
    /** The account's id is kept as a digest: it is only compared. */
    override suspend fun user(): Result<String> = Spotify.userId().map { id ->
        MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    override suspend fun all(name: String) = SpotifyCollection.all(name)

    override suspend fun changes(name: String, token: String) = SpotifyCollection.changes(name, token)

    override suspend fun write(name: String, entries: List<Entry>, current: () -> Boolean) =
        SpotifyCollection.write(name, entries, UUID.randomUUID().toString(), current)

    override suspend fun names(uris: List<String>) = SpotifyCollection.names(uris)
}
