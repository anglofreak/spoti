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
package com.music.spotui.tags

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOptionRow
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.NameSheet
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.theme.ZiroRed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The listener's tags with a check at those that [song] has, after a row that makes a new one. */
@Composable
fun SongTagsSheet(song: SongsModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val key = remember(song) { SongTags.keyOf(song) }
    val tags = remember { mutableStateMapOf<String, Boolean>() }
    var naming by remember { mutableStateOf(false) }
    LaunchedEffect(key) {
        tags.putAll(withContext(Dispatchers.IO) { SongTags.all(context).mapValues { (_, songs) -> key in songs } })
    }

    fun set(tag: String, on: Boolean) {
        val name = SongTags.nameOf(tags, tag)
        tags[name] = on
        SongTags.setLater(context, key, name, on)
    }

    if (naming) {
        NameSheet(Lang.t("New tag"), Lang.t("Create"), maxLength = SongTags.MAX_NAME, onSave = { set(it, true) }, onDismiss = { naming = false })
        return
    }
    OptionsMenuSheet(onDismiss = onDismiss, header = { MenuSheetHeader(song.coverUri, song.title, Lang.name(song.singer)) }) {
        MenuOptionRow(MenuGlyphs.Plus, Lang.t("New tag")) { naming = true }
        for ((tag, on) in tags.toSortedMap(String.CASE_INSENSITIVE_ORDER)) {
            MenuOptionRow(
                icon = MenuGlyphs.Tag,
                label = Lang.name(tag),
                tint = if (on) ZiroRed else null,
                trailing = if (on) { { Icon(PlaylistGlyphs.Check, Lang.t("Selected"), Modifier.size(22.dp), ZiroRed) } } else null,
            ) { set(tag, !on) }
        }
    }
}
