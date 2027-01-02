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

import com.metrolist.spotify.SpotifyCollection
import com.metrolist.spotify.SpotifyCollection.Entry
import org.json.JSONArray
import org.json.JSONObject

/**
 * One choice of the listener about a catalog entry: a song hidden in the list [context], a song or
 * playlist that does not count for the taste profile, a song that is not suggested [until] a time,
 * or a recommendation that is not wanted. [at] is when it was made. A choice that was taken back is
 * kept as [removed] until the account knows.
 */
internal data class Choice(
    val uri: String,
    val context: String = "",
    /** In milliseconds, like every time here except [Entry]'s. */
    val at: Long = 0,
    val removed: Boolean = false,
    val until: Long = 0,
    val snoozedIn: String = "",
    val place: Place = Place.WAITING,
) {
    /** Where a choice is known. */
    enum class Place {
        /** Still to be sent to the account. */
        WAITING,

        /** In the account. */
        ACCOUNT,

        /** On this phone only: it was made without an account, comes from a backup, or the account did not take it. */
        PHONE,
    }

    val key: String get() = keyOf(uri, context)

    fun entry() = Entry(uri, context, at / 1000, removed, until / 1000, snoozedIn)

    companion object {
        fun keyOf(uri: String, context: String) = if (context.isEmpty()) uri else "$uri $context"

        fun of(entry: Entry) = Choice(
            entry.uri, entry.context, entry.addedAt * 1000, until = entry.until * 1000, snoozedIn = entry.snoozedIn, place = Place.ACCOUNT,
        )
    }
}

/** The choices of one kind, by [Choice.key], and the point in time up to which the account's changes were read. */
internal data class ChoiceSet(val choices: Map<String, Choice> = emptyMap(), val token: String = "") {
    /** The choices in force. */
    val held: Collection<Choice> get() = choices.values.filterNot { it.removed }

    val waiting: List<Choice> get() = choices.values.filter { it.place == Choice.Place.WAITING }

    fun with(choice: Choice) = copy(choices = choices + (choice.key to choice))

    /**
     * This set brought up to date with what the account answered: every entry of it when [whole], or
     * what changed. A choice that waits to be sent stays, unless the account holds one that was
     * made later on another device. The account tells no time for what was taken out there.
     */
    fun merged(answer: SpotifyCollection.Listing, whole: Boolean): ChoiceSet {
        val next = LinkedHashMap(if (whole) choices.filterValues { it.place != Choice.Place.ACCOUNT } else choices)
        for (entry in answer.entries) {
            val theirs = Choice.of(entry)
            val mine = next[theirs.key]
            val later = !entry.removed && mine != null && theirs.at > mine.at
            when {
                mine?.place == Choice.Place.WAITING && !later -> Unit
                entry.removed -> next.remove(theirs.key)
                else -> next[theirs.key] = theirs
            }
        }
        return ChoiceSet(next, answer.token.ifEmpty { token })
    }

    /** This set after [sent] reached the account, or was not [taken] by it. A choice changed meanwhile still waits. */
    fun sent(sent: List<Choice>, taken: Boolean): ChoiceSet {
        val next = LinkedHashMap(choices)
        for (choice in sent) {
            if (next[choice.key] != choice) continue
            if (choice.removed) next.remove(choice.key)
            else next[choice.key] = choice.copy(place = if (taken) Choice.Place.ACCOUNT else Choice.Place.PHONE)
        }
        return copy(choices = next)
    }
}

/** A blocked artist as it is kept while another account is signed in. */
internal data class KeptArtist(val name: String, val id: String)

/** What is known of the artists that never play in one account; see [ArtistSync]. */
internal data class ArtistsState(
    val token: String = "",
    /** The artists the account and the phone agreed on last, by id, with the name in lower case. */
    val agreed: Map<String, String> = emptyMap(),
    /** When the listener last changed an artist on this phone, by id, until the account knows. */
    val changedAt: Map<String, Long> = emptyMap(),
    /** The list of this account while another one is signed in. */
    val kept: List<KeptArtist> = emptyList(),
)

/** Everything one account chose, and [user], which names the account again after a new sign-in. */
internal data class AccountChoices(
    val sets: Map<String, ChoiceSet> = emptyMap(),
    val artists: ArtistsState = ArtistsState(),
    val user: String = "",
) {
    operator fun get(name: String): ChoiceSet = sets[name] ?: NONE

    fun with(name: String, set: ChoiceSet) = copy(sets = sets + (name to set))

    val empty: Boolean get() = sets.values.all { it.choices.isEmpty() && it.token.isEmpty() } && artists == ArtistsState() && user.isEmpty()

    /** This account's choices together with those of [other] that no account holds and this one does not know. */
    fun joinedBy(other: AccountChoices): AccountChoices {
        var next = this
        for ((name, set) in other.sets) {
            var mine = next[name]
            for (choice in set.choices.values) {
                if (choice.place != Choice.Place.ACCOUNT && choice.key !in mine.choices) mine = mine.with(choice)
            }
            if (mine.choices.isNotEmpty()) next = next.with(name, mine)
        }
        return next
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("user", user)
        put("sets", JSONObject().apply {
            for ((name, set) in sets) put(name, JSONObject().put("token", set.token).put("choices", JSONArray().apply { set.choices.values.forEach { put(json(it)) } }))
        })
        put("artists", JSONObject().apply {
            put("token", artists.token)
            put("agreed", JSONObject(artists.agreed))
            put("changedAt", JSONObject(artists.changedAt))
            put("kept", JSONArray().apply { artists.kept.forEach { put(JSONObject().put("name", it.name).put("id", it.id)) } })
        })
    }

    private fun json(choice: Choice) = JSONObject().put("uri", choice.uri).put("at", choice.at).apply {
        if (choice.context.isNotEmpty()) put("in", choice.context)
        if (choice.removed) put("removed", true)
        if (choice.until > 0) put("until", choice.until)
        if (choice.snoozedIn.isNotEmpty()) put("from", choice.snoozedIn)
        if (choice.place != Choice.Place.ACCOUNT) put("place", choice.place.name)
    }

    companion object {
        private val NONE = ChoiceSet()

        fun fromJson(json: JSONObject): AccountChoices {
            val sets = json.optJSONObject("sets") ?: JSONObject()
            val artists = json.optJSONObject("artists") ?: JSONObject()
            return AccountChoices(
                sets.keys().asSequence().mapNotNull { name -> sets.optJSONObject(name)?.let { name to set(it) } }.toMap(),
                ArtistsState(
                    artists.optString("token"),
                    artists.optJSONObject("agreed").entries { of, id -> of.optString(id) },
                    artists.optJSONObject("changedAt").entries { of, id -> of.optLong(id) },
                    artists.optJSONArray("kept").objects().map { KeptArtist(it.optString("name"), it.optString("id")) },
                ),
                json.optString("user"),
            )
        }

        private fun set(json: JSONObject): ChoiceSet {
            val choices = json.optJSONArray("choices").objects().filter { it.optString("uri").isNotEmpty() }.map {
                Choice(
                    it.optString("uri"), it.optString("in"), it.optLong("at"), it.optBoolean("removed"), it.optLong("until"), it.optString("from"),
                    Choice.Place.entries.firstOrNull { place -> place.name == it.optString("place") } ?: Choice.Place.ACCOUNT,
                )
            }
            return ChoiceSet(choices.associateBy { it.key }, json.optString("token"))
        }

        private fun <T> JSONObject?.entries(read: (JSONObject, String) -> T): Map<String, T> =
            if (this == null) emptyMap() else keys().asSequence().associateWith { read(this, it) }

        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)
    }
}
