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
package com.music.spotui.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.library.FolderTree
import com.music.spotui.library.LibraryFolder
import com.music.spotui.library.LibraryFolders
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MenuOptionRow
import com.music.spotui.ui.components.MenuOptionRows
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.components.NameSheet
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.components.folderCountText
import com.music.spotui.ui.smart.rememberSmartPlaylists
import com.music.spotui.ui.smart.with
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** The longest name a folder can be given here, as for playlists. */
private const val MAX_NAME = 100

/**
 * The steps of working with Library folders: a folder's menu, naming a new or an existing folder,
 * choosing the folder a playlist or folder moves to, and deleting a folder. Any screen can start a
 * step; [FolderFlowHost] draws it.
 */
object FolderFlow {
    internal sealed interface Step {
        class Options(val id: String, val onPage: Boolean, val onReorder: (() -> Unit)?) : Step

        /** Names the folder [id], or a new one when it is null, holding [inside] and placed in [into]. */
        class Name(val id: String?, val inside: List<String> = emptyList(), val into: String? = null, val takes: String? = null) : Step

        /** Moves the playlist [playlist] or the folder [folder], called [title]. */
        class Move(val playlist: String?, val folder: String?, val title: String) : Step

        class Delete(val id: String) : Step
    }

    internal var step by mutableStateOf<Step?>(null)

    /**
     * Opens the menu of the folder [id]. Its own page passes [onPage], which leaves out the pin;
     * the Library passes [onReorder] for its own reordering.
     */
    fun options(id: String, onPage: Boolean = false, onReorder: (() -> Unit)? = null) {
        step = Step.Options(id, onPage, onReorder)
    }

    /** Asks for the name of a new folder, placed in the folder [into] or at the top level. */
    fun newFolder(into: String? = null) {
        step = Step.Name(null, into = into)
    }

    /** Asks which folder the playlist [id], called [title], should move to. */
    fun movePlaylist(id: String, title: String) {
        step = Step.Move(id, null, title)
    }
}

/** Draws the open step of [FolderFlow]. Placed once in the App shell. */
@Composable
fun FolderFlowHost() {
    val step = FolderFlow.step ?: return
    val context = LocalContext.current
    val folders = LibraryFolders.tree
    val smart = rememberSmartPlaylists()
    val tree = remember(folders, smart) { folders.with(smart) }
    val close = { if (FolderFlow.step === step) FolderFlow.step = null }
    // The folders are needed even when no Library page has read them yet.
    LaunchedEffect(Unit) { LibraryFolders.open(context) }
    key(step) {
        when (step) {
            is FolderFlow.Step.Options -> tree.folder(step.id)?.let { FolderOptions(it, step, close) }
            is FolderFlow.Step.Name -> FolderNameSheet(tree.folder(step.id), step, close)
            is FolderFlow.Step.Move -> MoveSheet(tree, step, close)
            is FolderFlow.Step.Delete -> tree.folder(step.id)?.let { DeleteFolderDialog(it, close) }
        }
    }
}

@Composable
private fun FolderOptions(folder: LibraryFolder, step: FolderFlow.Step.Options, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val item = LibraryUiItem.Folder(folder)
    val options = buildList {
        if (!step.onPage) {
            val pinned = isPinnedItem(item)
            add(
                MenuOption(MenuGlyphs.Pin, Lang.t(if (pinned) "Unpin folder" else "Pin folder"), tint = if (pinned) ZiroRed else null) {
                    LibraryPins.togglePin(context, item)
                },
            )
        }
        add(MenuOption(MenuGlyphs.Folder, Lang.t("Move to folder")) {
            FolderFlow.step = FolderFlow.Step.Move(null, folder.id, folder.name)
        })
        add(MenuOption(MenuGlyphs.Pencil, Lang.t("Rename folder")) { FolderFlow.step = FolderFlow.Step.Name(folder.id) })
        add(MenuOption(MenuGlyphs.Trash, Lang.t("Delete folder")) { FolderFlow.step = FolderFlow.Step.Delete(folder.id) })
        step.onReorder?.let { add(MenuOption(MenuGlyphs.Sort, Lang.t("Reorder"), onClick = it)) }
    }
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = "",
                title = folder.name,
                subtitle = folderCountText(folder),
                artwork = { LibraryArtwork(item, Modifier.fillMaxSize(), 3.dp, glyphSize = 20.dp) },
            )
        },
    ) {
        MenuOptionRows(options, onDismiss)
    }
}

