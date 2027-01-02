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
import com.metrolist.spotify.SpotifyCollection
import com.music.spotui.data.api.HomeCache

/**
 * Makes the choices of [ChoiceStore] and hands them on to the account ([ChoiceSync]). A choice is in
 * force on this phone at once, with or without a connection.
 */
internal object Choices {
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** How long a song is not suggested, as in the service's own app. */
    private const val SNOOZE_MS = 30 * DAY_MS

    /** The time of choices; tests replace it. */
    @Volatile
    internal var clock: () -> Long = System::currentTimeMillis

    /** Makes [choice] in the set [name], or takes it back when it is not [chosen]. */
    fun set(context: Context, name: String, choice: Choice, chosen: Boolean) {
        val app = context.applicationContext
        ChoiceStore.change(app) { all ->
            val set = all[name]
            val account = !ChoiceStore.owner.isNullOrEmpty()
            // Without an account there is nobody to tell that a choice was taken back.
            if (!chosen && !account) return@change all.with(name, set.copy(choices = set.choices - choice.key))
            // Later than the choice it replaces, also when this phone's clock is behind.
            val at = maxOf(clock(), (set.choices[choice.key]?.at ?: 0) + 1_000)
            all.with(name, set.with(choice.copy(at = at, removed = !chosen, place = if (account) Choice.Place.WAITING else Choice.Place.PHONE)))
        }
        ChoiceSync.wake()
    }

    /** Whether an account is signed in; recommendations are the service's, so only an account can change them. */
    fun hasAccount(context: Context): Boolean = runCatching { HomeCache.accountOwner(context) }.getOrDefault("").isNotEmpty()

    /** Asks the service not to suggest the song [trackId] for 30 days, chosen in [list], or takes that back. */
    fun snooze(context: Context, trackId: String, list: String, snoozed: Boolean) =
        set(context, SpotifyCollection.SNOOZED, Choice(HiddenSongs.TRACK + trackId, until = clock() + SNOOZE_MS, snoozedIn = list), snoozed)

    /** Tells the service that the recommendation [address] is not wanted, or takes that back. */
    fun notInterested(context: Context, address: String, chosen: Boolean) =
        set(context, SpotifyCollection.NOT_INTERESTED, Choice(address), chosen)
}
