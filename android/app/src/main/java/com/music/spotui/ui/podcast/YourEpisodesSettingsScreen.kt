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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.podcast.PlayedEpisodes
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.SavedEpisodes
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.podcast.ShowOptions
import com.music.spotui.releases.NewReleases
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.CoverPicture
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.OutlinedPill
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.backgroundToEdge
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.vibes.KitSwitch

/** The pages of the settings of "Your Episodes", each with the one that Back leads to. */
private enum class EpisodesPage(val title: String) {
    MAIN("Your Episodes settings"),
    DOWNLOADS("Auto-downloads"),
    LIMIT("Limit auto-downloads"),
    PLAYED("Remove played episodes");

    val above: EpisodesPage? get() = when (this) {
        MAIN -> null
        LIMIT -> DOWNLOADS
        else -> MAIN
    }
}

/**
 * The settings of "Your Episodes", in the layout of the official app: the followed podcasts whose new episodes are
 * downloaded, how many of them stay on the phone, and when an episode that was heard leaves the list.
 */
@Composable
internal fun YourEpisodesSettingsScreen(navController: NavController) {
    var page by rememberSaveable { mutableStateOf(EpisodesPage.MAIN) }
    BackHandler(page != EpisodesPage.MAIN) { page = page.above ?: page }
    Column(Modifier.fillMaxSize().background(AppBackground)) {
        PageBar(page.title) { page.above?.let { page = it } ?: navController.navigateUp() }
        when (page) {
            EpisodesPage.MAIN -> Choices { page = it }
            EpisodesPage.DOWNLOADS -> AutoDownloads(navController) { page = EpisodesPage.LIMIT }
            EpisodesPage.LIMIT -> Limits()
            EpisodesPage.PLAYED -> Played()
        }
    }
}

/** The bar of a page of podcasts without a picture: Back, and the [title] in the middle. */
@Composable
internal fun PageBar(title: String, onBack: () -> Unit) = Row(
    Modifier.barSurface(),
    verticalAlignment = Alignment.CenterVertically,
) {
    MarkButton(ArtistGlyphs.Back, "Back", onBack, tint = ZiroTextPrimary)
    Text(
        Lang.t(title),
        color = ZiroTextPrimary,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f).semantics { heading() },
    )
    Spacer(Modifier.size(48.dp))
}

@Composable
private fun Choices(onOpen: (EpisodesPage) -> Unit) {
    val context = LocalContext.current
    val revision by ShowOptions.revision.collectAsState()
    val shows = remember(revision) { ShowOptions.downloading(context).size }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).insidePage().padding(bottom = bottomChromeInset() + 24.dp)) {
        Heading("Downloads")
        Link(
            "Auto-downloads",
            when (shows) {
                0 -> Lang.t("Turned off for all shows")
                1 -> Lang.t("Turned on for 1 show")
                else -> Lang.format("Turned on for {} shows", shows)
            },
        ) { onOpen(EpisodesPage.DOWNLOADS) }
        Heading("Manage")
        Link("Remove played episodes", Lang.t(SavedEpisodes.played(context).label)) { onOpen(EpisodesPage.PLAYED) }
    }
}

