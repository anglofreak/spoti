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

package com.music.spotui.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.music.spotui.room.GuestAside
import com.music.spotui.room.ParticipantAvatar
import com.music.spotui.room.RoomAddress
import com.music.spotui.room.RoomEvent
import com.music.spotui.room.RoomRules
import com.music.spotui.room.RoomSession
import com.music.spotui.room.RoomStage
import com.music.spotui.room.RoomState
import com.music.spotui.room.RoomUi
import com.music.spotui.room.RoomWords
import com.music.spotui.room.UserInfo
import com.music.spotui.room.rememberRoomBarStatus
import com.music.spotui.stream.Lang
import com.music.spotui.tvsync.QrCodeBitmap
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.launch

/** So many people are seen at once; the rows of more take the focus, so the remote can scroll them. */
private const val PEOPLE_SEEN = 6

/**
 * "Listen together" on the TV: the way into a Jam by its code, and the Jam with its people and the
 * picture that lets others in the room join. The TV follows; a Jam is started on a phone or computer.
 */
@Composable
internal fun TvJamScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val session = remember { RoomSession.get(context) }
    val stage by session.stage.collectAsState()
    val state by session.state.collectAsState()
    LaunchedEffect(session) { session.refreshConfigAsync() }

    Column(Modifier.fillMaxSize().background(ZiroBackground).padding(horizontal = 42.dp, vertical = 28.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(MenuGlyphs.Jam, contentDescription = null, tint = TvColors.accent(), modifier = Modifier.size(34.dp))
            Spacer(Modifier.width(14.dp))
            Text(
                text = state?.let { roomName(it) } ?: RoomWords.title(),
                color = ZiroTextPrimary,
                fontFamily = AppTitle,
                fontSize = 30.sp,
                fontWeight = FontWeight.Black,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TvFocusPill(label = "Back", onClick = onBack)
        }
        val inside = state
        when {
            inside != null -> InJam(session, inside)
            stage == RoomStage.ASKING -> Waiting(session)
            else -> JoinJam(session, busy = stage == RoomStage.OPENING)
        }
    }
}

private fun roomName(state: RoomState): String = RoomWords.room(state.owner?.username.orEmpty())

/** The first focus of a part of the page. The parts replace each other, and the focus goes with the one that leaves. */
@Composable
private fun rememberFirstFocus(): FocusRequester {
    val first = remember { FocusRequester() }
    val page = LocalTvPageFocus.current
    LaunchedEffect(Unit) { page?.open { first.requestFocus() } }
    return first
}

