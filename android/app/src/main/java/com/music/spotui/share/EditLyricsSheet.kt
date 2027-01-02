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
package com.music.spotui.share

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.lyrics.studio.StudioLine
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.shrinkingTap
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * Picks the colour of the Lyrics card and up to five consecutive lines for it. The [card] is shown above them, or beside
 * them on a phone held sideways, as it will be shared.
 */
@Composable
internal fun EditLyricsPanel(
    sungLines: List<StudioLine>,
    selectedRange: IntRange,
    lineFont: FontFamily,
    card: Bitmap?,
    colors: List<Int>,
    color: Int,
    sideways: Boolean,
    onColor: (Int) -> Unit,
    onSelect: (IntRange) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = selectedRange.first.coerceIn(0, (sungLines.size - 1).coerceAtLeast(0)),
    )
    Column(modifier.fillMaxWidth().navigationBarsPadding()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .shrinkingTap(onClick = onDone)
                    .semantics { contentDescription = Lang.t("Back") },
            ) {
                LineIcon("back", ZiroTextPrimary, 22.dp)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = Lang.t("Edit lyrics"),
                color = ZiroTextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .shrinkingTap(0.95f, onClick = onDone)
                    .heightIn(min = 36.dp)
                    .clip(CircleShape)
                    .background(ZiroRed)
                    .padding(horizontal = 18.dp, vertical = 7.dp),
            ) {
                Text(
                    text = Lang.t("Done"),
                    color = onAccent(),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
        val preview: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 24.dp)) {
                ShareCard(card, Color(color), Modifier.size(if (sideways) 170.dp else 230.dp))
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    colors.forEach { Swatch(it == color, Modifier.background(Color(it)), onClick = { onColor(it) }) }
                }
                Spacer(Modifier.height(14.dp))
            }
        }
        if (!sideways) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { preview() }
            HorizontalDivider(color = ZiroTextPrimary.copy(alpha = 0.12f))
        }
        Row(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            if (sideways) preview()
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                itemsIndexed(sungLines) { index, line ->
                    val isSelected = index in selectedRange
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .shrinkingTap(0.97f, role = Role.Checkbox) { onSelect(LyricSelection.toggle(selectedRange, index, sungLines.size)) }
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) ZiroRed.copy(alpha = 0.22f) else Color.Transparent)
                            .semantics { selected = isSelected }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                    ) {
                        Text(
                            text = Lang.name(line.text),
                            fontFamily = lineFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            lineHeight = 23.sp,
                            color = if (isSelected) ZiroTextPrimary else ZiroTextSecondary.copy(alpha = 0.7f),
                        )
                    }
                }
            }
        }
    }
}
