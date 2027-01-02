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

package com.music.spotui.room

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.automix.Automix
import com.music.spotui.data.preferences.getCrossfadeMs
import com.music.spotui.play.SearchOverlay
import com.music.spotui.share.ShareSheet
import com.music.spotui.share.ShareTarget
import com.music.spotui.stream.Lang
import com.music.spotui.tvsync.PairedTv
import com.music.spotui.tvsync.QrCodeBitmap
import com.music.spotui.tvsync.TvRemoteClient
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.tvsync.label
import com.music.spotui.tvsync.ui.QrScannerDialog
import com.music.spotui.tvsync.ui.ScannedCode
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuScrim
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.components.rememberCopyLabel
import com.music.spotui.ui.theme.MenuSurface
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.tv.TvIcons
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * UI entry point and reactive visibility holder for Listen together.
 *
 * When a listener never opens Listen together, only [open], [pendingInviteCode], [leaveQuestion],
 * and [sessionActive] are read: zero [RoomSession] objects, timers, or connections are allocated.
 */
object RoomUi {
    var open by mutableStateOf(false)
        private set

    var pendingInviteCode by mutableStateOf<String?>(null)
        private set

    /** The guest picked music of their own: what happens when they leave for it, and when they stay. */
    internal class LeaveQuestion(val leave: () -> Unit, val stay: () -> Unit)

    internal var leaveQuestion by mutableStateOf<LeaveQuestion?>(null)
        private set

    /** True while a [RoomSession] is asking or inside a room, so bars and menus react cheaply. */
    var sessionActive by mutableStateOf(false)
        internal set

    /** The Jam that a guest hears, which their songs play from, or null. */
    fun guestOf(): String? {
        if (!sessionActive || !RoomGate.isGuest) return null
        return RoomSession.peek()?.state?.value?.owner?.let { RoomWords.room(it.username) }
    }

    /** Opens the Listen together sheet (start sheet when idle, active Jam sheet when in a room). */
    fun show(context: Context) {
        SearchOverlay.sheetOpening()
        RoomSession.get(context)
        open = true
    }

    fun close() {
        open = false
    }

    /** Handles an incoming invite URL or scanned QR code by opening a confirmation question only. */
    fun handleInviteUri(uriText: String?): Boolean {
        val code = RoomAddress.parseInvitation(uriText) ?: return false
        SearchOverlay.sheetOpening()
        // Entering the Jam that one is in would first leave it, and end it for a host who is alone.
        if (RoomSession.peek()?.currentRoom?.state?.value?.roomCode == code) open = true else pendingInviteCode = code
        return true
    }

    /** Opens the Jam sheet after tapping a join-request notification. */
    fun openFromNotification(context: Context) {
        if (RoomSession.peek() != null) {
            SearchOverlay.sheetOpening()
            open = true
        } else {
            show(context)
        }
    }

    /** Asks the guest whether to leave the Jam before other music starts. */
    internal fun askToLeave(leave: () -> Unit, stay: () -> Unit) {
        leaveQuestion = LeaveQuestion(leave, stay)
    }

    internal fun clearInvite() {
        pendingInviteCode = null
    }

    internal fun clearLeave() {
        leaveQuestion = null
    }
}

/** A longer piece that appears in the field at once was pasted, not typed. */
private const val PASTED_LENGTH = 6

private fun onAccentColor(): Color = if (ZiroRed.luminance() > 0.45f) Color(0xFF0C0F11) else Color.White

/**
 * Returns the live Jam status string for the mini player and Now Playing bar, or null when not in a
 * Jam. Reads a single boolean and allocates nothing when unused.
 */
