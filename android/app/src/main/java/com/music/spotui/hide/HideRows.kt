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

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOptionRow
import com.music.spotui.ui.theme.ZiroTextPrimary

/** How much light a hidden row keeps, and how long it takes to fade, as in the official app. */
private const val HIDDEN_LIGHT = 1f / 3f
private const val FADE_MS = 170

/** The ids of the songs hidden in [list], followed while the page is shown. */
@Composable
internal fun rememberHiddenSongs(list: String): Set<String> {
    val chosen by ChoiceStore.now.collectAsState()
    return if (list.isEmpty()) emptySet() else chosen.hidden[list].orEmpty()
}

/** The fading of one row. Nothing is kept or run for a row that was never hidden. */
internal class HiddenFade(private val amount: State<Float>?) {
    val content: Modifier = if (amount == null) Modifier else Modifier.graphicsLayer { alpha = 1f - amount.value * (1f - HIDDEN_LIGHT) }
    val mark: Modifier = if (amount == null) Modifier else Modifier.graphicsLayer { alpha = amount.value }

    companion object {
        val NONE = HiddenFade(null)
    }
}

/** Fades a row that is [hidden]; one that is hidden when it first appears starts faded. */
@Composable
internal fun rememberHiddenFade(hidden: Boolean): HiddenFade {
    // Whether it was hidden when it appeared, and whether it was since then.
    val was = remember { booleanArrayOf(hidden, hidden) }
    if (hidden) was[1] = true
    if (!was[1]) return HiddenFade.NONE
    val amount = remember { Animatable(if (was[0]) 1f else 0f) }
    LaunchedEffect(amount, hidden) { amount.animateTo(if (hidden) 1f else 0f, tween(FADE_MS)) }
    return remember(amount) { HiddenFade(amount.asState()) }
}

/** The circle with a bar in a hidden row. A tap shows the song [title] again. */
@Composable
internal fun HiddenMark(title: String, fade: HiddenFade, onShow: () -> Unit) {
    Icon(
        MenuGlyphs.MinusCircle,
        contentDescription = Lang.format("{} is hidden", title),
        tint = ZiroTextPrimary,
        modifier = Modifier
            .size(44.dp)
            .then(fade.mark)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = Lang.t("Show"), role = Role.Button, onClick = onShow)
            .padding(10.dp),
    )
}

/** The menu row that hides [song] in [list] or shows it there again; none when it cannot be hidden. [name] is the list's name. */
@Composable
internal fun HideRow(list: String, song: SongsModel, name: String, onDismiss: () -> Unit) {
    if (list.isEmpty() || !HiddenSongs.canHide(song)) return
    val context = LocalContext.current
    val hidden = song.spotifyTrackId in rememberHiddenSongs(list)
    val album = list.startsWith(HiddenSongs.ALBUM)
    val label = when {
        hidden -> if (album) "Show in this album" else "Show in this playlist"
        else -> if (album) "Hide in this album" else "Hide in this playlist"
    }
    MenuOptionRow(if (hidden) MenuGlyphs.Eye else MenuGlyphs.Cross, Lang.t(label)) {
        onDismiss()
        if (hidden) HideActions.show(context, list, song) else HideActions.hide(context, list, song, name)
    }
}

/** The menu row that leaves the song [trackId] out of the taste profile, or takes it in again. */
@Composable
internal fun TasteRow(trackId: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val address = HiddenSongs.TRACK + trackId
    val chosen by ChoiceStore.now.collectAsState()
    val excluded = address in chosen.excluded
    MenuOptionRow(
        if (excluded) MenuGlyphs.PlusCircle else MenuGlyphs.CrossCircle,
        Lang.t(if (excluded) "Include track in your taste profile" else "Exclude track from your taste profile"),
    ) {
        onDismiss()
        HideActions.exclude(context, address, !excluded)
    }
}
