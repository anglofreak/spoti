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

package com.music.spotui.diag

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.AppAlert
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.rememberCopyLabel
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.extensions.ExtensionGhostButton
import com.music.spotui.ui.extensions.extensionWarningColor
import com.music.spotui.ui.extensions.quietClick
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.window.pagePadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which lines of the log are shown. */
internal enum class LogFilter(val label: String) {
    ALL("All"),
    PROBLEMS("Problems"),
    PLAYBACK("Playback");

    fun takes(line: LogFiles.Line): Boolean = when (this) {
        ALL -> true
        PROBLEMS -> line.priority == 'W' || line.priority == 'E' || line.priority == 'F'
        PLAYBACK -> line.tag == DiagnosticLog.MARK_TAG || PLAYBACK_TAGS.any { line.tag.startsWith(it) }
    }

    private companion object {
        /** How the tags begin under which the app and Media3 write about songs that play. */
        val PLAYBACK_TAGS = listOf(
            "ExoPlayer", "SongPlayer", "PlaybackService", "PlaybackCache", "PlaybackSource", "CacheData", "SpotishitExt",
            "SpotishitCrossfade", "SpotishitPlay", "SpotishitConnect", "SpotishitCast", "SpeakerCast", "SpotifyProtected",
            "PluginDispatcher", "Orpheon", "AudioTrack", "MediaCodecRenderer", "MediaCodecAudio", "DefaultLoadControl",
        )
    }
}

/** How many lines the page shows at most. */
private const val SHOWN_LINES = 2_000

/** How long the listener pauses while typing before the log is searched. */
private const val TYPING_PAUSE_MS = 250L

/**
 * The lines of the app's own log, newest first, opened from Settings > About > Debug log. "Mark
 * bug" writes a line that is easy to find. A long press copies a line.
 */
@Composable
fun DebugLogScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf(LogFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var readings by remember { mutableIntStateOf(0) }
    var lines by remember { mutableStateOf<List<LogFiles.Line>?>(null) }

    LaunchedEffect(filter, query, readings) {
        val words = query.trim()
        if (words.isNotEmpty()) delay(TYPING_PAUSE_MS)
        lines = withContext(Dispatchers.IO) {
            DiagnosticLog.last(context, SHOWN_LINES) { line -> filter.takes(line) && line.text.contains(words, ignoreCase = true) }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().themedBackground(AppBackground).statusBarsPadding(),
        contentPadding = pagePadding(bottom = bottomChromeInset() + 16.dp),
    ) {
        item(key = "title") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(16.dp, 16.dp, 16.dp, 8.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = Lang.t("Back"),
                    tint = ZiroTextPrimary,
                    modifier = Modifier.size(26.dp).quietClick(role = Role.Button, onClick = onBack),
                )
                Spacer(Modifier.width(16.dp))
                Text(Lang.t("Debug log"), color = ZiroTextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            }
        }
        item(key = "actions") {
            ButtonRow {
                ExtensionGhostButton(Lang.t("Refresh"), onClick = { readings++ })
                ExtensionGhostButton(
                    Lang.t("Mark bug"),
                    onClick = {
                        DiagnosticLog.mark()
                        readings++
                    },
                )
                ExtensionGhostButton(Lang.t("Share"), onClick = { DiagnosticLog.share(context) })
                ExtensionGhostButton(
                    Lang.t("Clear"),
                    contentColor = ZiroRed,
                    onClick = {
                        AppAlert.confirm(context, "Clear the log?", "", "Clear") {
                            scope.launch {
                                withContext(Dispatchers.IO) { DiagnosticLog.clear(context) }
                                readings++
                            }
                        }
                    },
                )
            }
        }
        item(key = "filters") {
            ButtonRow {
                for (option in LogFilter.entries) {
                    val chosen = option == filter
                    Text(
                        Lang.t(option.label),
                        color = if (chosen) onAccent() else ZiroTextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (chosen) ZiroRed else ZiroTextPrimary.copy(alpha = 0.12f))
                            .quietClick(role = Role.Tab) { filter = option }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
        item(key = "search") { SearchField(query) { query = it } }
        val shown = lines
        if (shown != null && shown.isEmpty()) {
            item(key = "empty") {
                Text(Lang.t("Nothing here yet"), color = PageGrey, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
            }
        }
        items(shown.orEmpty()) { line -> LineRow(line) }
    }
}

@Composable
private fun ButtonRow(content: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
    ) { content() }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 6.dp, 16.dp, 10.dp)
            .clip(CircleShape)
            .background(ZiroTextPrimary.copy(alpha = 0.12f))
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = PageGrey, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(Lang.t("Search"), color = PageGrey, fontSize = 15.sp)
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 15.sp),
                cursorBrush = SolidColor(ZiroRed),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                Icons.Filled.Close,
                contentDescription = Lang.t("Clear search"),
                tint = PageGrey,
                modifier = Modifier.size(20.dp).quietClick(role = Role.Button) { onQuery("") },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LineRow(line: LogFiles.Line) {
    val context = LocalContext.current
    val label = rememberCopyLabel(line.text)
    val color: Color = when {
        line.tag == DiagnosticLog.MARK_TAG || line.priority == 'E' || line.priority == 'F' -> ZiroRed
        line.priority == 'W' -> extensionWarningColor()
        else -> ZiroTextPrimary
    }
    Text(
        text = if (label.text === line.text) Lang.name(line.text) else Lang.t(label.text),
        color = color,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontFamily = FontFamily.Monospace,
        modifier = label.keepsSize
            .fillMaxWidth()
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
                onLongClick = {
                    copy(context, line.text)
                    label.confirm()
                },
            )
            .padding(horizontal = 16.dp, vertical = 3.dp),
    )
}

private fun copy(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Spoti log", text))
}
