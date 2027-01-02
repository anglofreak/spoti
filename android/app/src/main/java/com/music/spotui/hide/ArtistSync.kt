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
import com.metrolist.spotify.SpotifyCollection.Entry
import com.metrolist.spotify.SpotifyCollection.Listing
import com.music.spotui.library.BlockedArtists
import com.music.spotui.stream.Tune
import com.music.spotui.tvsync.TvMode

/** What has to happen so that the phone and the account name the same artists. */
internal data class ArtistPlan(
    /** Ids of artists the account blocked and the phone does not. */
    val block: Set<String>,
    /** Ids of artists the account allowed again. */
    val allow: Set<String>,
    /** What the account has to be told. */
    val send: List<Entry>,
    /** What both agree on afterwards, once [send] reached the account. */
    val agreed: Map<String, String>,
)

/**
 * Keeps the artists that never play ([BlockedArtists]) the same on the phone and in the account.
 *
 * What the listener changes here goes to the account; what the account changed since both agreed
 * last goes into the list. When both changed the same artist the later change counts, and the phone's
 * when the account tells no time. The account is not told of a difference that has another reason: an
 * artist from a list made earlier, without an account or in a backup is blocked on this phone only,
 * and one the account blocks that a backup does not have is blocked again.
 */
internal object ArtistSync {
    const val ARTIST = "spotify:artist:"

    /** The account the list on this phone belongs to, in a file of its own that no backup holds. */
    private const val FILE = "spotishit_artist_list"
    private const val OWNER = "owner"

    fun plan(state: ArtistsState, held: Map<String, BlockedArtists.Blocked>, answer: Listing, whole: Boolean): ArtistPlan {
        val ids = held.entries.filter { it.value.id.isNotEmpty() }.associate { (key, artist) -> artist.id to key }
        // Two artists of one name are kept by that name alone, which stands for both.
        fun blockedHere(id: String, key: String) = id in ids || key.isEmpty() || held[key]?.id == ""
        val added = ids - state.agreed.keys
        val removed = state.agreed.filterNot { (id, key) -> blockedHere(id, key) }

        val agreed = LinkedHashMap(state.agreed)
        val block = LinkedHashSet<String>()
        val allow = LinkedHashSet<String>()
        val answered = answer.entries.filter { it.uri.startsWith(ARTIST) }.associateBy { it.uri.removePrefix(ARTIST) }
        val gone = answered.filterValues { it.removed }.keys + if (whole) state.agreed.keys - answered.keys else emptySet()
        for ((id, entry) in answered) {
            if (entry.removed) continue
            val changed = state.changedAt[id] ?: 0
            if (id in removed && entry.addedAt * 1000 <= changed) continue
            if (id !in agreed) agreed[id] = ids[id].orEmpty()
            if (id !in ids && !(id in state.agreed && id !in removed)) block += id
        }
        for (id in gone) {
            if (id !in state.agreed) continue
            agreed -= id
            if (id !in removed) allow += id
        }
        val send = ArrayList<Entry>()
        for ((id, key) in added) {
            if (id in agreed) continue
            val changed = state.changedAt[id] ?: continue
            send += Entry(ARTIST + id, addedAt = changed / 1000)
            agreed[id] = key
        }
        for (id in removed.keys) {
            if (id !in agreed || id in block) continue
            val changed = state.changedAt[id]
            if (changed == null) {
                block += id
                continue
            }
            send += Entry(ARTIST + id, addedAt = changed / 1000, removed = true)
            agreed -= id
        }
        return ArtistPlan(block, allow, send, agreed)
    }

    /** Notes when the listener changed the artist [id] here, and has the account told when there is one. */
    fun changed(context: Context, id: String) {
        if (id.isEmpty() || TvMode.isTv(context) || !Choices.hasAccount(context)) return
        ChoiceStore.change(context) { it.copy(artists = it.artists.copy(changedAt = it.artists.changedAt + (id to Choices.clock()))) }
        ChoiceSync.wake()
    }

    /**
     * Puts the list of the account [whose] into force after another account was signed in, whose
     * list is kept until it is back. The list stays when it was made without an account, or in one whose
     * listener is not known yet: nobody could tell later whose it was.
     */
    fun follow(context: Context, whose: String) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val before = prefs.getString(OWNER, null)
        if (before == whose) return
        // The first account that is seen has made the list that is there.
        if (before != null) {
            val now = BlockedArtists.open(app).values.map { KeptArtist(it.name, it.id) }
            val earlier = if (before.isEmpty()) AccountChoices() else ChoiceStore.read(app, before)
            val known = earlier.user.isNotEmpty()
            if (known) ChoiceStore.write(app, before, earlier.copy(artists = earlier.artists.copy(kept = now)))
            val own = ChoiceStore.open(app).artists.kept
            BlockedArtists.replace(app, ((if (known) emptyList() else now) + own).map { it.name to it.id })
        }
        ChoiceStore.change(app, whose) { it.copy(artists = it.artists.copy(kept = emptyList())) }
        prefs.edit().putString(OWNER, whose).apply()
    }

    /** Applies [plan]; [names] has a name for every artist to block. */
    fun apply(context: Context, plan: ArtistPlan, names: Map<String, String>): Map<String, String> {
        val agreed = HashMap(plan.agreed)
        for (id in plan.allow) {
            val name = BlockedArtists.open(context).values.firstOrNull { it.id == id }?.name ?: continue
            BlockedArtists.set(context, id, name, blocked = false, byListener = false)
        }
        for (id in plan.block) {
            // An artist without a name is no longer in the catalog and has no songs to leave out.
            val name = names[id] ?: continue
            BlockedArtists.set(context, id, name, blocked = true, byListener = false)
            agreed[id] = Tune.artistKey(name)
        }
        return agreed
    }
}