@Composable
fun rememberRoomBarStatus(): String? {
    if (!RoomUi.sessionActive) return null
    val session = RoomSession.peek() ?: return null
    val stage by session.stage.collectAsState()
    val state by session.state.collectAsState()
    val waiting by session.waitingForApproval.collectAsState()
    val lostAt by session.lostAtMs.collectAsState()
    val aside by session.aside.collectAsState()

    var nowMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var pausedSinceMs by remember { mutableLongStateOf(0L) }
    var hostAwaySinceMs by remember { mutableLongStateOf(0L) }

    val isPaused = state != null && !state!!.isPlaying && state!!.currentTrack != null
    val hostDisconnected = state?.users?.firstOrNull { it.isHost }?.isConnected == false

    LaunchedEffect(isPaused) {
        pausedSinceMs = if (isPaused) SystemClock.elapsedRealtime() else 0L
    }
    LaunchedEffect(hostDisconnected) {
        hostAwaySinceMs = if (hostDisconnected) SystemClock.elapsedRealtime() else 0L
    }
    LaunchedEffect(stage, lostAt, isPaused, hostDisconnected) {
        while (stage != RoomStage.IDLE && (lostAt > 0L || isPaused || hostDisconnected)) {
            nowMs = SystemClock.elapsedRealtime()
            delay(1_000L)
        }
    }

    return RoomWords.barStatus(
        stage = stage,
        state = state,
        waitingForApproval = waiting,
        lostAtMs = lostAt,
        nowMs = nowMs,
        isHost = session.isHost,
        isTemporaryHost = session.isTemporaryHost,
        aside = aside,
        hostPausedForMs = if (pausedSinceMs > 0L) (nowMs - pausedSinceMs).coerceAtLeast(0L) else 0L,
        hostDisconnectedForMs = if (hostAwaySinceMs > 0L) (nowMs - hostAwaySinceMs).coerceAtLeast(0L) else 0L,
    )
}

/**
 * Compact Jam participant strip shown at the top of the Queue sheet while in a Jam.
 * Tapping opens the Jam sheet; includes the End Jam / Leave Jam button.
 */
