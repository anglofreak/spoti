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

package com.music.spotui.data.entity

import kotlinx.serialization.Serializable

/**
 * Rich artist page data: header art, monthly listeners, biography, popular tracks with
 * play counts, discography and related artists. Filled from the connected account's
 * artist overview query.
 */
@Serializable
data class ArtistOverviewModel(
    val id: String = "",
    val name: String = "",
    val verified: Boolean = false,
    val monthlyListeners: Long? = null,
    val biography: String? = null,
    val headerImage: String = "",
    val avatarImage: String = "",
    val topTracks: List<ArtistTrackUi> = emptyList(),
    val popularReleases: List<AlbumsModel> = emptyList(),
    val appearsOn: List<AlbumsModel> = emptyList(),
    val relatedArtists: List<ArtistsModel> = emptyList(),
    // Every release by the artist, newest first, loaded after the overview. Empty until then
    // or when the request fails; the curated [popularReleases] stay the page preview.
    val discography: List<AlbumsModel> = emptyList(),
    // True while [discography] is still being requested after the overview was shown.
    val discographyPending: Boolean = false,
    // The releases the page shows first: the latest one, then the others by popularity.
    val leadingReleases: List<AlbumsModel> = emptyList(),
    // The catalog id of the latest release, which then stands first in [leadingReleases].
    val latestReleaseId: String = "",
    val featuring: List<ArtistPlaylist> = emptyList(),
    val ownPlaylists: List<ArtistPlaylist> = emptyList(),
    // The soonest concerts, and how many there are in all.
    val events: List<ArtistEvent> = emptyList(),
    val eventCount: Int = 0,
    // The place among all artists by listeners. Null when it is not named.
    val worldRank: Int? = null,
    val followers: Long? = null,
    // The colour of the profile picture as an opaque ARGB value. Null when it is not known.
    val avatarColor: Int? = null,
    // The pictures of the "About" page, in the artist's order.
    val gallery: List<String> = emptyList(),
    // Whether the artist wrote [biography].
    val ownBiography: Boolean = false,
)

/** A playlist on an artist page: one that features the artist, or one the artist made. */
@Serializable
data class ArtistPlaylist(
    val id: String,
    val name: String,
    val coverUri: String,
    val description: String = "",
    val owner: String = "",
)

/** A concert on an artist page. [start] is the local time at the venue, such as "2027-04-11T17:00+10:00". */
@Serializable
data class ArtistEvent(
    val id: String,
    val title: String,
    val start: String,
    val city: String,
    val venue: String,
)

/** One popular track on an artist page, with its play count when the provider reports one. */
@Serializable
data class ArtistTrackUi(
    val song: SongsModel,
    val playcount: Long? = null,
)
