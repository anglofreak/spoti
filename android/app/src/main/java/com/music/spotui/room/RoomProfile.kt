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

package com.music.spotui.room

import android.content.Context
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.stream.Lang
import kotlinx.coroutines.withTimeoutOrNull

/** The name and the picture that the others in a Jam see: those of the listener's Spotify profile. */
object RoomProfile {
    private const val WAIT_MS = 2_500L

    /** Reads the profile if it is not known yet. Without an answer in time the Jam goes on without it. */
    suspend fun load(context: Context) {
        ProfileCache.hydrate()
        if (ProfileCache.name == null) withTimeoutOrNull(WAIT_MS) { ProfileCache.ensure(context).join() }
    }

    fun name(): String = RoomRules.cleanName(ProfileCache.name).ifEmpty { RoomRules.cleanName(Lang.t("Spoti listener")) }

    fun picture(): String? = RoomRules.pictureOf(ProfileCache.imageUrl)
}
