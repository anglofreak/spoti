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
package com.music.spotui.update

import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.music.spotui.R
import com.music.spotui.stream.Lang

/** The page of the project on Buy Me a Coffee, also linked in Settings, About. */
internal const val COFFEE_URL = "https://buymeacoffee.com/obeliskbots"

private val CoffeeYellow = Color(0xFFFFDD00)
private val Gold = Brush.horizontalGradient(listOf(Color(0xFFFFE28A), Color(0xFFF2B632)))
private val Lavender = Brush.horizontalGradient(listOf(Color(0xFFB79CF7), Color(0xFFDCCBFF)))
private val OnGold = Color(0xFF3A2900)
private val OnLavender = Color(0xFF26124F)

/** Opens [page] in the browser; on a device without one nothing happens. */
private fun Context.openPage(page: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, page.toUri())) }
}

/** Two supporters of the project side by side, and between them the mark of Buy Me a Coffee, which opens the page of the project there. */
@Composable
internal fun Supporters(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // Who stands left and right is fixed, also in languages that are read from right to left.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier.widthIn(max = 480.dp).fillMaxWidth().height(76.dp), Alignment.Center) {
            Row(Modifier.fillMaxWidth().fillMaxHeight()) {
                Half("Jordan", "https://github.com/jo2dan94", R.drawable.thanks_jordan, Gold, OnGold, true, Modifier.weight(1f))
                Half("NiNi", "https://github.com/kyninie", R.drawable.thanks_nini, Lavender, OnLavender, false, Modifier.weight(1f))
            }
            Box(
                Modifier.size(44.dp).shadow(6.dp, CircleShape).background(CoffeeYellow, CircleShape).focusProperties { canFocus = false }
                    .clickable(role = Role.Button) { context.openPage(COFFEE_URL) },
                Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_buymeacoffee), Lang.name("Buy Me a Coffee"), Modifier.size(26.dp), Color.Black)
            }
        }
    }
}

/** One supporter: the picture at the outer edge, the name beside it. A tap opens the profile. */
@Composable
private fun Half(name: String, page: String, @DrawableRes picture: Int, fill: Brush, ink: Color, left: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val shape = if (left) RoundedCornerShape(topStart = 38.dp, bottomStart = 38.dp) else RoundedCornerShape(topEnd = 38.dp, bottomEnd = 38.dp)
    val align = if (left) TextAlign.Start else TextAlign.End
    // The color reaches the middle; the part that can be tapped ends at the mark.
    Box(modifier.fillMaxHeight().clip(shape).background(fill).padding(start = if (left) 0.dp else 22.dp, end = if (left) 22.dp else 0.dp)) {
        Row(
            // A remote control or keyboard keeps its place in the page below.
            Modifier.fillMaxSize().focusProperties { canFocus = false }.clickable(role = Role.Button) { context.openPage(page) }
                .padding(start = if (left) 10.dp else 4.dp, end = if (left) 4.dp else 10.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            if (left) Picture(picture)
            // One line at every width and text size: the name gets smaller instead of being cut.
            BasicText(
                Lang.name(name), Modifier.weight(1f), LocalTextStyle.current.merge(color = ink, fontWeight = FontWeight.Black, textAlign = align),
                maxLines = 1, autoSize = TextAutoSize.StepBased(8.sp, 19.sp, 0.5.sp),
            )
            if (!left) Picture(picture)
        }
    }
}

@Composable
private fun Picture(@DrawableRes picture: Int) {
    Image(painterResource(picture), null, Modifier.size(56.dp).border(2.5.dp, Color.White, CircleShape).padding(2.5.dp).clip(CircleShape))
}