/** The followed podcasts with a switch each, which has their new episodes downloaded. */
@Composable
private fun AutoDownloads(navController: NavController, onLimit: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { Podcasts.refreshFollowed(context) }
    val followed by Podcasts.followed.collectAsState()
    val shows = remember(followed) { followed?.filterNot { it.audiobook } }
    val revision by ShowOptions.revision.collectAsState()
    val downloading = remember(revision) { ShowOptions.downloading(context) }
    val limit = remember(revision) { ShowOptions.limit(context) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = bottomChromeInset() + 24.dp)) {
        item(key = "about") { About("Set future episodes of your followed shows to automatically download.") }
        item(key = "limit") {
            Link("Limit auto-downloads", limitText(limit), onLimit)
            HorizontalDivider(color = ZiroTextPrimary.copy(alpha = 0.16f), thickness = 0.7.dp)
        }
        item(key = "shows") { Heading("Your followed shows", top = 18) }
        if (shows?.isEmpty() == true) item(key = "none") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(Lang.t("You have no followed shows. Try browsing for one."), color = ZiroTextSecondary, fontSize = 13.sp, textAlign = TextAlign.Center)
                Box(Modifier.padding(top = 32.dp)) { OutlinedPill(Lang.t("Browse podcasts & shows"), { navController.navigate(Routes.ChoosePodcasts.route) }) }
            }
        }
        items(shows.orEmpty(), key = { it.id }, contentType = { "show" }) { show ->
            ShowSwitch(show, show.id in downloading) { on ->
                ShowOptions.setDownloads(context, show.id, on)
                NewReleases.schedule(context)
            }
        }
    }
}

@Composable
private fun ShowSwitch(show: ShowInfo, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    CoverPicture(show.cover, 48.dp)
    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        Text(Lang.name(show.name), color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (show.publisher.isNotBlank()) Text(Lang.name(show.publisher), color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    KitSwitch(on, accent = ZiroRed)
}

private fun limitText(episodes: Int): String = when (episodes) {
    0 -> Lang.t("All new episodes")
    1 -> Lang.t("1 new episode per show")
    else -> Lang.format("{} new episodes per show", episodes)
}

@Composable
private fun Limits() {
    val context = LocalContext.current
    val revision by ShowOptions.revision.collectAsState()
    val limit = remember(revision) { ShowOptions.limit(context) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).insidePage().selectableGroup().padding(bottom = bottomChromeInset() + 24.dp)) {
        About("We'll automatically download future episodes of the selected shows you follow. To save space on your device, you can limit this.")
        for (episodes in ShowOptions.LIMITS) RoundChoice(limitText(episodes), episodes == limit) { ShowOptions.setLimit(context, episodes) }
    }
}

@Composable
private fun Played() {
    val context = LocalContext.current
    var chosen by remember { mutableStateOf(SavedEpisodes.played(context)) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).insidePage().selectableGroup().padding(bottom = bottomChromeInset() + 24.dp)) {
        for (choice in PlayedEpisodes.entries) RoundChoice(Lang.t(choice.label), choice == chosen) {
            chosen = choice
            SavedEpisodes.setPlayed(context, choice)
        }
    }
}

@Composable
private fun About(text: String) = Text(
    Lang.t(text),
    color = ZiroTextSecondary,
    fontSize = 13.sp,
    lineHeight = 18.sp,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
)

/** One of several choices, with a round mark that is filled for the [chosen] one. */
@Composable
private fun RoundChoice(text: String, chosen: Boolean, onClick: () -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .heightIn(min = 54.dp)
        .selectable(chosen, remember { MutableInteractionSource() }, RowPress, role = Role.RadioButton, onClick = onClick)
        .padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, color = ZiroTextPrimary, fontSize = 16.sp, modifier = Modifier.weight(1f).padding(end = 16.dp))
    RoundMark(chosen)
}

/** A round mark: an outline, or filled with a check. */
@Composable
internal fun RoundMark(filled: Boolean) = Box(
    Modifier.size(24.dp).clip(CircleShape).then(if (filled) Modifier.background(ZiroRed) else Modifier.border(1.5.dp, ZiroTextSecondary, CircleShape)),
    contentAlignment = Alignment.Center,
) {
    if (filled) Icon(ArtistGlyphs.CheckSmall, contentDescription = null, tint = onAccent(), modifier = Modifier.size(14.dp))
}

/** The place and the background of a bar with a title, over the whole width of the window. */
@Composable
internal fun Modifier.barSurface(): Modifier = fillMaxWidth()
    .backgroundToEdge(ZiroTextPrimary.copy(alpha = 0.095f).compositeOver(AppBackground))
    .statusBarsPadding()
    .insidePage()
    .height(56.dp)
    .padding(horizontal = 6.dp)
