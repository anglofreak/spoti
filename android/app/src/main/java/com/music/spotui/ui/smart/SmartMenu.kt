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
package com.music.spotui.ui.smart

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.music.spotui.modes.AppModes
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.playlisttools.PlaylistTools
import com.music.spotui.playlisttools.ToolList
import com.music.spotui.smart.SmartPlaylist
import com.music.spotui.smart.SmartResults
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MenuOptionRows
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.screens.FolderFlow
import com.music.spotui.ui.screens.LibraryArtwork
import com.music.spotui.ui.screens.LibraryPins
import com.music.spotui.ui.screens.LibraryUiItem
import com.music.spotui.ui.screens.isPinnedItem
import com.music.spotui.ui.theme.ZiroRed

/** What can be done with [list], on its page and in the Library. [onReorder] is given where the row can be moved. */
@Composable
internal fun smartOptions(list: SmartPlaylist, onReorder: (() -> Unit)? = null): List<MenuOption> {
    val context = LocalContext.current
    val row = LibraryUiItem.Entry(list.entry())
    val pinned = isPinnedItem(row)
    val account = AppModes.state.collectAsState().value.spotify
    return buildList {
        add(MenuOption(MenuGlyphs.Sliders, Lang.t("Edit rules")) { SmartFlow.step = SmartFlow.Step.Edit(list) })
        add(MenuOption(MenuGlyphs.Pencil, Lang.t("Rename")) { SmartFlow.step = SmartFlow.Step.Rename(list) })
        // A normal playlist and the folders lie in the account.
        if (account) add(MenuOption(MenuGlyphs.Notes, Lang.t("Save as playlist")) { SmartFlow.step = SmartFlow.Step.Save(list) })
        add(PlaylistTools.exportOption(ToolList(list.id, list.name, PlaylistEditLogic.serviceCover(list.cover))))
        // The Library without an account has no pins.
        if (account) add(MenuOption(MenuGlyphs.Pin, Lang.t(if (pinned) "Unpin playlist" else "Pin playlist"), tint = if (pinned) ZiroRed else null) {
            LibraryPins.togglePin(context, row)
        })
        if (onReorder != null) add(MenuOption(MenuGlyphs.Sort, Lang.t("Reorder"), close = false, onClick = onReorder))
        if (account) add(MenuOption(MenuGlyphs.Folder, Lang.t("Move to folder")) { FolderFlow.movePlaylist(list.id, list.name) })
        add(MenuOption(MenuGlyphs.Trash, Lang.t("Delete playlist")) { SmartFlow.delete(context, list) })
    }
}

/** The long-press menu of a smart playlist in the Library, in the look and order of the other rows' menus. */
@Composable
internal fun SmartItemSheet(item: LibraryUiItem.Entry, list: SmartPlaylist, onReorder: (() -> Unit)?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val download = MenuOption(MenuGlyphs.Download, Lang.t("Download")) {
        PlaylistEdit.inBackground { DownloadPanel.show(context, SmartResults.find(context, list), null, title = list.name) }
    }
    val options = listOf(download) + smartOptions(list, onReorder)
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = item.value.coverUri,
                title = item.title,
                subtitle = item.subtitle,
                artwork = { LibraryArtwork(item, Modifier.fillMaxSize(), 3.dp, glyphSize = 22.dp) },
            )
        },
    ) {
        MenuOptionRows(options, onDismiss)
    }
}
