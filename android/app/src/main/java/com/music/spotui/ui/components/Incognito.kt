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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.MenuSurface
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** Stands in place of the account's picture while the listener is incognito. */
@Composable
internal fun IncognitoMark(size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(ZiroSurfaceRaised), contentAlignment = Alignment.Center) {
        Icon(MenuGlyphs.Incognito, contentDescription = Lang.t("Incognito"), tint = ZiroTextPrimary, modifier = Modifier.size(size * 0.64f))
    }
}

/** What the listener is told when Incognito begins: what is left out until it ends, and what is not. */
@Composable
internal fun IncognitoDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MenuSurface,
        iconContentColor = ZiroTextPrimary,
        titleContentColor = ZiroTextPrimary,
        textContentColor = ZiroTextSecondary,
        icon = { Icon(MenuGlyphs.Incognito, contentDescription = null, modifier = Modifier.size(56.dp)) },
        title = { Text(Lang.t("You're incognito")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Point("eyeoff", Lang.t("What you play and search isn't saved"))
                Point("spark", Lang.t("Replay and your DJ don't learn from it"))
                Point("chart", Lang.t("Plays aren't counted or scrobbled"))
                Point("device", Lang.t("Spotify Connect is off"))
                Point("heart", Lang.t("Likes, playlists and downloads are kept"))
                Point("timer", Lang.t("Turns off after 6 hours"))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(Lang.t("Got it"), color = ZiroRed, fontWeight = FontWeight.Bold) }
        },
    )
}

@Composable
private fun Point(icon: String, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        LineIcon(icon, ZiroTextPrimary, 22.dp)
        Text(text, fontSize = 15.sp, lineHeight = 20.sp)
    }
}
