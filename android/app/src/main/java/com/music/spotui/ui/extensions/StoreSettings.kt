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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.extensions.ExtensionCharts
import com.music.spotui.extensions.ExtensionIssues
import com.music.spotui.extensions.ExtensionRepository
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionTexts
import com.music.spotui.extensions.ExtensionsState
import com.music.spotui.extensions.ExternalInstallState
import com.music.spotui.plugin.host.bundle.LocalNetworkAccess
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.partOfRow
import com.music.spotui.ui.components.switchRow
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.window.pagePadding
import kotlinx.coroutines.launch

/** The store's settings, below the two ways to install an extension that the store does not list. */
@Composable
internal fun StoreSettings(
    store: ExtensionStore,
    state: ExtensionsState,
    dialogs: StoreDialogs,
    onInstallFromFile: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp)) {
        item(key = "top") { StoreTopBar(Lang.t("Settings")) }
        item(key = "install") {
            Row(Modifier.padding(end = 24.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                StoreSectionHeader(Lang.t("Install extension"), modifier = Modifier.weight(1f))
                // The sites whose addresses the field takes.
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ExtensionRepository.Host.entries.forEach { host ->
                        Icon(HostMarks.of(host), HostMarks.nameOf(host), Modifier.size(18.dp), StorePalette.TextSecondary)
                    }
                }
            }
            StoreGroup {
                AddressRow(store)
                StoreGroupLine(inset = 56.dp)
                StoreLinkRow(MenuGlyphs.Folder, Lang.t("Install from a file"), ".sxt, .zip", onInstallFromFile)
            }
        }
        item(key = "general") {
            StoreSectionHeader(Lang.t("Extensions"), modifier = Modifier.padding(top = 22.dp, bottom = 6.dp))
            StoreGroup {
                SwitchRow(MenuGlyphs.Download, Lang.t("Automatic updates"), null, state.autoUpdate) { scope.launch { store.setAutoUpdate(it) } }
                StoreGroupLine(inset = 56.dp)
                TranslateExtensionsRow()
                StoreGroupLine(inset = 56.dp)
                val dots by ExtensionIssues.dotsEnabled.collectAsState()
                SwitchRow(MenuGlyphs.Info, Lang.t("Warning dots"), null, dots) { ExtensionIssues.setDotsEnabled(context, it) }
            }
        }
        item(key = "privacy") {
            StoreSectionHeader(Lang.t("Privacy"), modifier = Modifier.padding(top = 22.dp, bottom = 6.dp))
            StoreGroup {
                SwitchRow(
                    MenuGlyphs.Lock,
                    Lang.t("Allow extensions account credentials"),
                    Lang.t("Share your active Spotify session (read-only) with extensions that declare host account access."),
                    state.allowHostAccounts,
                ) { scope.launch { store.setAllowHostAccounts(it) } }
                StoreGroupLine(inset = 56.dp)
                LocalNetworkRow()
                StoreGroupLine(inset = 56.dp)
                ChartsSharingRow()
            }
        }
        item(key = "developer") {
            StoreSectionHeader(Lang.t("Developer"), modifier = Modifier.padding(top = 22.dp, bottom = 6.dp))
            StoreGroup {
                SwitchRow(
                    MenuGlyphs.Brackets,
                    Lang.t("Developer mode"),
                    Lang.t("Allow installing extensions from unknown sources."),
                    state.developerMode,
                ) { on -> if (on) dialogs.confirmDeveloperMode = true else scope.launch { store.setDeveloperMode(false) } }
            }
        }
    }
}

