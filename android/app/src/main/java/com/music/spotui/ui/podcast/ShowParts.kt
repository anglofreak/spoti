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

package com.music.spotui.ui.podcast

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.podcast.ShowOptions
import com.music.spotui.releases.NewReleases
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.CoverPicture
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.components.SaveButton
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.launch

/** The episode with which a show introduces itself. A tap on its picture plays it, one beside it opens its page. */
@Composable
internal fun TrailerCard(trailer: EpisodeInfo, cover: String, playing: Boolean, onPlay: () -> Unit, onMenu: () -> Unit, onOpen: () -> Unit) = Row(
    Modifier
        .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp)
        .fillMaxWidth()
        .clip(LookUi.round(8f))
        .background(ZiroTextPrimary.copy(alpha = 0.1f))
        .clickable(role = Role.Button, onClick = onOpen)
        .padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val label = Lang.t(if (playing) "Pause" else "Play")
    Box(
        Modifier.semantics { contentDescription = label }.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onPlay),
        contentAlignment = Alignment.Center,
    ) {
        CoverPicture(trailer.cover.ifBlank { cover }, 64.dp, Modifier.drawWithContent { drawContent(); drawRect(Color.Black.copy(alpha = 0.3f)) })
        Icon(if (playing) ArtistGlyphs.Pause else ArtistGlyphs.Play, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
    }
    Column(Modifier.weight(1f).padding(start = 12.dp)) {
        Text(Lang.name(trailer.title), color = ZiroTextPrimary, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                Lang.t("TRAILER"),
                color = Color.Black,
                fontSize = 9.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(2.dp)).background(Color(0xFFB3B3B3)).padding(horizontal = 3.dp),
            )
            if (trailer.durationMs > 0) Text(episodeMinutes(trailer.durationMs), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
        }
    }
    MarkButton(ArtistGlyphs.Dots, "More options", onMenu, tint = ZiroTextSecondary)
}

/** What a show is about: its description, its rating and its topics. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShowAbout(show: ShowInfo) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
        if (show.description.isNotBlank()) Text(Lang.name(show.description), color = ZiroTextPrimary, fontSize = 15.sp, lineHeight = 22.sp)
        FlowRow(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (show.rating != null) Pill { Rating(show, PodcastGlyphs.Star, ZiroTextPrimary) }
            for (topic in show.topics) Pill { Text(Lang.name(topic), color = ZiroTextPrimary, fontSize = 13.sp, maxLines = 1) }
        }
    }
}

@Composable
private fun Pill(content: @Composable () -> Unit) = Row(
    Modifier.heightIn(min = 32.dp).clip(CircleShape).background(ZiroTextPrimary.copy(alpha = 0.1f)).padding(horizontal = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
) { content() }

/** A show like the one whose page is open; the button at its end follows it. */
@Composable
internal fun SimilarShowRow(listed: ShowInfo, navController: NavController) {
    val context = LocalContext.current
    // The list names the show only; the rest is read when the row is first seen.
    val show by produceState(Podcasts.known(listed), listed.id) { value = Podcasts.described(context, listed) }
    val scope = rememberCoroutineScope()
    val followed by Podcasts.followed.collectAsState()
    val saved = followed?.any { it.id == listed.id } == true
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button) { navController.navigate(showRoute(show.id, show.name)) }
            .padding(top = 12.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CoverPicture(show.cover, 64.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(Lang.name(show.name), color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(facts(Lang.t("Podcast"), Lang.name(show.publisher)), color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            SaveButton(saved, item = show.id, size = 22.dp, touch = 48.dp, off = ZiroTextSecondary) {
                scope.launch { if (!Podcasts.setFollowed(context, show, !saved)) AppNotice.error(Lang.t("Couldn't update your library")) }
            }
        }
        val about = show.description.oneLine()
        if (about.isNotEmpty()) {
            Text(Lang.name(about), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
        }
        if (show.rating != null || show.topics.isNotEmpty()) {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Rating(show.copy(ratings = 0), PodcastGlyphs.Star, ZiroTextPrimary)
                val topic = show.topics.firstOrNull().orEmpty()
                if (topic.isNotEmpty()) Text((if (show.rating != null) FACT else "") + Lang.name(topic), color = ZiroTextPrimary, fontSize = 13.sp, maxLines = 1)
            }
        }
        HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), thickness = 0.5.dp, color = ZiroTextPrimary.copy(alpha = 0.16f))
    }
}

/**
 * What the bell of the show [showId] does: it turns the messages about new episodes on or off ([on] is the state
 * now). Turning them on follows the show ([onFollow]) and asks for the notifications when Android does not show them.
 */
@Composable
internal fun rememberBell(showId: String, on: Boolean, onFollow: () -> Unit): () -> Unit {
    val context = LocalContext.current
    fun blocked() {
        ShowOptions.setTells(context, showId, false)
        AppNotice.show(Lang.t("Notifications are off"), AppNoticeKind.WARNING, 5_000L, Lang.t("Settings")) {
            val page = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            runCatching { context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
    val question = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (NewReleases.canNotify(context)) NewReleases.schedule(context) else blocked() }
    return {
        ShowOptions.setTells(context, showId, !on)
        if (!on) {
            onFollow()
            when {
                NewReleases.canNotify(context) -> Unit
                Build.VERSION.SDK_INT >= 33 -> question.launch(Manifest.permission.POST_NOTIFICATIONS)
                else -> blocked()
            }
        }
        NewReleases.schedule(context)
    }
}
