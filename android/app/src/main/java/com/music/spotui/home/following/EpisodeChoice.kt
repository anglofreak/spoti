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


package com.music.spotui.home.following

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.podcast.PodcastGlyphs
import com.music.spotui.ui.podcast.facts
import com.music.spotui.ui.screens.PlaylistSheetHandle
import com.music.spotui.ui.screens.PlaylistSheetShape
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** One way to narrow down a list of episodes. The sheet shows those that ask [howFar] an episode was heard together, and the others below. */
internal enum class EpisodeSieve(val label: String, val howFar: Boolean = false) {
    NOT_STARTED("Not started", howFar = true),
    IN_PROGRESS("In progress", howFar = true),
    VIDEO("Video"),
    DOWNLOADED("Downloaded"),
}

/** One order of a list of episodes, with the words for its usual direction and for the other one. */
internal enum class EpisodeOrder(val label: String, val usual: String, val other: String) {
    ADDED("Recently added", "Newest to Oldest", "Oldest to Newest"),
    RELEASED("Release date", "Newest to Oldest", "Oldest to Newest"),
    SHOW("Show name", "A to Z", "Z to A"),
}

/** Which episodes of a list are shown, and in which [order], which can be [turned] around. */
internal data class EpisodeChoice(
    val sieves: Set<EpisodeSieve> = emptySet(),
    val order: EpisodeOrder = EpisodeOrder.RELEASED,
    val turned: Boolean = false,
) {
    /** What the line above the list says. */
    val line: String get() = facts(EpisodeSieve.entries.filter { it in sieves }.map { it.label }.ifEmpty { listOf("All") }.joinToString(", ") { Lang.t(it) }, Lang.t(order.label))

    /**
     * Those of [episodes] that were chosen; the list comes with the one added last first. How far an episode was heard and
     * whether it is downloaded or a video are questions of their own: "Not started" and "In progress" together list both kinds.
     */
    fun of(episodes: List<EpisodeInfo>, progress: Map<String, PodcastProgress.Entry?>, downloaded: Set<String>): List<EpisodeInfo> {
        val heard = sieves.filter { it.howFar }
        val left = episodes.filter { episode ->
            val entry = progress[episode.id]
            val place = when {
                entry?.played == true -> null
                entry != null && entry.positionMs > 0 -> EpisodeSieve.IN_PROGRESS
                else -> EpisodeSieve.NOT_STARTED
            }
            (heard.isEmpty() || place in heard) && (EpisodeSieve.VIDEO !in sieves || episode.video) && (EpisodeSieve.DOWNLOADED !in sieves || episode.song.url in downloaded)
        }
        val sorted = when (order) {
            EpisodeOrder.ADDED -> left
            EpisodeOrder.RELEASED -> left.sortedByDescending { it.releaseDate }
            EpisodeOrder.SHOW -> left.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.showName })
        }
        return if (turned) sorted.asReversed() else sorted
    }

    companion object {
        /** Keeps a choice while its page is covered. */
        val Kept = Saver<EpisodeChoice, String>(
            save = { choice -> (listOf(choice.order.name, choice.turned.toString()) + choice.sieves.map { it.name }).joinToString(" ") },
            restore = { kept ->
                val words = kept.split(' ')
                EpisodeChoice(
                    sieves = EpisodeSieve.entries.filterTo(LinkedHashSet()) { it.name in words },
                    order = EpisodeOrder.entries.firstOrNull { it.name == words[0] } ?: EpisodeOrder.RELEASED,
                    turned = words.getOrNull(1) == "true",
                )
            },
        )
    }
}

/** Which episodes are listed and how they are sorted; a tap opens the sheet that changes it. */
@Composable
internal fun ChoiceLine(choice: EpisodeChoice, onClick: () -> Unit) = Row(
    Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = Lang.t("Filter and sort"), onClick = onClick).padding(start = 13.dp, end = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Icon(PodcastGlyphs.Choice, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(22.dp))
    Text(
        choice.line,
        color = ZiroTextPrimary,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 5.dp),
    )
}

/** The sheet "Filter and sort" of a list of episodes, which can be put into [orders]. Nothing changes before Save. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodeChoiceSheet(choice: EpisodeChoice, orders: List<EpisodeOrder>, onSave: (EpisodeChoice) -> Unit, onDismiss: () -> Unit) {
    var next by remember { mutableStateOf(choice) }
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ZiroSurface,
        shape = PlaylistSheetShape,
        dragHandle = { PlaylistSheetHandle() },
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SheetAction(Lang.t("Cancel"), ZiroTextPrimary, onClick = onDismiss)
                Text(
                    Lang.t("Filter and sort"),
                    color = ZiroTextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                SheetAction(Lang.t("Save"), ZiroRed, enabled = next != choice) {
                    onSave(next)
                    onDismiss()
                }
            }
            SheetHeading(Lang.t("Filters"))
            for (sieves in EpisodeSieve.entries.groupBy { it.howFar }.values) SievePills(sieves, next.sieves) { sieve ->
                next = next.copy(sieves = if (sieve in next.sieves) next.sieves - sieve else next.sieves + sieve)
            }
            SheetHeading(Lang.t("Sort"))
            for (order in orders) OrderRow(order, next.turned.takeIf { order == next.order }) {
                next = if (order == next.order) next.copy(turned = !next.turned) else next.copy(order = order, turned = false)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SievePills(sieves: List<EpisodeSieve>, chosen: Set<EpisodeSieve>, onChange: (EpisodeSieve) -> Unit) = FlowRow(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    for (sieve in sieves) {
        val on = sieve in chosen
        // The pill is 32 high, and its touch area takes in the space above and below it.
        Box(
            Modifier.toggleable(on, remember { MutableInteractionSource() }, indication = null, role = Role.Checkbox) { onChange(sieve) }.padding(vertical = 4.dp),
        ) {
            Box(
                Modifier.heightIn(min = 32.dp).clip(CircleShape).background(if (on) ZiroRed else ZiroTextPrimary.copy(alpha = 0.1f)).padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) { Text(Lang.t(sieve.label), color = if (on) onAccent() else ZiroTextPrimary, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1) }
        }
    }
}

/** An order of the list. The one that is used names its direction ([turned], null for the others), which another tap turns around. */
@Composable
private fun OrderRow(order: EpisodeOrder, turned: Boolean?, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .selectable(turned != null, remember { MutableInteractionSource() }, RowPress, role = Role.RadioButton, onClick = onClick)
        .padding(start = 28.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(Lang.t(order.label), color = ZiroTextPrimary, fontSize = 16.sp)
        if (turned != null) Text(Lang.t(if (turned) order.other else order.usual), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp)
    }
    if (turned != null) Icon(ArtistGlyphs.ArrowDown, contentDescription = null, tint = ZiroRed, modifier = Modifier.size(24.dp).rotate(if (turned) 180f else 0f))
}

@Composable
private fun SheetHeading(text: String) = Text(
    text,
    color = ZiroTextPrimary,
    fontSize = 19.sp,
    fontWeight = FontWeight.Bold,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 30.dp, bottom = 8.dp).semantics { heading() },
)

@Composable
private fun SheetAction(text: String, colour: Color, enabled: Boolean = true, onClick: () -> Unit) = Box(
    Modifier.heightIn(min = 48.dp).clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
    contentAlignment = Alignment.Center,
) { Text(text, color = if (enabled) colour else colour.copy(alpha = 0.4f), fontSize = 13.sp, fontWeight = FontWeight.Bold) }