/** Shows the extension at a repository's address, or at that of a `.zip`, in the sheet that installs it. */
@Composable
private fun AddressRow(store: ExtensionStore) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var address by rememberSaveable { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    val install: () -> Unit = {
        if (address.isNotBlank() && !working) {
            keyboard?.hide()
            working = true
            scope.launch {
                store.openExternalAddress(address)
                working = false
                if (store.externalInstallState.value is ExternalInstallState.Ready) address = ""
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(MenuGlyphs.Link)
        Box(Modifier.weight(1f).padding(end = 12.dp)) {
            if (address.isEmpty()) StoreText("github.com/name/extension", 16.sp, color = StorePalette.TextSecondary)
            BasicTextField(
                value = address,
                onValueChange = { address = it },
                singleLine = true,
                textStyle = TextStyle(color = StorePalette.TextPrimary, fontSize = 16.sp, fontFamily = AppSans),
                cursorBrush = SolidColor(StorePalette.Accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { install() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = Lang.t("Install extension") },
            )
        }
        if (working) {
            CircularProgressIndicator(Modifier.padding(horizontal = 12.dp).size(26.dp), StorePalette.Accent, 3.dp, StorePalette.Raised)
        } else {
            StorePill(Lang.t("Install"), primary = address.isNotBlank(), enabled = address.isNotBlank(), onClick = install)
        }
    }
}

@Composable
private fun RowIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, tint = StorePalette.TextSecondary, modifier = Modifier.size(22.dp))
    Spacer(Modifier.width(18.dp))
}

/** A settings row with a title, a short line below it and a chevron, which runs [onClick]. */
@Composable
private fun StoreLinkRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .quietClick(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(icon)
        Column(Modifier.weight(1f)) {
            StoreText(title, 16.sp, maxLines = 2)
            StoreText(subtitle, 13.sp, Modifier.padding(top = 2.dp), StorePalette.TextSecondary, maxLines = 2)
        }
        Chevron(ChevronDirection.Right, StorePalette.TextSecondary, size = 14.dp)
    }
}

/**
 * Lets the listener choose whether this phone's installed extension ids are counted in Top charts.
 * The choice is stored by [ExtensionCharts] and read again when the row is shown.
 */
@Composable
private fun ChartsSharingRow() {
    val context = LocalContext.current
    var sharing by remember { mutableStateOf(ExtensionCharts.sharing(context)) }
    SwitchRow(
        MenuGlyphs.Bars,
        Lang.t("Count my extensions in Top charts"),
        Lang.t("Sends the ids of your installed extensions with a random id, so Top charts show what people use."),
        sharing,
    ) { on ->
        sharing = on
        ExtensionCharts.setSharing(context, on)
    }
}

/** Turns the translation of extension-written text ([ExtensionTexts]) on or off. */
@Composable
private fun TranslateExtensionsRow() {
    val context = LocalContext.current
    val on by ExtensionTexts.on.collectAsState()
    SwitchRow(
        MenuGlyphs.Globe,
        Lang.t("Translate extensions"),
        Lang.format(
            "Shows text written by extensions in your app language, translated by {}.",
            ExtensionTexts.SERVICE,
        ),
        on,
    ) {
        ExtensionTexts.setEnabled(context, it)
    }
}

/** Lets the listener choose when extensions may reach devices on the local network ([LocalNetworkAccess]). */
@Composable
private fun LocalNetworkRow() {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(LocalNetworkAccess.mode(context)) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val names = mapOf(
        LocalNetworkAccess.Mode.OFF to Lang.t("Off"),
        LocalNetworkAccess.Mode.VPN to Lang.t("Only over VPN"),
        LocalNetworkAccess.Mode.ON to Lang.t("On"),
    )
    StoreLinkRow(MenuGlyphs.Radio, Lang.t("Local network"), names.getValue(mode)) { choosing = true }
    if (choosing) {
        ChoiceBottomSheet(
            title = Lang.t("Local network"),
            choices = names.map { (value, label) -> value.name to label },
            chosen = mode.name,
            onSelect = { picked ->
                choosing = false
                mode = LocalNetworkAccess.Mode.valueOf(picked)
                LocalNetworkAccess.setMode(context, mode)
            },
            onDismiss = { choosing = false },
        )
    }
}

@Composable
private fun SwitchRow(icon: ImageVector, title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .switchRow(checked)
            .quietClick(role = Role.Switch) { onChange(!checked) }
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(icon)
        Column(Modifier.weight(1f)) {
            StoreText(title, 16.sp, maxLines = 2)
            if (detail != null) {
                StoreText(detail, 13.sp, color = StorePalette.TextSecondary, maxLines = 4, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        ExtensionSwitch(checked = checked, onCheckedChange = onChange, modifier = Modifier.partOfRow())
    }
}
