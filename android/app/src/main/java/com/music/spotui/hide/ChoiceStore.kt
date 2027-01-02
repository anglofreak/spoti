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
import com.metrolist.spotify.SpotifyCollection
import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.api.HomeCache
import com.music.spotui.tvsync.TvMode
import java.io.File
import java.nio.file.NoSuchFileException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The choices in force, in the form in which rows and the player ask for them. */
internal class Chosen(
    /** The catalog ids of hidden songs by the address of their list; see [HiddenSongs]. */
    val hidden: Map<String, Set<String>>,
    /** The addresses of songs and playlists that do not count for the taste profile. */
    val excluded: Set<String>,
    /** The addresses of recommendations that Home leaves out. */
    val unwanted: Set<String> = emptySet(),
) {
    companion object {
        val NOTHING = Chosen(emptyMap(), emptySet())

        fun of(choices: AccountChoices): Chosen {
            val hidden = HashMap<String, MutableSet<String>>()
            for (choice in choices[SpotifyCollection.HIDDEN].held) {
                val song = choice.uri.removePrefix(HiddenSongs.TRACK)
                hidden.getOrPut(choice.context, ::HashSet) += song
                // A song is on one album only, so an album that is known by its songs alone finds them here.
                if (choice.context.startsWith(HiddenSongs.ALBUM)) hidden.getOrPut(HiddenSongs.ANY_ALBUM, ::HashSet) += song
            }
            val excluded = choices[SpotifyCollection.TASTE].held.mapTo(HashSet()) { it.uri }
            val unwanted = choices[SpotifyCollection.NOT_INTERESTED].held.mapTo(HashSet()) { it.uri }
            return if (hidden.isEmpty() && excluded.isEmpty() && unwanted.isEmpty()) NOTHING else Chosen(hidden, excluded, unwanted)
        }
    }
}

/**
 * Keeps the choices of [AccountChoices], one file for each account and one for the phone without
 * an account, so the choices of two listeners never meet. Only the file of the account signed in is
 * held. Without a file nothing is held. The TV app has no buttons for these choices and leaves them out.
 */
internal object ChoiceStore {
    private const val TAG = "SpotishitChoices"
    private const val FOLDER = "choices"
    private const val WITHOUT_ACCOUNT = "phone"

    private val chosen = MutableStateFlow(Chosen.NOTHING)

    /** The choices in force. Empty until [open] has run. */
    val now: StateFlow<Chosen> = chosen.asStateFlow()

    /** Whose choices are held: [HomeCache.accountOwner], "" without an account, null before [open]. */
    @Volatile
    var owner: String? = null
        private set

    private var held = AccountChoices()

    /** What is still being written, by account. */
    private val unwritten = HashMap<String, AccountChoices>()

    /** Writes the files one change at a time, in the order of the changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** The choices of the account signed in, read at the first call. */
    fun open(context: Context): AccountChoices {
        if (owner == null) synchronized(this) { if (owner == null) hold(context, signedIn(context)) }
        return synchronized(this) { held }
    }

    private fun signedIn(context: Context) = runCatching { HomeCache.accountOwner(context) }.getOrDefault("")

    private fun hold(context: Context, whose: String) {
        held = if (TvMode.isTv(context)) AccountChoices() else read(context, whose)
        owner = whose
        chosen.value = Chosen.of(held)
    }

    /**
     * Takes the choices of the account that is signed in now. What was chosen on the phone without
     * an account stays in force, on this phone only: it is not known whether the listener who signs
     * in made it, so the account is not told. Returns whether the account is another one than before.
     */
    fun follow(context: Context): Boolean = synchronized(this) {
        val before = owner
        val next = signedIn(context)
        if (before == next) return false
        val own = if (before == null) null else held
        hold(context, next)
        if (before == "" && own != null && !own.empty) {
            change(context) { it.joinedBy(own) }
            write(context, "", AccountChoices())
        }
        return before != null
    }

    /** Changes what is held, when it still belongs to [whose] (null for whoever is signed in). */
    fun change(context: Context, whose: String? = null, edit: (AccountChoices) -> AccountChoices): Boolean {
        open(context)
        synchronized(this) {
            val belongs = owner ?: return false
            if (whose != null && whose != belongs) return false
            val next = edit(held)
            if (next == held) return true
            held = next
            chosen.value = Chosen.of(next)
            write(context, belongs, next)
            return true
        }
    }

    /** Takes the choices that wait in the file of an earlier sign-in of the same [user], and removes that file. */
    fun adoptEarlier(context: Context, whose: String, user: String) {
        val names = folder(context).list().orEmpty().filter { it.endsWith(".json") }
        for (name in names) {
            val other = name.removeSuffix(".json")
            if (other == whose || other == WITHOUT_ACCOUNT) continue
            val earlier = read(context, other)
            if (earlier.user != user) continue
            val theirs = earlier.artists
            change(context, whose) { mine ->
                val own = mine.artists
                mine.joinedBy(earlier).copy(
                    artists = own.copy(
                        agreed = theirs.agreed + own.agreed,
                        changedAt = theirs.changedAt + own.changedAt,
                        kept = own.kept + theirs.kept.filter { it.id.isEmpty() || it.id !in own.changedAt },
                    ),
                )
            }
            write(context, other, AccountChoices())
        }
    }

    /** Reads the choices of [whose] without holding them. */
    fun read(context: Context, whose: String): AccountChoices = synchronized(unwritten) { unwritten[whose] }
        ?: runCatching { AccountChoices.fromJson(JSONObject(String(AtomicFiles.readBytes(file(context, whose))))) }
            .onFailure { if (it !is NoSuchFileException) Log.w(TAG, "reading failed: ${it.javaClass.simpleName}") }
            .getOrDefault(AccountChoices())

    /** Stores [choices] for [whose]; without any, the file is removed. */
    fun write(context: Context, whose: String, choices: AccountChoices) {
        val target = file(context, whose)
        synchronized(unwritten) { unwritten[whose] = choices }
        writes.launch {
            runCatching {
                if (choices.empty) target.delete() else AtomicFiles.writeText(target, choices.toJson().toString())
            }.onFailure { Log.w(TAG, "storing failed: ${it.javaClass.simpleName}") }
            synchronized(unwritten) { if (unwritten[whose] === choices) unwritten -= whose }
        }
    }

    private fun folder(context: Context) = File(context.applicationContext.filesDir, FOLDER)

    private fun file(context: Context, whose: String) = File(folder(context), "${whose.ifEmpty { WITHOUT_ACCOUNT }}.json")

    /** Waits for the files that are being written; for tests. */
    internal suspend fun settle() = writes.launch { }.join()

    /** Forgets what was read, as a new process does; for tests. */
    internal suspend fun reset() {
        settle()
        synchronized(this) {
            owner = null
            held = AccountChoices()
            chosen.value = Chosen.NOTHING
        }
    }
}
