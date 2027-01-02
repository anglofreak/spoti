/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * The four rules are those of PixelPlayer
 * (https://github.com/PixelPlayerHQ/PixelPlayer/blob/0343959003/app/src/main/java/com/pixel/player/data/playlist/SmartPlaylistBuilder.kt),
 * Copyright (C) the PixelPlayer contributors, GNU General Public License version 3
 * (licenses/pixelplayer/LICENSE.txt), written as criteria.
 */
package com.music.spotui.smart

/** Smart playlists that are ready to be made. [label] is the name on the screen. */
enum class ReadyMade(val label: String) {
    TOP_PLAYED("Top Played"),
    RECENTLY_PLAYED("Recently Played"),
    FORGOTTEN_FAVORITES("Forgotten Favorites"),
    NEW_GEMS("New Gems"),
    ;

    /** The rules, for at most [limit] songs. */
    fun criteria(limit: Int = SONGS): Criteria {
        val most = limit.coerceAtLeast(1)
        return when (this) {
            TOP_PLAYED -> Criteria(
                AllOf(Rule(Operator.GT, "playcount", 0)),
                sort = "-playcount,-playtime,-lastplayed",
                limit = most,
            )
            RECENTLY_PLAYED -> Criteria(AllOf(Rule(Operator.GT, "playcount", 0)), sort = "-lastplayed", limit = most)
            FORGOTTEN_FAVORITES -> Criteria(
                AllOf(Rule(Operator.IS, "loved", true), Rule(Operator.NOT_IN_THE_LAST, "lastplayed", FORGOTTEN_DAYS)),
                // Songs that were never played come first.
                sort = "heard,lastplayed,title",
                limit = most,
            )
            NEW_GEMS -> Criteria(
                AllOf(Rule(Operator.LT, "playcount", NEW_GEM_PLAYS + 1)),
                sort = "-dateadded,playcount",
                limit = most,
            )
        }
    }

    companion object {
        /** The most songs in a ready-made smart playlist. */
        const val SONGS = 50

        /** Days without a play after which a liked song counts as forgotten. */
        const val FORGOTTEN_DAYS = 30

        /** The most plays of a song that still counts as new. */
        const val NEW_GEM_PLAYS = 2
    }
}
