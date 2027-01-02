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

package com.music.spotui.ui.desk

import android.app.AlertDialog
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.music.spotui.connect.ConnectManager
import com.music.spotui.desk.DeskAddresses
import com.music.spotui.desk.DeskDirect
import com.music.spotui.desk.DeskLink
import com.music.spotui.desk.DeskPairing
import com.music.spotui.desk.DeskStore
import com.music.spotui.desk.LinkedDesk
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.modes.SpotifyMode
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.AppAlert
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SettingsKit
import com.music.spotui.tvsync.TvCompanionService
import com.music.spotui.tvsync.TvPairingUri
import com.music.spotui.tvsync.ui.QrScannerDialog
import com.music.spotui.tvsync.ui.ScannedCode
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.components.SettingsDivider
import com.music.spotui.ui.components.SettingsGroup
import com.music.spotui.ui.components.SettingsHeader
import com.music.spotui.ui.components.SettingsLook
import com.music.spotui.ui.components.SettingsPressRow
import com.music.spotui.ui.components.SettingsRow
import com.music.spotui.ui.components.SettingsSwitchRow
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.window.backgroundToEdge
import com.music.spotui.ui.window.insidePage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The listener's computers: those that are linked, the scanner for the code of a new one, the addresses at
 * which it finds this phone, and the question whether it may be linked. A computer without a code can only
 * ask while this page is on the screen.
 */
@Composable
internal fun ComputerScreen(onBack: () -> Unit, onTvCode: (TvPairingUri) -> Unit = {}) {
    val context = LocalContext.current
    val desks = DeskStore.flow.collectAsState().value ?: remember { DeskStore.all(context) }
    val connected by DeskLink.connected.collectAsState()
    val reachable by DeskStore.background.collectAsState()
    val invitation by DeskPairing.invitation.collectAsState()
    var scans by rememberSaveable { mutableStateOf(false) }
    var directFromPc by remember { mutableStateOf(DeskDirect.enabled(context)) }

    LifecycleStartEffect(Unit) {
        DeskPairing.pageShown(context, true)
        onStopOrDispose { DeskPairing.pageShown(context, false) }
    }
    Question()
    if (scans) {
        QrScannerDialog(
            onScanned = { scanned ->
                scans = false
                when (scanned) {
                    is ScannedCode.Computer -> DeskPairing.invite(context, scanned.code)
                    is ScannedCode.Tv -> onTvCode(scanned.uri)
                    is ScannedCode.Room -> com.music.spotui.room.RoomUi.handleInviteUri(scanned.code)
                }
            },
            onDismiss = { scans = false },
            forComputer = true,
        )
    }

    Box(Modifier.fillMaxSize().backgroundToEdge(SettingsLook.Background)) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .insidePage()
                .padding(bottom = bottomChromeInset()),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .padding(start = 8.dp, top = 6.dp)
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onBack),
            ) { LineIcon("back", SettingsLook.Text, 24.dp, Modifier.semantics { contentDescription = Lang.t("Back") }) }
            Text(
                Lang.t("Computer"),
                color = SettingsLook.Text,
                fontSize = 30.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 14.dp),
            )
            val expected = invitation
            if (expected != null) Linking(expected.code.name)
            if (desks.isEmpty()) {
                if (expected == null) Empty { scans = true }
            } else {
                SettingsGroup {
                    desks.forEachIndexed { at, desk ->
                        if (at > 0) SettingsDivider()
                        DeskRow(desk, desk.pairId in connected)
                    }
                }
            }
            Addresses()
            if (desks.isNotEmpty()) {
                SettingsGroup(Modifier.padding(top = 24.dp)) {
                    SettingsRow("Scan QR code", onClick = { scans = true }, icon = "qr")
                    SettingsDivider()
                    SettingsSwitchRow(
                        "Stay connected in the background",
                        checked = reachable,
                        onChange = { on ->
                            DeskStore.setBackground(context, on)
                            TvCompanionService.syncServiceState(context)
                        },
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        Lang.t("Use this computer for Direct and extensions"),
                        checked = directFromPc,
                        onChange = { on ->
                            directFromPc = on
                            DeskDirect.setEnabled(context, on)
                        },
                    )
                }
            }
        }
    }
}

