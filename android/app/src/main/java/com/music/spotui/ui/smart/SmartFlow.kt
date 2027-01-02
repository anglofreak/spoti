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

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.music.spotui.additions.LikedAdditions
import com.music.spotui.modes.AppModes
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlisttools.PlaylistTools
import com.music.spotui.queue.QueueTools
import com.music.spotui.smart.Criteria
import com.music.spotui.smart.CriteriaException
import com.music.spotui.smart.CriteriaJson
import com.music.spotui.smart.ReadyMade
import com.music.spotui.smart.SmartPlaylist
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.smart.SmartResults
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.NameSheet
import com.music.spotui.ui.create.BottomCardDialog
import com.music.spotui.ui.create.CardColor
import com.music.spotui.ui.create.MenuRow
import com.music.spotui.ui.create.NamePlaylistScreen
import com.music.spotui.ui.navigation.smartRoute
import com.music.spotui.ui.screens.LibraryPins
import com.music.spotui.ui.screens.LibraryUiItem
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The steps of working with smart playlists: choosing a ready-made one, editing rules, renaming,
 * saving as a normal playlist and deleting. Any page can start a step; [SmartFlowHost] draws it.
 */
object SmartFlow {
    internal sealed interface Step {
        /** Offers the ready-made ones and rules of one's own, for a list in the folder [folder]. Those about likes need [likes]. */
        class Choose(val folder: String, val likes: Boolean = true) : Step

        /** Edits the rules of [list], or those of a new one in [folder]. */
        class Edit(val list: SmartPlaylist?, val folder: String = "") : Step

        class Rename(val list: SmartPlaylist) : Step

        /** Makes a normal playlist of the songs that [list] has now. */
        class Save(val list: SmartPlaylist) : Step
    }

    internal var step by mutableStateOf<Step?>(null)

    /** Opens the choice from the Create sheet. */
    fun choose(folder: String?) {
        step = Step.Choose(folder.orEmpty())
    }

    /**
     * Opens the choice from the Library without an account. The other rows of the Create sheet make
     * something in the account, so there is no sheet before it.
     */
    fun chooseWithoutAccount(context: Context) {
        val app = context.applicationContext
        PlaylistEdit.inBackground { step = Step.Choose("", withContext(Dispatchers.IO) { likesExist(app) }) }
    }

    /** Stores a new smart playlist and shows its page. */
    internal fun create(context: Context, name: String, criteria: Criteria, folder: String, navController: NavController) =
        show(navController) { SmartPlaylists.create(context.applicationContext, name, criteria, folder) }

    /** Shows the page of a ready-made smart playlist, which is made at the first time. */
    internal fun openReady(context: Context, ready: ReadyMade, folder: String, navController: NavController) =
        show(navController) { SmartPlaylists.findOrCreate(context.applicationContext, Lang.t(ready.label), ready.criteria(), folder) }

    private fun show(navController: NavController, make: () -> SmartPlaylist?) {
        PlaylistEdit.inBackground {
            val made = withContext(Dispatchers.IO) { make() }
            if (made == null) AppNotice.error(Lang.t("Couldn't save the playlist")) else navController.navigate(smartRoute(made.id))
        }
    }

    internal fun change(context: Context, id: String, edit: (SmartPlaylist) -> SmartPlaylist) {
        val app = context.applicationContext
        PlaylistEdit.inBackground {
            val stored = withContext(Dispatchers.IO) { SmartPlaylists.update(app, id, edit) }
            if (!stored) AppNotice.error(Lang.t("Couldn't save the playlist"))
        }
    }

    /** Deletes [list] with its pin and offers to undo it. */
    internal fun delete(context: Context, list: SmartPlaylist) {
        val app = context.applicationContext
        val row = LibraryUiItem.Entry(list.entry())
        LibraryPins.ensure(app)
        val pinned = row.stableKey in LibraryPins.pinned
        PlaylistEdit.inBackground {
            val gone = withContext(Dispatchers.IO) { SmartPlaylists.delete(app, list.id) }
                ?: return@inBackground AppNotice.error(Lang.t("Couldn't delete this playlist"))
            LibraryPins.forget(app, row.stableKey)
            AppNotice.show(Lang.t("Playlist deleted"), AppNoticeKind.DELETED, UNDO_SHOWN_MS, Lang.t("Undo")) {
                PlaylistEdit.inBackground {
                    withContext(Dispatchers.IO) { SmartPlaylists.restore(app, gone) }
                    if (pinned && row.stableKey !in LibraryPins.pinned) LibraryPins.togglePin(app, row)
                }
            }
        }
    }

    /**
     * Makes a smart playlist of the file [uri] when that holds rules, as Navidrome writes them, and
     * calls [other] for every other file.
     */
    internal fun open(context: Context, uri: Uri, folder: String, navController: NavController, other: () -> Unit) {
        val app = context.applicationContext
        PlaylistEdit.inBackground {
            val text = withContext(Dispatchers.IO) { rulesIn(app, uri) }
            if (text == null) return@inBackground other()
            try {
                create(app, SmartFiles.nameIn(text) ?: Lang.t("Smart playlist"), CriteriaJson.read(text), folder, navController)
            } catch (_: CriteriaException) {
                AppNotice.error(Lang.t("Couldn't read this file."))
            }
        }
    }

