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

package com.metrolist.spotify.models

/**
 * A page of the catalog's "Browse", such as "Podcasts" or "Comedy". [color] is that of its head as "#rrggbb" and
 * [picture] the wide picture that some pages have there; both can be empty.
 */
data class SpotifyBrowsePage(
    val title: String,
    val color: String = "",
    val picture: String = "",
    val sections: List<SpotifyBrowseSection> = emptyList(),
)

/**
 * A titled part of a page: [items], or [pages] that it leads to. Of the [total] entries it has, the first [read] were
 * in the answer; more are asked for by its [uri]. With [link] its only page is the one that belongs to this page.
 */
data class SpotifyBrowseSection(
    val uri: String,
    val title: String = "",
    val items: List<SpotifyHomeFeedItem> = emptyList(),
    val pages: List<SpotifyBrowseCard> = emptyList(),
    val total: Int = 0,
    val read: Int = 0,
    val link: Boolean = false,
)

/** The tile of a page of "Browse": its [name], [color] as "#rrggbb" and [picture]. */
data class SpotifyBrowseCard(val uri: String, val name: String, val color: String = "", val picture: String = "")