/** Names a new folder, or the existing [folder]. */
@Composable
private fun FolderNameSheet(folder: LibraryFolder?, step: FolderFlow.Step.Name, onDismiss: () -> Unit) {
    val context = LocalContext.current
    NameSheet(
        title = Lang.t(if (step.id == null) "New folder" else "Rename folder"),
        action = Lang.t(if (step.id == null) "Create" else "Save"),
        maxLength = MAX_NAME,
        onSave = { name ->
            if (step.id != null) {
                LibraryFolders.rename(context, step.id, name)
            } else {
                val made = LibraryFolders.create(context, name, step.inside, step.into)
                step.takes?.let { LibraryFolders.moveFolder(context, it, made) }
            }
        },
        onDismiss = onDismiss,
        initial = folder?.name ?: Lang.t("New folder"),
        unchanged = folder?.name,
    )
}

/** Lists the folders a playlist or folder can move to, after a row that makes a new one. */
@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
private fun MoveSheet(tree: FolderTree, step: FolderFlow.Step.Move, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val current = if (step.playlist != null) tree.folderOf(step.playlist)?.id else tree.folder(step.folder)?.parent
    val targets = remember(tree, step) { moveTargets(tree, current, step.folder) }

    fun move(into: LibraryFolder?) {
        onDismiss()
        if (step.playlist != null) LibraryFolders.movePlaylist(context, step.playlist, into?.id)
        step.folder?.let { LibraryFolders.moveFolder(context, it, into?.id) }
    }

    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurface,
        shape = MenuSheetShape,
        dragHandle = { MenuSheetHandle() },
    ) {
        Box(Modifier.fillMaxWidth().padding(bottom = 12.dp), contentAlignment = Alignment.Center) {
            Text(Lang.t("Move to folder"), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp).navigationBarsPadding()) {
            item(key = "new") {
                MenuOptionRow(MenuGlyphs.Plus, Lang.t("Create new folder")) {
                    onDismiss()
                    FolderFlow.step = FolderFlow.Step.Name(
                        null,
                        inside = listOfNotNull(step.playlist),
                        takes = step.folder,
                    )
                }
            }
            if (current != null) {
                item(key = "out") {
                    MenuOptionRow(MenuGlyphs.MinusCircle, Lang.t("Move to Your Library")) { move(null) }
                }
            }
            items(targets, key = { it.first.id }) { (folder, depth) ->
                Row(Modifier.padding(start = (16 * depth.coerceAtMost(4)).dp)) {
                    MenuOptionRow(MenuGlyphs.Folder, folder.name) { move(folder) }
                }
            }
        }
    }
}

/**
 * The folders something in [current] can move to, each with how deep it lies: every folder but the
 * one it is in, and, for a folder [moving], not itself or the folders inside it.
 */
internal fun moveTargets(tree: FolderTree, current: String?, moving: String?): List<Pair<LibraryFolder, Int>> =
    tree.folders
        .filter { it.id != current && (moving == null || !tree.isWithin(it.id, moving)) }
        .map { folder -> folder to generateSequence(tree.folder(folder.parent)) { tree.folder(it.parent) }.count() }

/** Asks before a folder is deleted, and whether what is in it goes too. */
@Composable
private fun DeleteFolderDialog(folder: LibraryFolder, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val empty = folder.playlists.isEmpty() && folder.folders.isEmpty()

    fun delete(everything: Boolean) {
        onDismiss()
        LibraryPins.forget(context, LibraryUiItem.Folder(folder).stableKey)
        if (everything) LibraryFolders.deleteAll(context, folder.id) else LibraryFolders.dissolve(context, folder.id)
    }

    // Deleting the contents as well is asked about once more, because it cannot be undone.
    var everything by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurfaceRaised,
        title = {
            Text(Lang.t(if (everything) "Delete everything" else "Delete folder"), color = ZiroTextPrimary, fontWeight = FontWeight.Bold)
        },
        text = {
            Text(
                when {
                    everything -> Lang.t("Are you sure you want to delete everything? This can't be undone.")
                    empty -> Lang.format("{} will be deleted.", folder.name)
                    else -> Lang.format("{} will be deleted. All playlists and folders inside will be kept in Your Library.", folder.name)
                },
                color = ZiroTextSecondary,
            )
        },
        confirmButton = {
            if (everything || empty) {
                Row {
                    TextButton(onClick = onDismiss) { Text(Lang.t("Cancel"), color = ZiroTextPrimary) }
                    TextButton(onClick = { delete(everything) }) {
                        Text(Lang.t("Delete"), color = ZiroRed, fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { delete(everything = false) }) {
                        Text(Lang.t("OK"), color = ZiroRed, fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = { everything = true }) { Text(Lang.t("Delete everything"), color = ZiroTextPrimary) }
                    TextButton(onClick = onDismiss) { Text(Lang.t("Cancel"), color = ZiroTextPrimary) }
                }
            }
        },
    )
}