@Composable
fun RoomQueueBanner(onCloseQueue: () -> Unit) {
    if (!RoomUi.sessionActive) return
    val session = RoomSession.peek() ?: return
    val stage by session.stage.collectAsState()
    val state by session.state.collectAsState()
    if (stage != RoomStage.IN_ROOM || state == null) return
    val context = LocalContext.current
    val ownerName = state!!.owner?.username.orEmpty()
    val isRealHost = session.isHost && !session.isTemporaryHost
    var confirmEnd by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ZiroSurfaceRaised)
            .clickable {
                onCloseQueue()
                RoomUi.show(context)
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        PeoplePictures(state!!, large = 32.dp, small = 32.dp, most = 4)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = RoomWords.room(ownerName),
                color = ZiroTextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = RoomWords.people(state!!.users.size),
                color = ZiroTextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(
            onClick = {
                if (isRealHost) {
                    confirmEnd = true
                } else {
                    session.leaveJam()
                }
            },
        ) {
            Text(
                text = if (isRealHost) RoomWords.end() else RoomWords.leave(),
                color = ZiroRed,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }

    if (confirmEnd) {
        EndJamConfirmDialog(
            onConfirm = {
                confirmEnd = false
                session.leaveJam(endForAll = true)
            },
            onDismiss = { confirmEnd = false },
        )
    }
}

/**
 * Returns the "Added by {}" or "Not available" extra subtitle for a queue row while in a Jam,
 * or null outside a Jam.
 */
@Composable
fun rememberRoomQueueRowNote(songSpotifyId: String, songTitle: String): String? {
    if (!RoomUi.sessionActive) return null
    val session = RoomSession.peek() ?: return null
    val state by session.state.collectAsState()
    val missing by session.missingIds.collectAsState()
    val roomState = state ?: return null

    val bareKey = if (songSpotifyId.isNotBlank()) "spotify:track:$songSpotifyId" else ""
    if (bareKey.isNotEmpty() && bareKey in missing) {
        return RoomWords.missing()
    }
    val match = roomState.queue.firstOrNull { t ->
        (bareKey.isNotEmpty() && RoomRules.bareId(t.id) == bareKey) ||
            (bareKey.isEmpty() && t.title == songTitle)
    }
    val by = match?.suggestedBy?.takeIf { it.isNotBlank() }
    return by?.let { RoomWords.by(it) }
}

/**
 * Placed once inside [com.music.spotui.App]'s [SheetsOverAll]. Handles all Listen together sheets,
 * invite confirmation dialogs, notifications, and rare AppNotice events.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomSheetHost() {
    val context = LocalContext.current
    // A session can begin without the sheet, when the app returns to a room, so its start is followed here.
    RoomUi.sessionActive
    val session = RoomSession.peek()

    // Collect one-shot room events only while a session exists.
    if (session != null) {
        LaunchedEffect(session) {
            session.events.collect { event ->
                when (event) {
                    is RoomEvent.JoinRequestArrived, is RoomEvent.JoinRequestCleared -> Unit
                    is RoomEvent.Ended -> AppNotice.show(RoomWords.whyOver(event.code), AppNoticeKind.INFO)
                    RoomEvent.HostCannotPlayTrack -> AppNotice.warning(RoomWords.refused())
                    RoomEvent.HostRoomFull -> AppNotice.warning(RoomWords.full())
                    is RoomEvent.Error -> {
                        if (event.code == "client_too_old") {
                            AppNotice.show(
                                RoomWords.whyNot(event.code),
                                AppNoticeKind.WARNING,
                                5_000L,
                                Lang.t("Update"),
                                Runnable {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse("https://obeliskbots.us/spotishit"))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                },
                            )
                        } else {
                            AppNotice.warning(RoomWords.whyNot(event.code))
                        }
                    }
                }
            }
        }
    }

    if (RoomUi.open) {
        val activeSession = remember(context) { RoomSession.get(context) }
        LaunchedEffect(activeSession) { activeSession.refreshConfigAsync() }
        AppModalBottomSheet(
            onDismissRequest = RoomUi::close,
            containerColor = MenuSurface,
            shape = MenuSheetShape,
            scrimColor = MenuScrim,
            dragHandle = { MenuSheetHandle() },
        ) {
            RoomSheetContent(session = activeSession, onDismiss = RoomUi::close)
        }
    }

    RoomUi.pendingInviteCode?.let { inviteCode ->
        InvitationSheet(
            code = inviteCode,
            onDismiss = RoomUi::clearInvite,
        )
    }

    RoomUi.leaveQuestion?.let { question ->
        val ownerName = session?.state?.value?.owner?.username.orEmpty()
        val stay = {
            RoomUi.clearLeave()
            question.stay()
        }
        AlertDialog(
            onDismissRequest = stay,
            containerColor = MenuSurface,
            titleContentColor = ZiroTextPrimary,
            textContentColor = ZiroTextSecondary,
            title = { Text(RoomWords.leaves(ownerName.ifBlank { RoomWords.host() })) },
            confirmButton = {
                TextButton(
                    onClick = {
                        RoomUi.clearLeave()
                        question.leave()
                    },
                ) {
                    Text(RoomWords.leaveNow(), color = ZiroRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = stay) {
                    Text(Lang.t("Cancel"), color = ZiroTextSecondary)
                }
            },
        )
    }
}

@Composable
private fun RoomSheetContent(session: RoomSession, onDismiss: () -> Unit) {
    val stage by session.stage.collectAsState()
    val state by session.state.collectAsState()
    val knocks by session.knocks.collectAsState()
    val aside by session.aside.collectAsState()
    val waiting by session.waitingForApproval.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp),
    ) {
        if (stage == RoomStage.IDLE || (stage == RoomStage.OPENING && state == null)) {
            StartOrJoinSection(session = session, busy = stage == RoomStage.OPENING, onDismiss = onDismiss)
        } else if (stage == RoomStage.ASKING && state == null) {
            WaitingApprovalSection(session = session, waiting = waiting)
        } else if (state != null) {
            ActiveJamSection(
                session = session,
                state = state!!,
                knocks = knocks,
                aside = aside,
                onDismiss = onDismiss,
            )
        }
    }
}

/** The start page: one tap begins a Jam, a link or code leads into somebody else's. */
@Composable
private fun StartOrJoinSection(session: RoomSession, busy: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var codeInput by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf("") }
    var showScanner by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var joining by remember { mutableStateOf(false) }
    var profileRead by remember { mutableStateOf(false) }
    val working = starting || joining || busy
    LaunchedEffect(Unit) {
        RoomProfile.load(context)
        profileRead = true
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy((-18).dp), verticalAlignment = Alignment.CenterVertically) {
            EmptySeat(size = 64.dp, modifier = Modifier.zIndex(0f))
            key(profileRead) {
                PersonPicture(RoomProfile.name(), RoomProfile.picture(), 88.dp, Modifier.zIndex(1f))
            }
            EmptySeat(size = 64.dp, modifier = Modifier.zIndex(0f))
        }
        Spacer(Modifier.height(18.dp))
        PageTitle(RoomWords.title())
        Spacer(Modifier.height(20.dp))

        if (!RoomAddress.isEnabled()) {
            Text(RoomWords.whyNot("unavailable"), color = ZiroTextSecondary, fontSize = 15.sp, modifier = Modifier.padding(bottom = 12.dp))
            return@Column
        }

        MainButton(RoomWords.start(), busy = starting || busy, enabled = !working) {
            errorText = ""
            starting = true
            scope.launch {
                val err = session.startJam()
                starting = false
                if (err.isNotEmpty()) errorText = RoomWords.whyNot(err)
            }
        }
        Spacer(Modifier.height(12.dp))

        fun join(text: String) {
            if (working || RoomAddress.parseInvitation(text) == null) return
            errorText = ""
            joining = true
            scope.launch {
                val err = session.joinJam(text)
                joining = false
                if (err.isNotEmpty()) errorText = RoomWords.whyNot(err)
            }
        }
        OutlinedTextField(
            value = codeInput,
            onValueChange = { typed ->
                val pasted = typed.length - codeInput.length > PASTED_LENGTH
                codeInput = typed.take(300)
                errorText = ""
                if (pasted) join(codeInput)
            },
            placeholder = { Text(RoomWords.code(), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            shape = CircleShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = ZiroTextPrimary,
                unfocusedTextColor = ZiroTextPrimary,
                focusedPlaceholderColor = ZiroTextSecondary,
                unfocusedPlaceholderColor = ZiroTextSecondary,
                focusedBorderColor = ZiroRed,
                unfocusedBorderColor = ZiroTextSecondary.copy(alpha = 0.45f),
                cursorColor = ZiroRed,
            ),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { join(codeInput) }),
            trailingIcon = {
                when {
                    joining -> CircularProgressIndicator(color = ZiroRed, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    RoomAddress.parseInvitation(codeInput) != null -> TextButton(onClick = { join(codeInput) }, enabled = !working) {
                        Text(RoomWords.join(), color = ZiroRed, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                    }
                    else -> IconButton(onClick = { showScanner = true }) {
                        LineIcon("qr", ZiroTextPrimary, 22.dp, Modifier.semantics { contentDescription = Lang.t("Scan QR code") })
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        ErrorLine(errorText)

        Spacer(Modifier.height(20.dp))
        SmallPrint(RoomWords.seen())
        Spacer(Modifier.height(6.dp))
        SmallPrint(RoomWords.privacy())
        Text(
            text = RoomWords.source(),
            color = ZiroTextSecondary,
            fontSize = 12.sp,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier
                .clickable(role = Role.Button) {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(RoomAddress.SERVER_SOURCE_URL))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }

    if (showScanner) {
        QrScannerDialog(
            onScanned = { scanned ->
                showScanner = false
                if (scanned is ScannedCode.Room) {
                    onDismiss()
                    RoomUi.handleInviteUri(scanned.code)
                }
            },
            onDismiss = { showScanner = false },
        )
    }
}

@Composable
private fun WaitingApprovalSection(session: RoomSession, waiting: Boolean) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            PersonPicture(RoomProfile.name(), RoomProfile.picture(), 88.dp)
            CircularProgressIndicator(color = ZiroRed, strokeWidth = 3.dp, modifier = Modifier.size(100.dp))
        }
        Spacer(Modifier.height(20.dp))
        PageTitle(if (waiting) RoomWords.waiting() else RoomWords.title())
        Spacer(Modifier.height(20.dp))
        QuietButton(Lang.t("Cancel")) { session.leaveJam() }
    }
}

@Composable
private fun ActiveJamSection(
    session: RoomSession,
    state: RoomState,
    knocks: List<RoomJoinRequest>,
    aside: GuestAside,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val owner = state.owner
    val ownerName = owner?.username.orEmpty()
    val ownId = session.currentRoom?.myUserId
    val isRealHost = session.isHost && !session.isTemporaryHost
    val inviteUrl = remember(state.roomCode) { RoomAddress.inviteLink(state.roomCode) }
    var showCode by remember { mutableStateOf(isRealHost && state.users.size <= 1) }
    var confirmEnd by remember { mutableStateOf(false) }
    val transitionsOn = remember(context) {
        isRealHost && (getCrossfadeMs(context) > 0 || Automix.enabled(context))
    }

    // Who wants to come in waits for an answer and stands above everything else.
    if (session.isHost) knocks.forEach { request -> JoinRequestRow(session, request) }

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        PeoplePictures(state, large = 76.dp, small = 56.dp, most = 5)
        Spacer(Modifier.height(14.dp))
        PageTitle(RoomWords.room(ownerName))
        val status = rememberRoomBarStatus()
        if (status != null && status != RoomWords.room(ownerName) && aside != GuestAside.AWAY) {
            Text(
                text = status,
                color = ZiroTextSecondary,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }

    // A guest who paused for themselves, or whose app was started again, comes back with one tap.
    if (!isRealHost && aside == GuestAside.AWAY) {
        Spacer(Modifier.height(16.dp))
        MainButton(RoomWords.away()) { session.rejoin() }
    }

    Spacer(Modifier.height(18.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        MainButton(RoomWords.shareLink(), icon = MenuGlyphs.Share, modifier = Modifier.weight(1f)) {
            onDismiss()
            ShareSheet.openItem(
                kind = ShareTarget.KIND_PLAYLIST,
                title = RoomWords.room(ownerName),
                subtitle = RoomWords.anywhere(),
                coverUrl = "",
                link = inviteUrl,
                // Whoever sees the card can join with a camera. The card takes its colour from the code.
                cover = QrCodeBitmap.generate(inviteUrl, 600, darkColor = lerp(ZiroRed, Color.Black, 0.7f).toArgb()),
            )
        }
        IconButton(
            onClick = { showCode = !showCode },
            modifier = Modifier.size(50.dp).clip(CircleShape).background(if (showCode) ZiroTextPrimary else ZiroSurfaceRaised),
        ) {
            LineIcon("qr", if (showCode) MenuSurface else ZiroTextPrimary, 22.dp, Modifier.semantics { contentDescription = RoomWords.picture() })
        }
    }
    if (showCode) InvitationCode(state.roomCode, inviteUrl)

    if (transitionsOn) {
        Text(
            text = RoomWords.transitions(),
            color = ZiroTextSecondary,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
        )
    }

    Spacer(Modifier.height(22.dp))
    SectionTitle(RoomWords.people(state.users.size))
    state.users.sortedByDescending { it.userId == owner?.userId }.forEach { user ->
        val isOwner = user.userId == owner?.userId
        val canKick = session.isHost && user.userId != ownId && !(session.isTemporaryHost && isOwner)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
        ) {
            ParticipantAvatar(user = user, size = 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = Lang.name(user.username),
                    color = ZiroTextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(
                        if (isOwner) RoomWords.host() else RoomWords.guest(),
                        RoomWords.you().takeIf { user.userId == ownId },
                    ).joinToString(" • "),
                    color = if (isOwner) ZiroRed else ZiroTextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
            }
            if (canKick) {
                IconButton(onClick = { session.kickUser(user.userId) }) {
                    Icon(
                        MenuGlyphs.Cross,
                        contentDescription = RoomWords.remove(user.username),
                        tint = ZiroTextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }

    if (isRealHost) {
        Spacer(Modifier.height(18.dp))
        SectionTitle(RoomWords.settings())
        SettingsSwitchRow(
            label = RoomWords.control(),
            checked = state.settings?.guestsControl == true,
            onCheckedChange = { session.updateSettings(guestsControl = it) },
        )
        SettingsSwitchRow(
            label = RoomWords.open(),
            checked = state.settings?.openDoor == true,
            onCheckedChange = { session.updateSettings(openDoor = it) },
        )
    }
    Text(
        text = RoomWords.anyone(),
        color = ZiroTextSecondary,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 8.dp),
    )

    Spacer(Modifier.height(18.dp))
    QuietButton(if (isRealHost) RoomWords.end() else RoomWords.leave(), Modifier.fillMaxWidth()) {
        if (isRealHost) {
            confirmEnd = true
        } else {
            session.leaveJam()
            onDismiss()
        }
    }

    if (confirmEnd) {
        EndJamConfirmDialog(
            onConfirm = {
                confirmEnd = false
                session.leaveJam(endForAll = true)
                onDismiss()
            },
            onDismiss = { confirmEnd = false },
        )
    }
}

/** Somebody who waits to be let in. */
@Composable
private fun JoinRequestRow(session: RoomSession, request: RoomJoinRequest) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(ZiroSurfaceRaised)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PersonPicture(request.username, request.picture, 44.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                text = RoomWords.wants(request.username, request.removedBefore),
                color = ZiroTextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton(RoomWords.decline(), Modifier.weight(1f)) { session.rejectJoin(request.userId) }
            MainButton(RoomWords.accept(), modifier = Modifier.weight(1f)) { session.approveJoin(request.userId) }
        }
    }
}

/** The code for somebody in the same room: to scan, to read out, to copy, or for the TV. */
@Composable
private fun InvitationCode(roomCode: String, inviteUrl: String) {
    val context = LocalContext.current
    val copyLabel = rememberCopyLabel("Copy link")
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(top = 18.dp)) {
        val picture = remember(inviteUrl) { QrCodeBitmap.generateImageBitmap(inviteUrl, sizePx = 512, highCorrection = true) }
        if (picture != null) {
            Image(
                bitmap = picture,
                contentDescription = RoomWords.picture(),
                modifier = Modifier.size(196.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).padding(12.dp),
            )
        }
        Text(
            text = RoomWords.formatCode(roomCode),
            color = ZiroTextPrimary,
            fontSize = 22.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp,
            modifier = Modifier.padding(top = 12.dp),
        )
        TextButton(
            onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText(RoomWords.title(), inviteUrl))
                copyLabel.confirm()
            },
        ) {
            Text(Lang.t(copyLabel.text), color = ZiroRed, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, modifier = copyLabel.keepsSize)
        }
        remember { TvSyncStore.pairedTvs(context) }.forEach { tv -> TvInviteRow(tv, roomCode) }
    }
}

/** Brings a paired TV into the Jam. It shows among the people once it is there. */
@Composable
private fun TvInviteRow(tv: PairedTv, code: String) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, enabled = !asking) {
                asking = true
                scope.launch {
                    TvRemoteClient.command(tv, "jam", mapOf("code" to code))
                        .onFailure { AppNotice.error(Lang.format("Couldn't reach {}", tv.label)) }
                    asking = false
                }
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 6.dp),
    ) {
        Icon(TvIcons.Tv, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            text = Lang.name(tv.label),
            color = ZiroTextPrimary,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (asking) CircularProgressIndicator(color = ZiroRed, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun SettingsSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Switch) { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = ZiroTextPrimary,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = onAccentColor(),
                checkedTrackColor = ZiroRed,
            ),
        )
    }
}

