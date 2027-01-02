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

package com.music.spotui.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.hide.ChoiceStore
import com.music.spotui.hide.HideActions
import com.music.spotui.play.RadioSeed
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MenuOptionRows
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.AppNotice

/** The kind of catalog entry a card of Home opens, or null for one without an address. */
private val HomeItem.kind: String?
    get() = when (this) {
        is HomeItem.Album -> "album"
        is HomeItem.Artist -> "artist"
        is HomeItem.Playlist -> "playlist"
        HomeItem.LikedSongs -> null
    }

private val HomeItem.catalogId: String
    get() = when (this) {
        is HomeItem.Album -> id
        is HomeItem.Artist -> id
        is HomeItem.Playlist -> id
        HomeItem.LikedSongs -> ""
    }

/** The catalog address of a card, or "" when it is not known. */
internal val HomeItem.address: String
    get() = if (kind == null || catalogId.isBlank()) "" else "spotify:$kind:$catalogId"

/** The rows of Home without the recommendations the listener is not interested in. */
@Composable
internal fun wantedSections(sections: List<HomeSection>): List<HomeSection> {
    val chosen by ChoiceStore.now.collectAsState()
    return remember(sections, chosen.unwanted) { withoutUnwanted(sections, chosen.unwanted) }
}

internal fun withoutUnwanted(sections: List<HomeSection>, unwanted: Set<String>): List<HomeSection> =
    if (unwanted.isEmpty()) sections else sections.mapNotNull { section ->
        if (!section.recommended || section.items.none { it.address in unwanted }) return@mapNotNull section
        section.items.filterNot { it.address in unwanted }.takeIf { it.isNotEmpty() }?.let { section.copy(items = it) }
    }

/** The recommended card whose menu is open. */
@Stable
internal class HomeCardMenu {
    var item by mutableStateOf<HomeItem?>(null)
}

/** The menu of a recommended card, opened with a long press. */
@Composable
internal fun HomeCardMenuSheet(menu: HomeCardMenu, navController: NavController) {
    val item = menu.item ?: return
    val context = LocalContext.current
    val player: PlayerViewModel = hiltViewModel()
    OptionsMenuSheet(
        onDismiss = { menu.item = null },
        header = {
            MenuSheetHeader(
                cover = item.imageUrl,
                title = item.name,
                subtitle = when (item) {
                    is HomeItem.Album -> item.artists.ifBlank { item.subtitle }.let(Lang::name)
                    is HomeItem.Playlist -> item.subtitle
                    else -> ""
                },
                round = item is HomeItem.Artist,
            )
        },
    ) {
        val options = buildList {
            add(MenuOption(MenuGlyphs.Share, Lang.t("Share")) { share(context, item) })
            val artist = (item as? HomeItem.Album)?.artists?.substringBefore(",")?.trim().orEmpty()
            if (artist.isNotEmpty()) add(MenuOption(MenuGlyphs.Artist, Lang.t("Go to artist")) { navController.navigate(artistRoute(artist)) })
            val radio = when (item) {
                is HomeItem.Album -> "Go to album radio" to RadioSeed.album(item.id, item.name)
                is HomeItem.Artist -> "Go to artist radio" to RadioSeed.artist(item.id, item.name)
                else -> null
            }
            if (radio != null) add(MenuOption(MenuGlyphs.Radio, Lang.t(radio.first)) { player.goToRadio(radio.second) { navController.navigate(it) } })
            add(MenuOption(MenuGlyphs.ThumbDown, Lang.t("Not interested")) { HideActions.notInterested(context, item.address) })
        }
        MenuOptionRows(options, onDismiss = { menu.item = null })
    }
}

private fun share(context: Context, item: HomeItem) {
    val kind = item.kind ?: return
    val subtitle = when (item) {
        is HomeItem.Album -> item.artists.ifBlank { item.subtitle }
        is HomeItem.Playlist -> item.subtitle
        is HomeItem.Artist -> Lang.t("Artist")
        HomeItem.LikedSongs -> ""
    }
    com.music.spotui.share.ShareSheet.openItem(
        kind = kind,
        title = item.name,
        subtitle = subtitle,
        coverUrl = item.imageUrl,
        link = "https://open.spotify.com/$kind/${item.catalogId}",
    )
}
