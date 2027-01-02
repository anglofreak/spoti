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

package com.music.spotui.ui.artist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroTextPrimary
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** The kinds of releases that an artist's lists can be narrowed to. */
internal enum class ReleaseKind(val label: String, val group: String) {
    ALBUMS("Albums", "Albums"),
    SINGLES("Singles", "Singles"),
    EPS("EPs", "EPs"),
    COMPILATIONS("Compilations", "Compilations"),
    ;

    companion object {
        /** The kind of [release]. One whose kind is not named counts as an album. */
        fun of(release: AlbumsModel): ReleaseKind = when (release.type.lowercase()) {
            "single" -> SINGLES
            "ep" -> EPS
            "compilation" -> COMPILATIONS
            else -> ALBUMS
        }

        /** The kinds that [releases] have, in the order of the chips. */
        fun among(releases: List<AlbumsModel>): List<ReleaseKind> = releases.mapTo(HashSet(), ::of).sorted()
    }
}

/** What stands under the title of a release: its kind and its year. */
internal fun releaseLine(release: AlbumsModel): String {
    val kind = when (ReleaseKind.of(release)) {
        ReleaseKind.ALBUMS -> if (release.type.isBlank()) "" else Lang.t("Album")
        ReleaseKind.SINGLES -> Lang.t("Single")
        ReleaseKind.EPS -> Lang.t("EP")
        ReleaseKind.COMPILATIONS -> Lang.t("Compilation")
    }
    return listOf(kind, release.time.take(YEAR)).filter { it.isNotBlank() }.joinToString(" • ")
}

private const val YEAR = 4

/**
 * The releases an artist's page shows for the chip [kind], or for "All" when it is null: the leading
 * ones, the latest of them first and then by popularity, and after them the newest of the others.
 */
internal fun shownReleases(leading: List<AlbumsModel>, all: List<AlbumsModel>, kind: ReleaseKind?): List<AlbumsModel> {
    val rows = (leading + all).distinctBy { it.spotifyId.ifEmpty { it.name } }
    return (if (kind == null) rows else rows.filter { ReleaseKind.of(it) == kind }).take(SHOWN_RELEASES)
}

/** How many releases an artist's page lists before "See discography". */
internal const val SHOWN_RELEASES = 4

/**
 * The album that an artist's page offers above its tabs: the latest release, when it is an album
 * that came out in the last [NEW_ALBUM_DAYS] days.
 */
internal fun newAlbum(latest: AlbumsModel?, today: LocalDate = LocalDate.now()): AlbumsModel? {
    if (latest == null || ReleaseKind.of(latest) != ReleaseKind.ALBUMS) return null
    val out = runCatching { LocalDate.parse(latest.time) }.getOrNull() ?: return null
    return latest.takeIf { ChronoUnit.DAYS.between(out, today) in 0..NEW_ALBUM_DAYS }
}

private const val NEW_ALBUM_DAYS = 30L

/**
 * A release in a list: its cover, its title and its kind and year. The [latest] one says so above its title.
 * [inList]: as it stands in the discography, with its line in grey and closer to the title.
 */
@Composable
internal fun ReleaseRow(release: AlbumsModel, latest: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, inList: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 112.4.dp)
            .clickable(remember { MutableInteractionSource() }, WideRowPress, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        CoverPicture(release.coverUri, 88.dp)
        Column(Modifier.weight(1f).padding(start = 12.6.dp, top = if (inList) 2.8.dp else 1.dp)) {
            if (latest) Text("Latest release", color = PageGrey, fontSize = 13.sp, lineHeight = 20.sp, maxLines = 1, modifier = Modifier.padding(bottom = 2.dp))
            Text(Lang.name(release.name), color = ZiroTextPrimary, fontSize = 16.sp, lineHeight = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                Lang.name(releaseLine(release)),
                color = if (inList) PageGrey else ZiroTextPrimary,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = if (inList) 0.6.dp else 2.4.dp),
            )
        }
    }
}
