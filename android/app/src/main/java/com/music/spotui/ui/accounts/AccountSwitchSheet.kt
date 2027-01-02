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

package com.music.spotui.ui.accounts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.accounts.AccountSignInActivity
import com.music.spotui.accounts.SpotifyAccountPool
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.ui.AppWindow
import com.music.spotui.ui.artist.ArtistPicture
import com.music.spotui.ui.artist.RowPress
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOptionRow
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The sheet that switches between the listener's Spotify accounts, opened by holding the profile
 * picture on Home, the account row of the side panel or an account on the accounts page. The chosen
 * account becomes the main one ([SpotifyAccountPool.makeMain]): its library is shown and its plays
 * count; the other one stays in the list.
 */
object AccountSwitch {
    internal var open by mutableStateOf(false)
        private set

    private val scope: CoroutineScope = MainScope()
    private var switching = false

    fun show() {
        open = true
    }

    internal fun close() {
        open = false
    }

    /** As the other [to], for a page outside the main window. */
    internal fun to(id: String) {
        AppWindow.nav()?.let { to(it, id) }
    }

    /** Makes the added account [id] the main one and opens its Home, with nothing of the other account behind it. */
    internal fun to(nav: NavController, id: String) {
        if (switching) return
        switching = true
        close()
        scope.launch {
            try {
                if (!withContext(Dispatchers.IO) { SpotifyAccountPool.makeMain(nav.context, id) }) {
                    AppNotice.error(Lang.t("Couldn't switch account"))
                    return@launch
                }
                SpotifyWebPlayer.refreshLogin()
                ProfileCache.ensure(nav.context)
                nav.navigate(Routes.Home.route) { popUpTo(nav.graph.id) { inclusive = true } }
            } finally {
                switching = false
            }
        }
    }
}

@Composable
fun AccountSwitchSheetHost(nav: NavController) {
    if (!AccountSwitch.open) return
    val context = LocalContext.current
    val state by SpotifyAccountPool.state.collectAsState()
    LaunchedEffect(Unit) {
        SpotifyAccountPool.install(context)
        SpotifyAccountPool.refreshProfiles(context)
    }
    OptionsMenuSheet(
        onDismiss = AccountSwitch::close,
        header = {
            Text(
                "Switch account",
                color = ZiroTextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            )
        },
    ) {
        AccountRow(ProfileCache.name?.takeIf { it.isNotBlank() } ?: Lang.t("Your account"), ProfileCache.imageUrl.orEmpty(), "Main account", chosen = true) {
            AccountSwitch.close()
        }
        state.accounts.forEach { account ->
            val signedOut = account.health == SpotifyAccountPool.Health.SIGNED_OUT
            AccountRow(account.label, account.imageUrl, if (signedOut) "Signed out" else "", enabled = !signedOut) { AccountSwitch.to(nav, account.id) }
        }
        MenuOptionRow(MenuGlyphs.PersonPlus, "Add another account") {
            AccountSwitch.close()
            AccountSignInActivity.start(context)
        }
    }
}

/** An account of the sheet: its picture and name, [line] under it, and a check at the one in use. */
@Composable
private fun AccountRow(name: String, picture: String, line: String, chosen: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .semantics { selected = chosen }
            .clickable(remember { MutableInteractionSource() }, RowPress, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp)
            .alpha(if (enabled) 1f else 0.5f),
    ) {
        ArtistPicture(picture, 44.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(Lang.name(name), color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line.isNotEmpty()) Text(line, color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1)
        }
        if (chosen) Icon(MenuGlyphs.Checked, contentDescription = null, tint = ZiroRed, modifier = Modifier.size(24.dp))
    }
}
