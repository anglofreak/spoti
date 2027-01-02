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
package com.music.spotui.home

import androidx.compose.runtime.saveable.Saver
import com.music.spotui.ui.screens.HomeFacet

/** The page of Home that its filter chips choose: a filter, or "Following" beside it. */
internal data class HomePage(val facet: HomeFacet = HomeFacet.ALL, val following: Boolean = false) {
    /** The page after a tap on the chip of [chosen]. A second tap on the chosen one shows the whole feed again. */
    fun tapped(chosen: HomeFacet): HomePage = HomePage(if (chosen == facet) HomeFacet.ALL else chosen)

    /** The page after a tap on "Following", which leads there and back to its filter. */
    fun tappedFollowing(): HomePage = copy(following = !following)

    /**
     * The page as it can be shown now: the filters in [withFollowing] have "Following" beside them,
     * and Wrapped is there in its season only ([wrapped]). The choice itself stays, because the
     * account's filters may be read a moment after the page has come back.
     */
    fun shown(withFollowing: Set<HomeFacet>, wrapped: Boolean): HomePage = when {
        facet == HomeFacet.WRAPPED && !wrapped -> HomePage()
        following && facet !in withFollowing -> HomePage(facet)
        else -> this
    }

    companion object {
        /** Keeps the page while the screen is away. A name that is not known any more means the whole feed. */
        val Kept = Saver<HomePage, String>(
            save = { if (it.following) it.facet.name + FOLLOWING else it.facet.name },
            restore = { kept ->
                HomeFacet.entries.firstOrNull { it.name == kept.removeSuffix(FOLLOWING) }?.let { HomePage(it, kept.endsWith(FOLLOWING)) } ?: HomePage()
            },
        )
        private const val FOLLOWING = "+following"
    }
}