@Composable
private fun JoinJam(session: RoomSession, busy: Boolean) {
    val scope = rememberCoroutineScope()
    val first = rememberFirstFocus()
    var code by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    fun join() {
        if (busy) return
        val asked = RoomAddress.parseInvitation(code)
        error = if (asked == null) RoomWords.whyNot("invalid_room_code") else ""
        if (asked != null) scope.launch { session.joinJam(asked).let { if (it.isNotEmpty()) error = RoomWords.whyNot(it) } }
    }

    Column(
        Modifier.width(520.dp).verticalScroll(rememberScrollState()).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TvField(RoomWords.code(), code, { code = it.take(300) }, KeyboardCapitalization.Characters, Modifier.focusRequester(first))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvFocusPill(label = RoomWords.join(), selected = true, onClick = ::join)
            Spacer(Modifier.width(14.dp))
            if (busy) CircularProgressIndicator(color = TvColors.accent(), strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            else Text(error, color = Color(0xFFFF8A80), fontFamily = AppSans, fontSize = 15.sp)
        }
        Text(RoomWords.seen(), color = ZiroTextSecondary, fontFamily = AppSans, fontSize = 13.sp, lineHeight = 18.sp)
        Text(RoomWords.privacy(), color = ZiroTextSecondary, fontFamily = AppSans, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

/** A line of text that is written after a press on it, so the keyboard does not open when the remote only passes. */
@Composable
private fun TvField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    capitals: KeyboardCapitalization,
    modifier: Modifier = Modifier,
) {
    var editing by remember { mutableStateOf(false) }
    val box = remember { FocusRequester() }
    val field = remember { FocusRequester() }
    // The box takes the focus back, and the field that lost it goes.
    val done = { runCatching { box.requestFocus() }.onFailure { editing = false }; Unit }
    BackHandler(enabled = editing, onBack = done)
    TvFocusableSurface(
        onClick = { editing = true },
        shape = RoundedCornerShape(12.dp),
        containerColor = TvColors.tileFill(),
        focusedContainerColor = Color.White,
        focusedScale = 1.01f,
        modifier = modifier.fillMaxWidth().focusRequester(box),
    ) { focused ->
        val ink = if (focused || editing) Color(0xFF0E1114) else Color.White
        val style = TextStyle(color = ink, fontFamily = AppSans, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Column(
            Modifier.fillMaxWidth().background(if (editing) Color.White else Color.Transparent).padding(horizontal = 18.dp, vertical = 10.dp),
        ) {
            Text(label, color = ink.copy(alpha = 0.6f), fontFamily = AppSans, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            if (editing) {
                // The field reports "not focused" once when it appears.
                val held = remember { booleanArrayOf(false) }
                LaunchedEffect(Unit) { runCatching { field.requestFocus() }.onFailure { editing = false } }
                BasicTextField(
                    value = value,
                    onValueChange = onChange,
                    singleLine = true,
                    textStyle = style,
                    cursorBrush = SolidColor(TvColors.brandRed),
                    keyboardOptions = KeyboardOptions(capitalization = capitals, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { done() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(field).onFocusChanged {
                        if (it.isFocused) held[0] = true else if (held[0]) editing = false
                    },
                )
            } else {
                Text(Lang.name(value.ifEmpty { " " }), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun Waiting(session: RoomSession) {
    val first = rememberFirstFocus()
    Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
        CircularProgressIndicator(color = TvColors.accent(), strokeWidth = 3.dp, modifier = Modifier.size(38.dp))
        Spacer(Modifier.height(18.dp))
        Text(RoomWords.waiting(), color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(22.dp))
        TvFocusPill(label = "Cancel", onClick = { session.leaveJam() }, modifier = Modifier.focusRequester(first))
    }
}

@Composable
private fun InJam(session: RoomSession, state: RoomState) {
    val first = rememberFirstFocus()
    val aside by session.aside.collectAsState()
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        Column(Modifier.weight(1f)) {
            Text(RoomWords.people(state.users.size), color = ZiroTextSecondary, fontFamily = AppSans, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(state.users, key = { it.userId }) { person ->
                    if (state.users.size <= PEOPLE_SEEN) Person(person)
                    else TvFocusableSurface(onClick = {}, containerColor = Color.Transparent, focusedScale = 1.01f, modifier = Modifier.fillMaxWidth()) { Person(person) }
                }
            }
            Spacer(Modifier.height(12.dp))
            rememberRoomBarStatus()?.takeIf { it != roomName(state) && aside != GuestAside.AWAY }?.let {
                Text(it, color = TvColors.accent(), fontFamily = AppSans, fontSize = 15.sp, modifier = Modifier.padding(bottom = 12.dp))
            }
            TvPillRow {
                if (aside == GuestAside.AWAY) {
                    TvFocusPill(
                        label = RoomWords.away(),
                        selected = true,
                        onClick = {
                            // This button goes away, and the focus would go with it.
                            first.requestFocus()
                            session.rejoin()
                        },
                    )
                }
                TvFocusPill(label = RoomWords.leave(), onClick = { session.leaveJam() }, modifier = Modifier.focusRequester(first))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(RoomWords.inviteOthers(), color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            val picture = remember(state.roomCode) { QrCodeBitmap.generateImageBitmap(RoomAddress.inviteLink(state.roomCode), sizePx = 512, highCorrection = true) }
            Box(Modifier.size(230.dp).clip(RoundedCornerShape(18.dp)).background(Color.White).padding(14.dp)) {
                if (picture != null) Image(picture, contentDescription = RoomWords.picture(), modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(12.dp))
            Text(RoomWords.formatCode(state.roomCode), color = ZiroTextPrimary, fontFamily = AppTitle, fontSize = 24.sp, fontWeight = FontWeight.Black)
        }
    }
}

@Composable
private fun Person(person: UserInfo) {
    Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        ParticipantAvatar(person, 40.dp)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(Lang.name(person.username), color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (person.isHost) RoomWords.host() else RoomWords.guest(),
                color = if (person.isHost) TvColors.accent() else ZiroTextSecondary,
                fontFamily = AppSans,
                fontSize = 13.sp,
            )
        }
    }
}

/** What a Jam has to say on any page of the TV: why it ended, and whether to leave it for other music. */
@Composable
internal fun TvJamHost() {
    // A session begins without the page as well, when the TV returns to a room or the phone sends one.
    RoomUi.sessionActive
    val session = RoomSession.peek() ?: return
    LaunchedEffect(session) {
        session.events.collect { event ->
            when (event) {
                is RoomEvent.Ended -> AppNotice.show(RoomWords.whyOver(event.code), AppNoticeKind.INFO)
                is RoomEvent.Error -> AppNotice.warning(RoomWords.whyNot(event.code))
                RoomEvent.HostCannotPlayTrack -> AppNotice.warning(RoomWords.refused())
                // The rest is said to a host.
                else -> Unit
            }
        }
    }
    val question = RoomUi.leaveQuestion ?: return
    val state by session.state.collectAsState()
    val stay = {
        RoomUi.clearLeave()
        question.stay()
    }
    Dialog(onDismissRequest = stay) {
        CompositionLocalProvider(LocalTvPageFocus provides null) {
            val first = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            Column(
                Modifier.width(420.dp).clip(RoundedCornerShape(20.dp)).background(ZiroSurface)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp)).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val host = state?.owner?.username.orEmpty().ifBlank { RoomWords.host() }
                Text(RoomWords.leaves(host), color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Box(Modifier.focusRequester(first)) {
                    TvDialogActionRow(RoomWords.leaveNow()) {
                        RoomUi.clearLeave()
                        question.leave()
                    }
                }
                TvDialogActionRow("Cancel", stay)
            }
        }
    }
}