/** What the page shows before a computer is linked. */
@Composable
private fun Empty(onScan: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
    ) {
        LineIcon("computer", SettingsLook.Muted, 56.dp)
        Headline(Lang.t("Open Spoti on your computer"))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(top = 22.dp)
                .clip(CircleShape)
                .background(ZiroRed)
                .clickable(role = Role.Button, onClick = onScan)
                .padding(horizontal = 24.dp, vertical = 14.dp),
        ) {
            LineIcon("qr", onAccent(), 20.dp)
            Text(Lang.t("Scan QR code"), color = onAccent(), fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.padding(start = 10.dp))
        }
    }
}

/** The computer [name] is looked for, after its code was read. */
@Composable
private fun Linking(name: String) {
    val context = LocalContext.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
    ) {
        CircularProgressIndicator(Modifier.redrawnAlone().size(40.dp), color = SettingsLook.Accent, strokeWidth = 3.dp)
        Headline(Lang.format("Linking with {}…", name.ifEmpty { Lang.t("Computer") }))
        // Without it the computer does not find this phone by itself, but at one of the addresses below.
        val missing = remember { missingConnect(context) }
        if (missing != null) {
            Text(Lang.t(missing), color = SettingsLook.Muted, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun Headline(text: String) {
    Text(
        text,
        color = SettingsLook.Text,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 14.dp),
    )
}

/** Why this phone is not among the devices of the listener's account, or null when it can be. */
private fun missingConnect(context: Context): String? = when {
    SpotifySession.spDc(context).isBlank() -> "Not signed in"
    !SpotifyMode.enabled(context) || !ConnectManager.isConnectEnabled(context) ||
        com.music.spotui.play.PrivateSession.active(context) -> "Spotify Connect is off"
    else -> null
}

@Composable
private fun DeskRow(desk: LinkedDesk, connected: Boolean) {
    val context = LocalContext.current
    SettingsPressRow(onClick = null) {
        LineIcon("computer", SettingsLook.Text)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(Lang.name(desk.name), color = SettingsLook.Text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (connected) Text(Lang.t("Connected"), color = SettingsLook.Accent, fontSize = 13.sp, maxLines = 1)
        }
        Text(
            Lang.t("Unlink"),
            color = SettingsLook.Muted,
            fontSize = 15.sp,
            maxLines = 1,
            modifier = Modifier
                .clip(CircleShape)
                .clickable(role = Role.Button) {
                    AppAlert.confirm(context, Lang.format("Unlink {}?", desk.name), "", "Unlink") { DeskLink.unlink(context, desk) }
                }
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }
}

/** Where a computer finds this phone, for one that does not find it by itself. */
@Composable
private fun Addresses() {
    val context = LocalContext.current
    var changes by remember { mutableStateOf(0) }
    DisposableEffect(context) {
        val networks = context.getSystemService(ConnectivityManager::class.java)
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                changes++
            }

            override fun onLost(network: Network) {
                changes++
            }
        }
        runCatching { networks.registerDefaultNetworkCallback(listener) }
        onDispose { runCatching { networks.unregisterNetworkCallback(listener) } }
    }
    val addresses by produceState(emptyList<DeskAddresses.Address>(), changes) {
        value = withContext(Dispatchers.IO) { DeskAddresses.named() }
    }
    if (addresses.isEmpty()) return
    SettingsHeader("This phone")
    SettingsGroup {
        addresses.forEachIndexed { at, address ->
            if (at > 0) SettingsDivider(16.dp)
            SettingsRow(if (address.tailscale) "Tailscale" else "Wi-Fi", onClick = null, value = Lang.name(address.text))
        }
    }
}

/** Asks whether the computer that shows the same number may be linked. */
@Composable
private fun Question() {
    val request = DeskPairing.request.collectAsState().value ?: return
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(request) {
        // The listener looks at the computer meanwhile.
        view.keepScreenOn = true
        val dialog = ask(context, request)
        onDispose {
            view.keepScreenOn = false
            dialog.dismiss()
        }
    }
}

private fun ask(context: Context, request: DeskPairing.Request): AlertDialog {
    val number = TextView(context).apply {
        text = request.code.chunked(3).joinToString(" ")
        contentDescription = request.code.toList().joinToString(" ")
        gravity = Gravity.CENTER
        setTextColor(SettingsKit.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        letterSpacing = 0.06f
        val space = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20f, resources.displayMetrics).toInt()
        setPadding(space, space, space, 0)
    }
    return AppAlert.builder(context)
        .setTitle(Lang.format("Link {}?", request.name))
        .setView(number)
        .setNegativeButton(Lang.t("Cancel")) { _, _ -> request.answer(false) }
        .setPositiveButton(Lang.t("Link")) { _, _ -> request.answer(true) }
        .setOnCancelListener { request.answer(false) }
        .show()
}
