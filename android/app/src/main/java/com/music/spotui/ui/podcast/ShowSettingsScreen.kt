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

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import com.music.spotui.modes.AppModes
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.ShowOptions
import com.music.spotui.releases.NewReleases
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SettingsHome
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.CoverPicture
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.ShowViewModel
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.AppNotice
import com.music.spotui.vibes.KitSwitch

/**
 * The settings of one podcast: whether its new episodes are downloaded, whether finished episodes
 * play again, and which episodes count as finished. It uses what the show's page below has read.
 */
@Composable
internal fun ShowSettingsScreen(navController: NavController, entry: NavBackStackEntry, showId: String) {
    val below = remember(entry) { navController.previousBackStackEntry?.takeIf { it.destination.route.orEmpty().startsWith(Routes.Show.route + "/") } }
    val vm: ShowViewModel = hiltViewModel(below ?: entry)
    val context = LocalContext.current
    LaunchedEffect(showId) { vm.loadShow(context, showId) }
    var finishing by rememberSaveable { mutableStateOf(false) }
    BackHandler(finishing) { finishing = false }

    Column(Modifier.fillMaxSize().background(AppBackground).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().insidePage().height(56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            MarkButton(ArtistGlyphs.Back, "Back", { if (finishing) finishing = false else navController.navigateUp() }, tint = ZiroTextPrimary)
            Text(
                Lang.t(if (finishing) "Mark as finished" else "Settings"),
                color = ZiroTextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            Spacer(Modifier.size(48.dp))
        }
        if (finishing) FinishedEpisodes(vm) else ShowChoices(vm, showId) { finishing = true }
    }
}

@Composable
private fun ShowChoices(vm: ShowViewModel, showId: String, onFinish: () -> Unit) {
    val context = LocalContext.current
    val revision by ShowOptions.revision.collectAsState()
    val following by vm.following.collectAsState()
    val show by vm.show.collectAsState()
    val downloads = remember(revision, following) { following && ShowOptions.downloads(context, showId) }
    val replays = remember(revision) { ShowOptions.replays(context, showId) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).insidePage().padding(bottom = bottomChromeInset() + 24.dp)) {
        if (AppModes.spotifyEnabled(context)) {
            Heading("Downloads")
            Choice("Auto-download episodes", "Automatically download future episodes of this show to Your Episodes.", downloads, enabled = show != null) { on ->
                ShowOptions.setDownloads(context, showId, on)
                if (on && !following) vm.toggleFollow(context) { _, ok ->
                    if (!ok) AppNotice.error(Lang.t("Couldn't update your library"))
                }
                NewReleases.schedule(context)
            }
            Text(
                Lang.t("Manage download settings"),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable(role = Role.Button) { SettingsHome.openAt("Download quality") }.padding(horizontal = 16.dp, vertical = 14.dp),
            )
            Hint("Shows set to auto-download are automatically followed.")
        }
        Heading("Playback settings")
        Choice("Autoplay finished episodes", "Finished episodes will autoplay.", replays) { ShowOptions.setReplays(context, showId, it) }
        Hint("Changes will only apply to this show.")
        Link("Podcast settings") { SettingsHome.openPodcastSettings() }
        Heading("Manage")
        Link("Mark as finished", onClick = onFinish)
    }
}

@Composable
internal fun Heading(text: String, top: Int = 28) = Text(
    Lang.t(text),
    color = ZiroTextPrimary,
    fontSize = 19.sp,
    fontWeight = FontWeight.Bold,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = top.dp, bottom = 8.dp).semantics { heading() },
)

@Composable
private fun Choice(title: String, about: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 24.dp)) {
        Text(Lang.t(title), color = ZiroTextPrimary, fontSize = 16.sp)
        Text(Lang.t(about), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
    }
    KitSwitch(on, accent = ZiroRed)
}

@Composable
private fun Hint(text: String) = Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(MenuGlyphs.Info, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(16.dp))
    Text(Lang.t(text), color = ZiroTextPrimary, fontSize = 12.sp, modifier = Modifier.padding(start = 6.dp))
}

@Composable
internal fun Link(text: String, chosen: String = "", onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 16.dp)) {
        Text(Lang.t(text), color = ZiroTextPrimary, fontSize = 16.sp)
        if (chosen.isNotEmpty()) Text(chosen, color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 2.dp))
    }
    Icon(ArtistGlyphs.Forward, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(24.dp))
}

/** The episodes of the show with a round mark each, which is filled for the finished ones; a tap changes it. */
@Composable
private fun FinishedEpisodes(vm: ShowViewModel) {
    val context = LocalContext.current
    val episodes by vm.episodes.collectAsState()
    val loading by vm.loading.collectAsState()
    val finishing by vm.finishing.collectAsState()
    val revision by PodcastProgress.revision.collectAsState()
    val progress = remember(episodes, revision) { episodes.associate { it.id to PodcastProgress.entry(context, it.id) } }
    val list = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { list.nearEnd() } }
    LaunchedEffect(nearEnd, episodes.size) { if (nearEnd && episodes.isNotEmpty()) vm.loadMore(context) }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = pagePadding(bottom = bottomChromeInset() + 24.dp)) {
        if (episodes.isNotEmpty()) item(key = "all") {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = !finishing, role = Role.Button) { vm.finishAll(context) }.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(Lang.t("Mark all as finished"), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (finishing) androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp), color = ZiroRed, strokeWidth = 2.5.dp)
            }
        }
        items(episodes, key = { it.id }, contentType = { "episode" }) { episode ->
            val entry = progress[episode.id]
            FinishedRow(episode, entry) { PodcastProgress.setPlayed(context, episode.id, it, episode.durationMs) }
        }
        if (loading) item(key = "loading") { Loader() }
        else if (episodes.isEmpty()) item(key = "none") {
            Text(Lang.t("There are no episodes to mark as finished."), color = ZiroTextSecondary, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
        }
    }
}

private fun LazyListState.nearEnd(): Boolean = (layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= layoutInfo.totalItemsCount - 4

@Composable
private fun FinishedRow(episode: EpisodeInfo, entry: PodcastProgress.Entry?, onChange: (Boolean) -> Unit) {
    val finished = entry?.played == true
    Row(
        Modifier.fillMaxWidth().toggleable(finished, role = Role.Checkbox, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverPicture(episode.cover, 48.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(Lang.name(episode.title), color = ZiroTextPrimary, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(episodeMeta(episode, entry), color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1)
        }
        RoundMark(finished)
    }
}
