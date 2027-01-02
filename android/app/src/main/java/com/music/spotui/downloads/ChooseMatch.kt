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

package com.music.spotui.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.additions.EngineSearch
import com.music.spotui.additions.EngineSongs
import com.music.spotui.additions.Replacements
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.playlistedit.ArtistsLine
import com.music.spotui.playlistedit.EngineChips
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.coverOf
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import java.util.Locale

/** The most recordings that are listed. */
private const val MOST_MATCHES = 40

/**
 * What the engines find for [song], for a listener who picks the recording to download by hand: all
 * engines together with the closest recordings first, or one of them. A recording whose source the
 * place does not take ([takes]) is left out. [onPick] gets the chosen one.
 */
@Composable
internal fun MatchRows(
    song: SongsModel,
    takes: (providerId: String) -> Boolean,
    engines: EngineSearch = remember(song) { EngineSearch(song) },
    onPick: (SongsModel) -> Unit,
) {
    val context = LocalContext.current
    val text = remember(song) { Replacements.searchText(song) }
    LaunchedEffect(engines) { engines.open(context) }
    LaunchedEffect(engines, engines.ready, engines.chosen) { engines.read(text) }
    val answer = engines.found(text)
    val found = answer?.getOrNull()?.filter { EngineSongs.sourceOf(it.address)?.let(takes) != false }?.take(MOST_MATCHES)
    Column {
        if (engines.chips.isNotEmpty()) EngineChips(engines)
        when {
            answer == null -> Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp), color = ZiroTextSecondary, strokeWidth = 2.5.dp)
            }
            found == null -> Note(Lang.t("Couldn't search. Check your connection and try again."))
            found.isEmpty() -> Note(Lang.format("No songs found for “{}”", Lang.name(song.title)))
            else -> for (match in found) MatchRow(match, marked = engines.chosen == EngineSearch.ALL) {
                onPick(with(PlaylistEdit) { match.toSong() })
            }
        }
    }
}

@Composable
private fun Note(text: String) =
    DownloadText(text, 15.sp, Modifier.padding(horizontal = 16.dp, vertical = 28.dp), ZiroTextSecondary, maxLines = 3)

/** One recording: its cover, title, artists and, when it is [marked], its engine, and its length at the end. */
@Composable
private fun MatchRow(match: AddCandidate, marked: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp),
    ) {
        ResilientArtworkImage(url = coverOf(match), compact = true, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(2.dp)))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            DownloadText(Lang.name(match.title), 16.sp, color = ZiroTextPrimary)
            ArtistsLine(match, match.artists, marked)
        }
        if (match.durationMs > 0) DownloadText(lengthOf(match.durationMs), 14.sp, color = ZiroTextSecondary)
    }
}

/** A length of [ms] as a clock shows it, for example 3:07. */
internal fun lengthOf(ms: Int): String {
    val seconds = (ms + 500) / 1_000
    return if (seconds >= 3_600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
