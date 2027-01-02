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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.extensions.ExtensionIssues
import com.music.spotui.extensions.ExtensionKind
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionsState
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOptionRow
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.window.WIDE_DP
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.ui.window.windowLayout
import kotlinx.coroutines.launch

/**
 * What is installed: newer versions, what needs the listener, and a tile for each extension in the
 * colours of its icon. A tile opens the extension's page, and holding it opens a menu.
 */
@Composable
internal fun StoreInstalled(
    store: ExtensionStore,
    state: ExtensionsState,
    dialogs: StoreDialogs,
    onOpenDetail: (String) -> Unit,
    onOpenApproval: (String) -> Unit,
    onOpenDangerousMode: (String) -> Unit,
    onDiscover: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val updates = state.installed.filter { it.phase is ExtensionPhase.UpdateAvailable || it.phase is ExtensionPhase.Updating }
    // Extensions that cannot work until the listener does something come first, each with the
    // button that resolves it; the rest follow as tiles.
    val quietChecks by ExtensionIssues.quietChecks.collectAsState()
    val issues = state.installed.mapNotNull { listing -> ExtensionIssues.shown(listing, quietChecks)?.let { listing to it } }
    val issueIds = issues.map { it.first.id }.toSet()
    val others = state.installed.filter { it.id !in issueIds }.sortedBy { it.name.lowercase() }
    val columns = when {
        LocalDensity.current.fontScale > 1.4f || others.size == 1 -> 1
        windowLayout().widthDp >= WIDE_DP -> 3
        else -> 2
    }
    var menuId by remember { mutableStateOf<String?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp)) {
        item(key = "top") {
            StoreTopBar(Lang.t("Installed"), subtitle = if (state.installed.isEmpty()) null else installedCount(state.installed.size))
        }
        if (updates.isNotEmpty()) {
            item(key = "updates") {
                Row(Modifier.padding(end = 16.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    StoreSectionHeader(Lang.t("Updates"), modifier = Modifier.weight(1f))
                    if (updates.size > 1) {
                        StorePill(Lang.t("Update all"), primary = true) { scope.launch { updates.forEach { store.update(it.id) } } }
                    }
                }
                StoreGroup {
                    updates.forEachIndexed { index, listing ->
                        if (index > 0) StoreGroupLine(inset = 76.dp)
                        UpdateRow(listing, onOpen = { onOpenDetail(listing.id) }, onUpdate = { scope.launch { store.update(listing.id) } })
                    }
                }
            }
        }
        if (issues.isNotEmpty()) {
            item(key = "attention") {
                AttentionCard(
                    issues = issues,
                    onOpen = { onOpenDetail(it.id) },
                    onFix = { listing, issue ->
                        when (issue.fix) {
                            ExtensionIssues.Fix.SIGN_IN, ExtensionIssues.Fix.RUN_CHECK ->
                                if (!store.startSignIn(listing.id)) onOpenDetail(listing.id)
                            else -> onOpenDetail(listing.id)
                        }
                    },
                    onToggle = { listing -> scope.launch { store.setEnabled(listing.id, !listing.enabled) } },
                )
            }
        }
        if (state.installed.isEmpty()) {
            item(key = "empty") { NothingInstalled(onDiscover) }
        }
        if (others.isNotEmpty() && (issues.isNotEmpty() || updates.isNotEmpty())) {
            item(key = "working") {
                StoreSectionHeader(Lang.t(if (issues.isNotEmpty()) "Working" else "Extensions"), modifier = Modifier.padding(top = 22.dp, bottom = 2.dp))
            }
        }
        items(others.chunked(columns), key = { row -> "row_" + row.first().id }) { row ->
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                row.forEach { listing ->
                    InstalledTile(
                        listing = listing,
                        onOpen = { onOpenDetail(listing.id) },
                        onMenu = { menuId = listing.id },
                        onToggle = { on -> scope.launch { store.setEnabled(listing.id, on) } },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (state.advanced.isNotEmpty()) {
            item(key = "developer") {
                StoreSectionHeader(Lang.t("Developer extensions"), modifier = Modifier.padding(top = 26.dp, bottom = 6.dp))
                StoreGroup {
                    state.advanced.forEachIndexed { index, listing ->
                        if (index > 0) StoreGroupLine(inset = 76.dp)
                        DeveloperRow(
                            listing = listing,
                            onOpen = { onOpenDetail(listing.id) },
                            onApprove = { onOpenApproval(listing.id) },
                            onDangerousMode = { onOpenDangerousMode(listing.id) },
                            onToggle = { on -> scope.launch { store.setEnabled(listing.id, on) } },
                        )
                    }
                }
            }
        }
    }
    state.installed.firstOrNull { it.id == menuId }?.let { listing ->
        InstalledMenu(
            listing = listing,
            onDismiss = { menuId = null },
            onOpen = { onOpenDetail(listing.id) },
            onToggle = { scope.launch { store.setEnabled(listing.id, !listing.enabled) } },
            onRemove = { dialogs.removeTarget = listing },
        )
    }
}

/** How many extensions are installed, the line under the title of the Installed page. */
internal fun installedCount(count: Int): String =
    if (count == 1) Lang.t("1 extension on this phone") else Lang.format("{} extensions on this phone", count)

@Composable
private fun NothingInstalled(onDiscover: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StoreIcon(StoreGlyph.Installed, StorePalette.TextSecondary, size = 52.dp)
        StoreText(Lang.t("No extensions yet"), 18.sp, Modifier.padding(top = 18.dp, bottom = 18.dp), weight = FontWeight.SemiBold)
        StorePill(Lang.t("Discover"), primary = true, onClick = onDiscover)
    }
}

/** An installed extension on its own colours, which are paler while it is off. */
@Composable
private fun InstalledTile(
    listing: ExtensionListing,
    onOpen: () -> Unit,
    onMenu: () -> Unit,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val phase = listing.phase
    val lit = listing.enabled && phase !is ExtensionPhase.Broken
    Box(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(StorePalette.Surface)
            .quietClick(role = Role.Button, onLongClick = onMenu, onClick = onOpen),
    ) {
        ExtensionHaze(listing.iconUrl, brandOf(listing), Modifier.matchParentSize().alpha(if (lit) 0.62f else 0.14f))
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))))
        Column(Modifier.fillMaxSize().padding(start = 14.dp, end = 12.dp, top = 14.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ExtensionIcon(
                    listing.name, listing.iconUrl, listing.brandColor,
                    size = 50.dp, id = listing.id, modifier = Modifier.alpha(if (lit) 1f else 0.55f),
                )
                Spacer(Modifier.weight(1f))
                if (phase is ExtensionPhase.Installing || phase is ExtensionPhase.Updating) {
                    StoreActionButton(listing, {}, {}, onOpen)
                } else {
                    ExtensionSwitch(
                        checked = listing.enabled,
                        onCheckedChange = onToggle,
                        modifier = Modifier.semantics { contentDescription = Lang.name(listing.name) },
                        enabled = phase !is ExtensionPhase.Broken,
                    )
                }
            }
            Spacer(Modifier.height(16.dp).weight(1f))
            StoreText(listing.name, 16.sp, weight = FontWeight.SemiBold, maxLines = 2, lineHeight = 20.sp, color = StorePalette.TextPrimary.copy(alpha = if (lit) 1f else 0.7f))
            Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                if (listing.lossless) {
                    StoreIcon(StoreGlyph.Lossless, if (lit) StorePalette.Accent else StorePalette.TextSecondary, size = 14.dp)
                    Spacer(Modifier.width(6.dp))
                }
                // One that works says what it is; only a problem is worth a status here.
                val colour = extensionStatusColor(listing)
                val fine = colour == StorePalette.TextSecondary
                StoreText(
                    categoryOf(listing).takeIf { fine && listing.enabled } ?: xt(extensionStatusPhrase(listing)), 13.sp,
                    color = if (fine) Color.White.copy(alpha = 0.7f) else colour,
                )
            }
        }
    }
}