    /** The text of the file when it begins as rules do. */
    private fun rulesIn(app: Context, uri: Uri): String? = runCatching {
        app.contentResolver.openInputStream(uri)?.use { SmartFiles.rules(it) }
    }.getOrNull()
}

/** Draws the open step of [SmartFlow]. Placed once at the root of the app. */
@Composable
fun SmartFlowHost(navController: NavController) {
    val step = SmartFlow.step ?: return
    val context = LocalContext.current
    val close = { if (SmartFlow.step === step) SmartFlow.step = null }
    when (step) {
        is SmartFlow.Step.Choose -> SmartChoice(
            ready = ReadyMade.entries.filter { step.likes || it != ReadyMade.FORGOTTEN_FAVORITES },
            onReady = { ready ->
                close()
                SmartFlow.openReady(context, ready, step.folder, navController)
            },
            onOwn = { SmartFlow.step = SmartFlow.Step.Edit(null, step.folder) },
            onDismiss = close,
        )
        is SmartFlow.Step.Edit -> SmartEditor(
            step.list,
            onSave = { name, criteria ->
                close()
                val list = step.list
                if (list == null) {
                    SmartFlow.create(context, name, criteria, step.folder, navController)
                } else {
                    SmartFlow.change(context, list.id) { it.copy(name = name, rules = CriteriaJson.write(criteria)) }
                }
            },
            onDismiss = close,
        )
        is SmartFlow.Step.Rename -> NameSheet(
            title = Lang.t("Rename"),
            action = Lang.t("Save"),
            maxLength = MAX_NAME,
            onSave = { name -> SmartFlow.change(context, step.list.id) { it.copy(name = name) } },
            onDismiss = close,
            initial = step.list.name,
            unchanged = step.list.name,
        )
        is SmartFlow.Step.Save -> SaveAsPlaylist(step.list, navController, close)
    }
}

/**
 * Whether a rule about liked songs can match anything: an account has Liked Songs, and without one
 * the songs of other engines can be liked. Blocking.
 */
internal fun likesExist(context: Context): Boolean {
    AppModes.ensure(context)
    return AppModes.state.value.spotify || LikedAdditions.exist(context)
}

/** How long a deletion can be undone, as long as the other messages with an Undo stay. */
private const val UNDO_SHOWN_MS = PlaylistEdit.UNDO_MS - 1_500L

/** The longest name, as for playlists. */
internal const val MAX_NAME = 100

/** The ready-made smart playlists and rules of one's own, in the look of the Create sheet. */
@Composable
internal fun SmartChoice(ready: List<ReadyMade>, onReady: (ReadyMade) -> Unit, onOwn: () -> Unit, onDismiss: () -> Unit) {
    BottomCardDialog(containerColor = CardColor, shadowElevation = 28.dp, onDismiss = onDismiss) { close ->
        for (one in ready) {
            val (icon, detail) = lookOf(one)
            MenuRow(title = Lang.t(one.label), subtitle = Lang.t(detail), icon = { CardGlyph(icon) }, onClick = { close { onReady(one) } })
        }
        MenuRow(
            title = Lang.t("Your own rules"),
            subtitle = Lang.t(if (ReadyMade.FORGOTTEN_FAVORITES in ready) "Likes, plays, tags and more" else "Plays, tags and more"),
            icon = { CardGlyph(MenuGlyphs.Sliders) },
            onClick = { close(onOwn) },
        )
    }
}

private fun lookOf(ready: ReadyMade): Pair<ImageVector, String> = when (ready) {
    ReadyMade.TOP_PLAYED -> SmartGlyphs.Bars to "The songs you play most"
    ReadyMade.RECENTLY_PLAYED -> SmartGlyphs.Clock to "The songs you played last"
    ReadyMade.FORGOTTEN_FAVORITES -> SmartGlyphs.HeartAgain to "Liked songs you haven't played lately"
    ReadyMade.NEW_GEMS -> SmartGlyphs.Gem to "New songs you've barely played"
}

/** A mark in the round field of a row of the Create sheet. */
@Composable
internal fun CardGlyph(icon: ImageVector) = Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))

/** Reads the songs of [list], asks for the name and fills the new playlist of the account, as merging does. */
@Composable
private fun SaveAsPlaylist(list: SmartPlaylist, navController: NavController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var songs by remember { mutableStateOf<QueueTools.SaveableQueue?>(null) }
    LaunchedEffect(list.id) {
        val found = QueueTools.saveableForPlaylist(SmartResults.find(context, list))
        when {
            found.isEmpty -> AppNotice.warning(Lang.t("No songs yet"))
            found.size > PlaylistTools.MAX_SONGS -> AppNotice.error(Lang.t("Too many songs for one playlist"))
            else -> songs = found
        }
        if (songs == null) onDismiss()
    }
    songs?.let { found ->
        NamePlaylistScreen(
            initial = list.name,
            onCreated = { id, name ->
                onDismiss()
                QueueTools.fillNewPlaylist(context, found, id, name, own = true)
                navController.navigate(com.music.spotui.ui.navigation.playlistRoute(id, name))
            },
            onDismiss = onDismiss,
            own = true,
        )
    }
}
