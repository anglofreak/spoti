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

package com.music.spotui.ui.artist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuScrim
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.MenuSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.viewmodel.ArtistViewModel
import com.music.spotui.ui.window.insidePage
import com.music.spotui.update.CatalogUnavailable
import com.music.spotui.update.RefreshCatalogOnConnectionChange

/**
 * A page that belongs to an artist's page: a bar with Back and the artist's name, and the [content]
 * below it. The bar is a plain one, without a surface of its own, when it has an [end].
 */
@Composable
internal fun SubPage(
    navController: NavController,
    name: String,
    overview: Response<ArtistOverviewModel>,
    model: ArtistViewModel,
    artistId: String,
    end: (@Composable (ArtistOverviewModel) -> Unit)? = null,
    content: @Composable (ArtistOverviewModel) -> Unit,
) {
    val status = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
    Column(Modifier.fillMaxSize().themedBackground(AppBackground)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().then(if (end == null) Modifier.themedBackground(ZiroSurfaceRaised) else Modifier).insidePage().padding(top = status).height(BarHeight).padding(horizontal = 4.dp),
        ) {
            MarkButton(ArtistGlyphs.Back, "Back", { navController.navigateUp() }, tint = ZiroTextPrimary)
            Text(
                Lang.name((overview as? Response.Success)?.data?.name?.ifBlank { null } ?: name),
                color = ZiroTextPrimary,
                fontSize = 16.sp,
                fontWeight = if (end == null) FontWeight.Bold else FontWeight.Normal,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Box(Modifier.size(TouchHeight)) { if (end != null && overview is Response.Success) end(overview.data) }
        }
        Box(Modifier.fillMaxSize()) {
            when (overview) {
                is Response.Success -> content(overview.data)
                is Response.Error -> {
                    val reload = { model.reloadArtistOverview(name, artistId) }
                    RefreshCatalogOnConnectionChange(reload)
                    CatalogUnavailable("Couldn't load this artist", Modifier.fillMaxSize(), reload)
                }
                else -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), color = ZiroRed, strokeWidth = 3.dp)
            }
        }
    }
}

/** What the badge of an artist stands for. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BadgeSheet(onDismiss: () -> Unit) {
    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = MenuSurface, scrimColor = Color.Black.copy(alpha = 0.5f), shape = MenuSheetShape, dragHandle = { MenuSheetHandle(below = 26.dp) }) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 40.dp)) {
            Text(
                "Artist badges",
                color = ZiroTextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            )
            Column(Modifier.fillMaxWidth().themedBackground(ZiroSurfaceRaised, RoundedCornerShape(8.dp)).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    VerifiedMark(size = 16.dp, label = null)
                    Text("Verified by Spotify", color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp))
                }
                Text(
                    "This artist has grown an active fanbase to be eligible for review and has met Spotify’s criteria for profile authenticity.",
                    color = PageGrey,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** One choice of a [ChoiceSheet]. [end] is the mark of a chosen one, and [turned] whether it points the other way. */
internal class Choice(
    val label: String,
    val chosen: Boolean,
    val count: Int? = null,
    val icon: ImageVector? = null,
    val end: ImageVector = if (icon == null) ArtistGlyphs.Check else ArtistGlyphs.CheckSmall,
    val turned: Boolean = false,
    val onClick: () -> Unit,
)

/** A sheet that asks for one of [choices], with its [title] in small letters and Cancel at its end. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChoiceSheet(title: String, choices: List<Choice>, onDismiss: () -> Unit) {
    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = MenuSurface, scrimColor = MenuScrim, shape = MenuSheetShape, dragHandle = { MenuSheetHandle(below = 23.3.dp) }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(title, color = PageGrey, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
            choices.forEach { ChoiceRow(it) }
            Text(
                "Cancel",
                color = PageGrey,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button, onClick = onDismiss).padding(top = 27.dp, bottom = 30.6.dp),
            )
        }
    }
}

@Composable
private fun ColumnScope.ChoiceRow(choice: Choice) {
    val color = if (choice.chosen) ZiroRed else ZiroTextPrimary
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.4.dp)
            .semantics { selected = choice.chosen }
            .clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button, onClick = choice.onClick)
            .padding(horizontal = 16.dp),
    ) {
        if (choice.icon != null) {
            Icon(choice.icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(16.dp))
        }
        Text(
            buildAnnotatedString {
                append(Lang.t(choice.label))
                if (choice.count != null) withStyle(SpanStyle(color = PageGrey)) { append(" (${choice.count})") }
            },
            color = color,
            fontSize = 16.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (choice.chosen) {
            Icon(choice.end, contentDescription = null, tint = ZiroRed, modifier = Modifier.size(if (choice.end === ArtistGlyphs.CheckSmall) 16.dp else 24.dp).graphicsLayer { rotationZ = if (choice.turned) 180f else 0f })
        }
    }
}