/** What a held tile offers. */
@Composable
private fun InstalledMenu(listing: ExtensionListing, onDismiss: () -> Unit, onOpen: () -> Unit, onToggle: () -> Unit, onRemove: () -> Unit) {
    fun chosen(action: () -> Unit) = {
        onDismiss()
        action()
    }
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = "",
                title = listing.name,
                subtitle = listOfNotNull(listing.publisherName, listing.version).joinToString(" · "),
                artwork = { ExtensionIcon(listing.name, listing.iconUrl, listing.brandColor, size = 48.dp, id = listing.id) },
            )
        },
    ) {
        MenuOptionRow(MenuGlyphs.Sliders, Lang.t("Open"), onClick = chosen(onOpen))
        if (listing.phase !is ExtensionPhase.Broken) {
            MenuOptionRow(MenuGlyphs.Power, Lang.t(if (listing.enabled) "Turn off" else "Turn on"), onClick = chosen(onToggle))
        }
        MenuOptionRow(MenuGlyphs.Trash, Lang.t("Remove"), onClick = chosen(onRemove))
    }
}

/** A row with the icon of [listing] at its start and [trailing] at its end. */
@Composable
private fun ExtensionRow(
    listing: ExtensionListing,
    onOpen: () -> Unit,
    trailing: @Composable () -> Unit,
    body: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .quietClick(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ExtensionIcon(listing.name, listing.iconUrl, listing.brandColor, size = 44.dp, id = listing.id)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).padding(end = 12.dp)) { body() }
        trailing()
    }
}

