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
package com.music.spotui.ui.extensions

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.icu.text.CompactDecimalFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.extensions.ExtensionRepository
import com.music.spotui.extensions.ExtensionRepository.Host
import com.music.spotui.extensions.addressIn
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.svgPathNodes
import com.music.spotui.update.AppNotice
import java.text.NumberFormat
import java.util.Locale

/*
 * Where an extension comes from, and the numbers that tell how many people use it.
 */

/** The marks of the sites that extensions are developed on, from Simple Icons (CC0). */
internal object HostMarks {
    fun of(host: Host): ImageVector = when (host) {
        Host.GITHUB -> gitHub
        Host.GITLAB -> gitLab
        Host.CODEBERG -> codeberg
    }

    fun nameOf(host: Host): String = when (host) {
        Host.GITHUB -> "GitHub"
        Host.GITLAB -> "GitLab"
        Host.CODEBERG -> "Codeberg"
    }

    private val gitHub by lazy {
        mark("M12 .297c-6.63 0-12 5.373-12 12 0 5.303 3.438 9.8 8.205 11.385.6.113.82-.258.82-.577 0-.285-.01-1.04-.015-2.04-3.338.724-4.042-1.61-4.042-1.61C4.422 18.07 3.633 17.7 3.633 17.7c-1.087-.744.084-.729.084-.729 1.205.084 1.838 1.236 1.838 1.236 1.07 1.835 2.809 1.305 3.495.998.108-.776.417-1.305.76-1.605-2.665-.3-5.466-1.332-5.466-5.93 0-1.31.465-2.38 1.235-3.22-.135-.303-.54-1.523.105-3.176 0 0 1.005-.322 3.3 1.23.96-.267 1.98-.399 3-.405 1.02.006 2.04.138 3 .405 2.28-1.552 3.285-1.23 3.285-1.23.645 1.653.24 2.873.12 3.176.765.84 1.23 1.91 1.23 3.22 0 4.61-2.805 5.625-5.475 5.92.42.36.81 1.096.81 2.22 0 1.606-.015 2.896-.015 3.286 0 .315.21.69.825.57C20.565 22.092 24 17.592 24 12.297c0-6.627-5.373-12-12-12")
    }

    private val gitLab by lazy {
        mark("m23.6004 9.5927-.0337-.0862L20.3.9814a.851.851 0 0 0-.3362-.405.8748.8748 0 0 0-.9997.0539.8748.8748 0 0 0-.29.4399l-2.2055 6.748H7.5375l-2.2057-6.748a.8573.8573 0 0 0-.29-.4412.8748.8748 0 0 0-.9997-.0537.8585.8585 0 0 0-.3362.4049L.4332 9.5015l-.0325.0862a6.0657 6.0657 0 0 0 2.0119 7.0105l.0113.0087.03.0213 4.976 3.7264 2.462 1.8633 1.4995 1.1321a1.0085 1.0085 0 0 0 1.2197 0l1.4995-1.1321 2.4619-1.8633 5.006-3.7489.0125-.01a6.0682 6.0682 0 0 0 2.0094-7.003z")
    }

    private val codeberg by lazy {
        mark("M11.955.49A12 12 0 0 0 0 12.49a12 12 0 0 0 1.832 6.373L11.838 5.928a.187.14 0 0 1 .324 0l10.006 12.935A12 12 0 0 0 24 12.49a12 12 0 0 0-12-12 12 12 0 0 0-.045 0zm.375 6.467l4.416 16.553a12 12 0 0 0 5.137-4.213z")
    }

    private fun mark(path: String): ImageVector =
        ImageVector.Builder("HostMark", 24.dp, 24.dp, 24f, 24f).addPath(svgPathNodes(path), fill = SolidColor(Color.White)).build()
}

/**
 * The repository that [origin] names, as a card that opens it: the mark of its site, its name, its
 * [stars] and, where they are known, the [downloads] of its releases. An origin without an address is
 * shown as text.
 */
@Composable
internal fun OriginCard(origin: String, stars: Int, downloads: Long?, modifier: Modifier = Modifier, fill: Color = StorePalette.Surface) {
    val address = addressIn(origin)
    if (address == null) {
        StoreText(Lang.t("Origin") + " · " + xt(origin), 12.sp, modifier, StorePalette.TextSecondary, maxLines = 4, lineHeight = 16.sp)
        return
    }
    val context = LocalContext.current
    val repository = ExtensionRepository.of(address)
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(fill)
            .quietClick(role = Role.Button) { openAddress(context, repository?.page ?: address) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            repository?.let { HostMarks.of(it.host) } ?: MenuGlyphs.Link,
            contentDescription = null,
            tint = StorePalette.TextPrimary,
            modifier = Modifier.size(26.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            StoreText(
                Lang.name(repository?.path ?: address.removePrefix("https://").removePrefix("www.").trimEnd('/')),
                15.sp,
                weight = FontWeight.SemiBold,
            )
            if (repository != null) {
                Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    StoreText(HostMarks.nameOf(repository.host), 13.sp, color = StorePalette.TextSecondary)
                    if (stars > 0) StoreCount(StoreGlyph.Star, Lang.t("Stars"), wholeCount(stars.toLong()))
                    if (downloads != null && downloads > 0) StoreCount(StoreGlyph.Download, Lang.t("Downloads"), wholeCount(downloads))
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        StoreIcon(StoreGlyph.Outside, StorePalette.TextSecondary, size = 18.dp)
    }
}

/** A number behind the sign of what it counts, which a screen reader calls [label]. */
@Composable
internal fun StoreCount(glyph: StoreGlyph, label: String, count: String, start: Dp = 12.dp) {
    Row(
        Modifier.padding(start = start).clearAndSetSemantics { contentDescription = "$label: $count" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StoreIcon(glyph, StorePalette.TextSecondary, size = 13.dp, filled = glyph == StoreGlyph.Star)
        Spacer(Modifier.width(4.dp))
        StoreText(count, 13.sp, color = StorePalette.TextSecondary)
    }
}

/** [count] with the separators of the language, such as 10,438. */
internal fun wholeCount(count: Long): String = NumberFormat.getIntegerInstance(Locale.getDefault()).format(count)

/** [count] in short, such as 10K. */
internal fun shortCount(count: Long): String =
    CompactDecimalFormat.getInstance(Locale.getDefault(), CompactDecimalFormat.CompactStyle.SHORT).format(count)

/** Opens [address] in the listener's browser. */
internal fun openAddress(context: Context, address: String) {
    val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(address))
    if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        AppNotice.show(context, Lang.t("No browser found"))
    }
}