/** The picture of somebody in the Jam. It is pale while their connection is gone. */
@Composable
internal fun ParticipantAvatar(user: UserInfo, size: Dp, modifier: Modifier = Modifier) =
    PersonPicture(user.username, user.picture, size, if (user.isConnected) modifier else modifier.alpha(0.45f))

/** A round profile picture. The first letters of the name lie below it and show while it loads, or when there is none. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun PersonPicture(name: String, picture: String?, size: Dp, modifier: Modifier = Modifier, ring: Color = MenuSurface) {
    val color = remember(name) { Color(RoomRules.avatarColor(name)) }
    val initials = remember(name) { RoomRules.avatarInitials(name) }
    val edge = if (size >= 56.dp) 3.dp else 2.dp
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(size).clip(CircleShape).background(ring).padding(edge).clip(CircleShape).background(color),
    ) {
        Text(
            text = initials,
            color = Color.White,
            fontSize = with(LocalDensity.current) { (size * 0.38f).toSp() },
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics {},
        )
        if (!picture.isNullOrEmpty()) {
            GlideImage(
                model = picture,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = LeanArtwork.transform,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Everybody in the Jam side by side, overlapping: the host first with a ring in the accent colour. */
@Composable
private fun PeoplePictures(state: RoomState, large: Dp, small: Dp, most: Int) {
    val ownerId = state.owner?.userId
    val people = state.users.sortedByDescending { it.userId == ownerId }
    val shown = if (people.size > most) most - 1 else people.size
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(-small * 0.28f),
        modifier = Modifier.clearAndSetSemantics {},
    ) {
        people.take(shown).forEachIndexed { at, user ->
            key(user.userId) {
                val first = user.userId == ownerId
                PersonPicture(
                    user.username,
                    user.picture,
                    if (first) large else small,
                    Modifier.zIndex((people.size - at).toFloat()).then(if (user.isConnected) Modifier else Modifier.alpha(0.45f)),
                    ring = if (first && large != small) ZiroRed else MenuSurface,
                )
            }
        }
        if (people.size > shown) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(small).clip(CircleShape).background(MenuSurface).padding(2.dp).clip(CircleShape).background(ZiroSurfaceRaised),
            ) {
                Text(
                    text = "+${people.size - shown}",
                    color = ZiroTextPrimary,
                    fontSize = with(LocalDensity.current) { (small * 0.34f).toSp() },
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A place in the Jam that nobody has taken yet. */
@Composable
private fun EmptySeat(size: Dp, modifier: Modifier = Modifier) {
    val color = ZiroTextSecondary
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(size).drawBehind {
            val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))
            drawCircle(color.copy(alpha = 0.6f), radius = this.size.minDimension / 2 - 1.dp.toPx(), style = Stroke(1.5.dp.toPx(), pathEffect = dash))
        },
    ) {
        Icon(MenuGlyphs.Plus, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun PageTitle(text: String) = Text(
    text = text,
    color = ZiroTextPrimary,
    fontSize = 24.sp,
    lineHeight = 29.sp,
    fontWeight = FontWeight.Bold,
    textAlign = TextAlign.Center,
    maxLines = 3,
    overflow = TextOverflow.Ellipsis,
    modifier = Modifier.semantics { heading() },
)

@Composable
private fun SectionTitle(text: String) = Text(
    text = text,
    color = ZiroTextPrimary,
    fontSize = 16.sp,
    fontWeight = FontWeight.Bold,
    modifier = Modifier.padding(bottom = 6.dp).semantics { heading() },
)

@Composable
private fun SmallPrint(text: String) =
    Text(text, color = ZiroTextSecondary, fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)

@Composable
private fun ErrorLine(text: String) {
    if (text.isEmpty()) return
    Text(
        text = text,
        color = Color(0xFFFF8A80),
        fontSize = 14.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** The one button of a page that leads on. */
@Composable
private fun MainButton(
    label: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    icon: ImageVector? = null,
    busy: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = ZiroRed,
            contentColor = onAccentColor(),
            disabledContainerColor = if (busy) ZiroRed else ZiroRed.copy(alpha = 0.4f),
            disabledContentColor = onAccentColor(),
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
        modifier = modifier.heightIn(min = 50.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(color = onAccentColor(), strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            return@Button
        }
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(label, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun QuietButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        border = BorderStroke(1.dp, ZiroTextSecondary.copy(alpha = 0.5f)),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
        modifier = modifier.heightIn(min = 50.dp),
    ) {
        Text(label, color = ZiroTextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun EndJamConfirmDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MenuSurface,
        titleContentColor = ZiroTextPrimary,
        textContentColor = ZiroTextSecondary,
        title = { Text(RoomWords.end()) },
        text = { Text(RoomWords.sure()) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(RoomWords.end(), color = ZiroRed, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(Lang.t("Cancel"), color = ZiroTextSecondary)
            }
        },
    )
}

/**
 * What an opened link or a scanned code leads to: whose Jam it is, and one button to enter it. It is
 * never entered without that tap, because a web page could otherwise learn the name of its visitor.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InvitationSheet(code: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = remember(context) { RoomSession.get(context) }
    var found by remember(code) { mutableStateOf<RoomPreviewPayload?>(null) }
    var working by remember(code) { mutableStateOf(false) }
    var errorText by remember(code) { mutableStateOf("") }
    val elsewhere = session.stage.collectAsState().value == RoomStage.IN_ROOM && !working
    val endsOwn = elsewhere && session.isHost && !session.isTemporaryHost
    LaunchedEffect(code) {
        val (preview, error) = session.preview(code)
        found = preview
        if (error.isNotEmpty()) errorText = RoomWords.whyNot(error)
    }

    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MenuSurface,
        shape = MenuSheetShape,
        scrimColor = MenuScrim,
        dragHandle = { MenuSheetHandle() },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp),
        ) {
            val host = found
            if (host != null) PersonPicture(host.hostName, host.hostPicture, 104.dp) else EmptySeat(104.dp)
            Spacer(Modifier.height(18.dp))
            PageTitle(RoomWords.joinNamed(host?.hostName.orEmpty()))
            if (host != null && host.people > 1) {
                Text(RoomWords.people(host.people), color = ZiroTextSecondary, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
            }
            ErrorLine(errorText)
            Spacer(Modifier.height(22.dp))
            MainButton(
                label = when {
                    endsOwn -> RoomWords.endAndJoin()
                    elsewhere -> RoomWords.leaveAndJoin()
                    else -> RoomWords.join()
                },
                busy = working,
                enabled = !working,
            ) {
                working = true
                errorText = ""
                scope.launch {
                    if (endsOwn) session.leaveJam(endForAll = true)
                    val err = session.joinJam(code)
                    working = false
                    if (err.isEmpty()) {
                        onDismiss()
                        RoomUi.show(context)
                    } else {
                        errorText = RoomWords.whyNot(err)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            QuietButton(Lang.t("Cancel"), Modifier.fillMaxWidth(), onClick = onDismiss)
            Spacer(Modifier.height(16.dp))
            SmallPrint(RoomWords.seen())
        }
    }
}
