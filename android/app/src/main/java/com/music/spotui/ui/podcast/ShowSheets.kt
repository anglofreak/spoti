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

package com.music.spotui.ui.podcast

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.codes.SpotifyCodeState
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MenuOptionRows
import com.music.spotui.ui.components.MenuScrim
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.theme.MenuSurface
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary

/** The sheet "Filter and sort" of a show's episodes. A choice takes effect at once and closes the sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodeOrderSheet(
    filter: EpisodeFilter,
    sort: EpisodeSort,
    onFilter: (EpisodeFilter) -> Unit,
    onSort: (EpisodeSort) -> Unit,
    onDismiss: () -> Unit,
) = AppModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    containerColor = MenuSurface,
    scrimColor = MenuScrim,
    shape = MenuSheetShape,
    dragHandle = { MenuSheetHandle() },
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        Text(
            Lang.t("Filter and sort"),
            color = ZiroTextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp).semantics { heading() },
        )
        HorizontalDivider(color = ZiroTextPrimary.copy(alpha = 0.14f))
        SheetHeading("Filter")
        for (choice in EpisodeFilter.entries) ChoiceRow(choice.label, choice == filter) {
            onFilter(choice)
            onDismiss()
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = ZiroTextPrimary.copy(alpha = 0.14f))
        SheetHeading("Sort by")
        for (choice in EpisodeSort.entries) ChoiceRow(choice.label, choice == sort) {
            onSort(choice)
            onDismiss()
        }
    }
}

@Composable
private fun SheetHeading(text: String) = Text(
    Lang.t(text),
    color = ZiroTextPrimary,
    fontSize = 19.sp,
    fontWeight = FontWeight.Bold,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp).semantics { heading() },
)

@Composable
private fun ColumnScope.ChoiceRow(label: String, chosen: Boolean, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .selectable(chosen, remember { MutableInteractionSource() }, RowPress, role = Role.RadioButton, onClick = onClick)
        .padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(Lang.t(label), color = ZiroTextPrimary, fontSize = 16.sp, modifier = Modifier.weight(1f))
    if (chosen) Icon(ArtistGlyphs.Check, contentDescription = null, tint = ZiroRed, modifier = Modifier.size(24.dp))
}

/** The menu of a show. */
@Composable
internal fun ShowMenuSheet(show: ShowInfo, account: Boolean, following: Boolean, onShare: () -> Unit, onFollow: () -> Unit, onDismiss: () -> Unit) {
    OptionsMenuSheet(onDismiss, header = { MenuSheetHeader(show.cover, show.name, Lang.name(show.publisher)) }) {
        MenuOptionRows(
            buildList {
                add(MenuOption(MenuGlyphs.Share, Lang.t("Share"), onClick = onShare))
                if (account) {
                    add(
                        MenuOption(
                            if (following) MenuGlyphs.Checked else MenuGlyphs.Plus,
                            Lang.t(if (following) "Following" else "Follow"),
                            tint = if (following) ZiroRed else null,
                            onClick = onFollow,
                        ),
                    )
                }
                add(MenuOption(MenuGlyphs.Code, Lang.t("Show Spotify Code")) { SpotifyCodeState.show("spotify:show:${show.id}", show.name, show.publisher, show.cover) })
            },
            onDismiss,
        )
    }
}
