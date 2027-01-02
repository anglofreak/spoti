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

package com.music.spotui.ui.components

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.play.LikeBus
import com.music.spotui.playlistedit.rememberAdded
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * The save mark of a track row: a check while the song is in Liked Songs or in a playlist of the
 * listener, a plus otherwise. A tap saves the song and shows where it is saved, as every save
 * button does ([SaveSheet]). What cannot be a liked song has no mark ([SaveSheet.canSave]).
 */
@Composable
fun SavedInTrackControl(song: SongsModel, context: Context) {
    if (SaveSheet.canSave(song.url)) TrackSaveMark(song, context, rememberIsAdded(song, context))
}

/** The check of an added song, for lists whose other songs have no mark. */
@Composable
internal fun AddedMark(song: SongsModel) {
    val context = LocalContext.current
    if (SaveSheet.canSave(song.url) && rememberIsAdded(song, context)) TrackSaveMark(song, context, added = true)
}

@Composable
private fun TrackSaveMark(song: SongsModel, context: Context, added: Boolean) {
    val view = LocalView.current
    SaveButton(saved = added, item = song.id, size = 20.dp, touch = 40.dp, off = ZiroTextSecondary) { SaveSheet.tap(context, view, song) }
}

@Composable
private fun rememberIsAdded(song: SongsModel, context: Context): Boolean {
    val liked = remember(song.id) {
        mutableStateOf(LikeBus.expect(context, song.id.toString())).also { LikeBus.bind(it) }
    }
    return rememberAdded(song.spotifyTrackId, liked.value)
}
