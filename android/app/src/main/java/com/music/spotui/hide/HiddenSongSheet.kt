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

package com.music.spotui.hide

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuScrim
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.theme.MenuSurface
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * The sheet after a song was hidden in a list made for the listener: it takes the choice back, or
 * asks not to suggest the song anywhere for 30 days. [HiddenSongSheetHost] draws it.
 */
internal object HiddenSongSheet {
    class Request(val list: String, val song: SongsModel)

    var request by mutableStateOf<Request?>(null)
        private set

    fun open(list: String, song: SongsModel) {
        request = Request(list, song)
    }

    fun close() {
        request = null
    }
}

/** Draws the sheet of [HiddenSongSheet]. Placed once in the App shell; the sheet closes when [route] changes. */
@Composable
internal fun HiddenSongSheetHost(route: String?) {
    DisposableEffect(route) { onDispose { HiddenSongSheet.close() } }
    val open = HiddenSongSheet.request ?: return
    key(open) { HiddenSongSheetContent(open) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HiddenSongSheetContent(open: HiddenSongSheet.Request) {
    val context = LocalContext.current
    AppModalBottomSheet(
        onDismissRequest = HiddenSongSheet::close,
        containerColor = MenuSurface,
        scrimColor = MenuScrim,
        shape = MenuSheetShape,
        dragHandle = { MenuSheetHandle() },
    ) {
        // On its side a phone is too low for the whole sheet when the text is large.
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth()) {
                ResilientArtworkImage(
                    url = open.song.coverUri,
                    compact = true,
                    modifier = Modifier.align(Alignment.TopCenter).size(48.dp).clip(RoundedCornerShape(4.dp)),
                )
                Text(
                    Lang.t("Undo"),
                    color = ZiroRed,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 8.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable(role = Role.Button) {
                            HiddenSongSheet.close()
                            HideActions.show(context, open.list, open.song)
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            Text(
                Lang.t("Song hidden in this playlist"),
                color = ZiroTextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            )
            HorizontalDivider(color = ZiroTextPrimary.copy(alpha = 0.14f))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(ZiroTextPrimary.copy(alpha = 0.1f))
                    .clickable(role = Role.Button) {
                        HiddenSongSheet.close()
                        HideActions.snooze(context, open.list, open.song)
                    }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Icon(MenuGlyphs.Moon, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(24.dp))
                Text(
                    Lang.t("Don't suggest this song anywhere for 30 days"),
                    color = ZiroTextPrimary,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Text(
                Lang.t("This will apply to personalized playlists and Home. It may take some time for your experience to update."),
                color = ZiroTextSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 28.dp),
            )
        }
    }
}