@Composable
private fun UpdateRow(listing: ExtensionListing, onOpen: () -> Unit, onUpdate: () -> Unit) {
    ExtensionRow(listing, onOpen, trailing = { StoreActionButton(listing, {}, onUpdate, onOpen) }) {
        StoreText(listing.name, 16.sp, weight = FontWeight.Medium)
        val versions = listOfNotNull(listing.version, listing.latestVersion).distinct().joinToString(" → ")
        StoreText(Lang.name(versions), 13.sp, Modifier.padding(top = 2.dp), StorePalette.TextSecondary)
    }
}

@Composable
private fun DeveloperRow(
    listing: ExtensionListing,
    onOpen: () -> Unit,
    onApprove: () -> Unit,
    onDangerousMode: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    ExtensionRow(
        listing,
        onOpen,
        trailing = {
            if (listing.statusText == "Needs approval") {
                StorePill(Lang.t("Approve"), primary = true, onClick = onApprove)
            } else {
                ExtensionSwitch(
                    checked = listing.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.semantics { contentDescription = Lang.name(listing.name) },
                )
            }
        },
    ) {
        StoreText(listing.name, 16.sp)
        StoreText(xt(extensionStatusPhrase(listing)), 13.sp, color = extensionStatusColor(listing))
        val dangerous = listing.kind == ExtensionKind.Dangerous ||
            SpotishitPlugins.host?.catalog?.findById(listing.id)?.dangerousModeRequested == true
        if (dangerous) {
            StoreText(
                Lang.t("Dangerous Mode"),
                13.sp,
                color = StorePalette.Warning,
                weight = FontWeight.SemiBold,
                modifier = Modifier.quietClick(onClick = onDangerousMode).padding(top = 4.dp),
            )
        }
    }
}

/**
 * The extensions that need the listener, on one glass card at the top of the Installed tab. Each
 * entry names the extension and its problem in full, with the button that resolves it
 * ([ExtensionIssues.actionLabel]) and a quieter Turn off pill on a row of their own, so long
 * problems and labels are never squeezed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AttentionCard(
    issues: List<Pair<ExtensionListing, ExtensionIssues.Issue>>,
    onOpen: (ExtensionListing) -> Unit,
    onFix: (ExtensionListing, ExtensionIssues.Issue) -> Unit,
    onToggle: (ExtensionListing) -> Unit,
) {
    StoreGlassCard(StorePalette.Warning, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            com.music.spotui.ui.components.AttentionDot(size = 9.dp)
            Spacer(Modifier.width(9.dp))
            StoreText(Lang.t("Needs your attention"), 14.sp, color = StorePalette.Warning, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (issues.size > 1) {
                StoreText(issues.size.toString(), 13.sp, color = StorePalette.Warning, weight = FontWeight.Bold)
            }
        }
        issues.forEachIndexed { index, (listing, issue) ->
            if (index > 0) {
                Spacer(Modifier.padding(top = 14.dp).fillMaxWidth().height(0.5.dp).background(Color.White.copy(alpha = 0.10f)))
            }
            Row(
                Modifier
                    .padding(top = 14.dp)
                    .fillMaxWidth()
                    .quietClick(role = Role.Button) { onOpen(listing) },
                verticalAlignment = Alignment.Top,
            ) {
                ExtensionIcon(listing.name, listing.iconUrl, listing.brandColor, size = 44.dp, id = listing.id)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    StoreText(listing.name, 16.sp, weight = FontWeight.SemiBold)
                    StoreText(
                        xt(Lang.t(issue.problem)),
                        13.5.sp,
                        color = StorePalette.TextPrimary.copy(alpha = 0.72f),
                        maxLines = 4,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 10.dp),
                    ) {
                        StorePill(Lang.t(ExtensionIssues.actionLabel(issue.fix)), primary = true) { onFix(listing, issue) }
                        StoreGlassPill(Lang.t(if (listing.enabled) "Turn off" else "Turn on")) { onToggle(listing) }
                    }
                }
            }
        }
    }
}
