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
package com.music.spotui.ui.smart

import android.content.Context
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.music.spotui.automix.AutomixStore
import com.music.spotui.playlistedit.EditPageTopBar
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.smart.Criteria
import com.music.spotui.smart.SmartLibrary
import com.music.spotui.smart.SmartNeeds
import com.music.spotui.smart.SmartPlaylist
import com.music.spotui.stream.Lang
import com.music.spotui.tags.SongTags
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.CoversWindowsBelow
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.partOfRow
import com.music.spotui.ui.components.switchRow
import com.music.spotui.ui.create.EdgeToEdgeWindow
import com.music.spotui.ui.extensions.ExtensionSwitch
import com.music.spotui.ui.navigation.PageInOwnWindow
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.screens.PlaylistSheetHandle
import com.music.spotui.ui.screens.PlaylistSheetShape
import com.music.spotui.ui.screens.SortBySheet
import com.music.spotui.ui.screens.SortSheetRow
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.insideWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** What the rules can name, read once when the editor opens. */
internal class RuleChoices(
    val tags: List<String> = emptyList(),
    /** The names of the playlists by their ids. */
    val playlists: Map<String, String> = emptyMap(),
    /** Whether the tempo of most songs is known. */
    val tempos: Boolean = false,
    /** Whether there can be liked songs. */
    val likes: Boolean = true,
) {
    /** The fields offered for a new rule: those that most songs have, and any that the rules use already. */
    fun fields(rows: List<RuleRow>): List<RuleField> {
        val used = rows.mapNotNullTo(HashSet()) { (it as? EditedRule)?.field }
        return RuleField.entries.filter { field ->
            field in used || when (field) {
                RuleField.TAG -> tags.isNotEmpty()
                RuleField.PLAYLIST -> playlists.isNotEmpty()
                RuleField.BPM -> tempos
                RuleField.LIKED, RuleField.DATE_LIKED -> likes
                else -> true
            }
        }
    }

    /** The orders offered, and [current], which the rules use already. */
    fun orders(current: SmartOrder?): List<SmartOrder> = SmartOrder.entries.filter { order ->
        order == current || when (order) {
            SmartOrder.BPM -> tempos
            SmartOrder.RECENTLY_LIKED -> likes
            else -> true
        }
    }
}

/**
 * Counts the songs that match while rules are edited. It holds the listener's songs for as long as
 * the editor is open and reads them again only when a rule asks for something that was not read.
 */
@Stable
internal class RuleCounter(private val context: Context) {
    private var library: SmartLibrary? = null

    suspend fun count(criteria: Criteria): Int {
        val needs = SmartNeeds.of(criteria)
        val held = library?.takeIf { it.needs.cover(needs) }
            ?: SmartLibrary.read(context, library?.needs?.plus(needs) ?: needs).also { library = it }
        return withContext(Dispatchers.Default) { held.find(criteria, seed = "") { ensureActive() }.matching }
    }

    /** Whether Automix knows the tempo of at least half of the songs. */
    suspend fun knowsTempos(): Boolean = withContext(Dispatchers.IO) {
        val songs = library?.size ?: return@withContext false
        songs > 0 && AutomixStore.tempos(context).size * 2 >= songs
    }
}

/**
 * The page that changes the rules of [list], or makes those of a new smart playlist: its name, the
 * rules, the order and the most songs. The bar above says how many songs match now. [count] is
 * given by tests.
 */
@Composable
internal fun SmartEditor(list: SmartPlaylist?, onSave: (String, Criteria) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val counter = remember { RuleCounter(context.applicationContext) }
    val before = remember { SmartDraft.of(list?.criteria() ?: SmartDraft().criteria()) }
    var draft by remember { mutableStateOf(before) }
    var name by remember { mutableStateOf(list?.name.orEmpty()) }
    var matching by remember { mutableStateOf<Int?>(null) }
    var asksToLeave by remember { mutableStateOf(false) }
    val criteria = draft.criteria()
    LaunchedEffect(criteria.expression) {
        // A number that is being typed is not counted after each digit.
        if (matching != null) delay(200)
        matching = counter.count(criteria)
    }
    val counted = matching != null
    val choices by produceState(RuleChoices(), counted) { value = choicesOf(context, counter) }

    // The title lies in the middle of the bar and keeps clear of the button at its end, whose width depends on the language.
    var buttonWidth by remember { mutableIntStateOf(0) }

    fun leave() {
        if (draft != before || name != list?.name.orEmpty()) asksToLeave = true else onDismiss()
    }
    Dialog(onDismissRequest = ::leave, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        EdgeToEdgeWindow(resize = false)
        CoversWindowsBelow()
        Box(Modifier.fillMaxSize().background(AppBackground)) {
            PageInOwnWindow {
                Column(Modifier.fillMaxSize().insideWindow()) {
                    EditPageTopBar(
                        title = "",
                        onBack = ::leave,
                        center = { EditorTitle(Lang.t(if (list == null) "Smart playlist" else "Edit rules"), matching, with(LocalDensity.current) { buttonWidth.toDp() }) },
                        trailing = {
                            TextButton(modifier = Modifier.onSizeChanged { buttonWidth = it.width }, onClick = { onSave(name.trim().ifEmpty { list?.name ?: Lang.t("Smart playlist") }, draft.criteria()) }) {
                                Text(Lang.t(if (list == null) "Create" else "Save"), color = ZiroRed, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                        },
                    )
                    SmartEditorBody(name, { name = it }, draft, { draft = it }, choices)
                }
            }
        }
        if (asksToLeave) LeaveQuestion(onLeave = onDismiss, onStay = { asksToLeave = false })
    }
}

/** Reads what rules can name. */
private suspend fun choicesOf(context: Context, counter: RuleCounter): RuleChoices {
    val likes = withContext(Dispatchers.IO) { likesExist(context) }
    val (tags, playlists) = withContext(Dispatchers.IO) {
        val tags = if (SongTags.exist(context)) SongTags.all(context).keys.sortedWith(String.CASE_INSENSITIVE_ORDER) else emptyList()
        tags to SmartLibrary.playlists(context.applicationContext).associateTo(LinkedHashMap()) { it.spotifyId to it.name }
    }
    return RuleChoices(tags, playlists, counter.knowsTempos(), likes)
}

@Composable
internal fun EditorTitle(title: String, matching: Int?, buttonWidth: Dp) {
    Column(Modifier.padding(horizontal = maxOf(buttonWidth, 52.dp) + 4.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            when (matching) {
                null -> " "
                1 -> Lang.t("1 song matches")
                else -> Lang.format("{} songs match", matching)
            },
            color = ZiroTextSecondary,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** What is open over the editor. */
private sealed interface Pick {
    data object Field : Pick
    data object Order : Pick
    data object Limit : Pick
    class Compare(val rule: EditedRule) : Pick
    class Value(val rule: EditedRule) : Pick
}

/** The name, the rules, the order and the limit. */
@Composable
internal fun SmartEditorBody(name: String, onName: (String) -> Unit, draft: SmartDraft, onChange: (SmartDraft) -> Unit, choices: RuleChoices) {
    var pick by remember { mutableStateOf<Pick?>(null) }
    // The line whose field gets the keyboard once it is there.
    var fresh by remember { mutableStateOf<Int?>(null) }
    val focus = LocalFocusManager.current
    fun open(next: Pick) {
        focus.clearFocus()
        pick = next
    }
    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NameField(name, onName)
        if (draft.rows.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MatchChip(Lang.t("Match all"), draft.all) { onChange(draft.copy(all = true)) }
                MatchChip(Lang.t("Match any"), !draft.all) { onChange(draft.copy(all = false)) }
            }
        }
        for (row in draft.rows) key(row.id) {
            when (row) {
                is EditedRule -> RuleCard(
                    row, choices,
                    focused = fresh == row.id,
                    onFocused = { fresh = null },
                    onChange = { onChange(draft.with(it)) },
                    onCompare = { open(Pick.Compare(row)) },
                    onValue = { open(Pick.Value(row)) },
                    onRemove = { onChange(draft.without(row)) },
                )
                is KeptRule -> Card(
                    title = if (row.text.isEmpty()) Lang.format("{} rules", row.rules) else Lang.name(row.text),
                    onRemove = { onChange(draft.without(row)) },
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(CardShape).clickable(role = Role.Button) { open(Pick.Field) }.heightIn(min = 52.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(MenuGlyphs.Plus, contentDescription = null, tint = ZiroRed, modifier = Modifier.size(20.dp))
            Text(Lang.t("Add rule"), Modifier.padding(start = 12.dp), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.clip(CardShape).background(ZiroSurface)) {
            SettingLine(Lang.t("Sort by"), orderText(draft)) { open(Pick.Order) }
            SettingLine(Lang.t("Limit"), limitText(draft)) { open(Pick.Limit) }
        }
    }
    val close = { pick = null }
    when (val open = pick) {
        null -> Unit
        Pick.Field -> SortBySheet(
            rows = choices.fields(draft.rows).map { field ->
                SortSheetRow(field.label, selected = false, direction = null) {
                    val next = draft.adding(field)
                    val added = next.rows.last() as EditedRule
                    onChange(next)
                    pick = if (field.kind == ValueKind.TAG || field.kind == ValueKind.PLAYLIST) Pick.Value(added) else null
                    if (field.kind == ValueKind.TEXT) fresh = added.id
                }
            },
            onDismiss = close,
            title = "Add rule",
        )
        Pick.Order -> OrderSheet(draft, choices, onChange, close)
        Pick.Limit -> SortBySheet(
            rows = (LIMITS + draft.limit).distinct().sorted().map { limit ->
                SortSheetRow(if (limit == 0) "No limit" else songsText(limit), selected = draft.limit == limit && draft.percent == 0, direction = null) {
                    onChange(draft.limited(limit))
                    close()
                }
            },
            onDismiss = close,
            title = "Limit",
        )
        is Pick.Compare -> SortBySheet(
            rows = open.rule.field.conditions.map { condition ->
                SortSheetRow(condition.label, selected = condition == open.rule.condition, direction = null) {
                    onChange(draft.with(open.rule.copy(condition = condition)))
                    close()
                }
            },
            onDismiss = close,
            title = open.rule.field.label,
        )
        is Pick.Value -> ValueSheet(open.rule, choices, onDismiss = {
            // A new rule that names nothing is of no use.
            if (open.rule.value.isEmpty()) onChange(draft.without(open.rule))
            close()
        }) { value ->
            onChange(draft.with(open.rule.copy(value = value)))
            close()
        }
    }
}

private val CardShape = RoundedCornerShape(12.dp)
private val PillShape = RoundedCornerShape(8.dp)

/** The numbers of songs that are offered; 0 is no limit. */
private val LIMITS = listOf(0, 25, 50, 100, 250, 500)

private fun songsText(count: Int): String = Lang.format("{} songs", count)

private fun orderText(draft: SmartDraft): String {
    val order = draft.order ?: return Lang.t("Custom")
    return Lang.t(order.label) + if (!order.turns) "" else if (draft.turned) " \u2193" else " \u2191"
}

private fun limitText(draft: SmartDraft): String = when {
    draft.percent > 0 -> "${draft.percent}%"
    draft.limit > 0 -> songsText(draft.limit)
    else -> Lang.t("No limit")
}

/** The name in large letters over a line, as on the page that names a playlist. */
@Composable
private fun NameField(name: String, onName: (String) -> Unit) {
    val focus = LocalFocusManager.current
    BasicTextField(
        value = name,
        onValueChange = { if (it.length <= MAX_NAME) onName(it) },
        singleLine = true,
        cursorBrush = SolidColor(ZiroTextPrimary),
        textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppTitle, fontSize = 26.sp, fontWeight = FontWeight.Black),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = Lang.t("Name") },
        decorationBox = { inner ->
            Column(Modifier.padding(bottom = 6.dp)) {
                Box(Modifier.padding(bottom = 6.dp)) {
                    if (name.isEmpty()) {
                        Text(Lang.t("Name"), color = ZiroTextSecondary.copy(alpha = 0.6f), fontFamily = AppTitle, fontSize = 26.sp, fontWeight = FontWeight.Black)
                    }
                    inner()
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(ZiroTextPrimary.copy(alpha = 0.25f)))
            }
        },
    )
}

@Composable
private fun MatchChip(label: String, chosen: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(CircleShape)
            .background(if (chosen) ZiroRed else ZiroSurfaceRaised)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .choice(chosen)
            .heightIn(min = 36.dp)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (chosen) onAccent() else ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** The frame of a rule: its [title] and the cross that removes it, with the [content] below. */
@Composable
private fun Card(title: String, onRemove: () -> Unit, modifier: Modifier = Modifier, end: @Composable () -> Unit = {}, content: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().clip(CardShape).background(ZiroSurface).then(modifier).animateContentSize(tween(120)).padding(start = 14.dp)) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).padding(vertical = 6.dp), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            end()
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onRemove).semantics { contentDescription = Lang.t("Remove") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(MenuGlyphs.Cross, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(15.dp))
            }
        }
        if (content != null) Box(Modifier.padding(end = 14.dp, bottom = 14.dp)) { content() }
    }
}

/** One rule: its field, how it is compared, and its value. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleCard(
    rule: EditedRule,
    choices: RuleChoices,
    focused: Boolean,
    onFocused: () -> Unit,
    onChange: (EditedRule) -> Unit,
    onCompare: () -> Unit,
    onValue: () -> Unit,
    onRemove: () -> Unit,
) {
    val title = Lang.t(rule.field.label)
    if (rule.field.kind == ValueKind.NONE) {
        val flip = { onChange(rule.copy(on = !rule.on)) }
        Card(
            title, onRemove,
            Modifier.clickable(onClick = flip).switchRow(rule.on),
            end = { ExtensionSwitch(rule.on, onCheckedChange = { flip() }, modifier = Modifier.partOfRow()) },
        )
        return
    }
    Card(title, onRemove) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Pill(Lang.t(rule.condition!!.label), onCompare)
            when (rule.field.kind) {
                ValueKind.TEXT -> ValueField(rule.value, number = false, focused, onFocused) { onChange(rule.copy(value = it)) }
                ValueKind.NUMBER -> {
                    ValueField(rule.value, number = true) { onChange(rule.copy(value = it)) }
                    if (rule.field == RuleField.DURATION) Text(Lang.t("minutes"), color = ZiroTextSecondary, fontSize = 15.sp)
                }
                ValueKind.TIME -> if (rule.condition != Condition.NEVER) {
                    ValueField(rule.value, number = true) { onChange(rule.copy(value = it)) }
                    Pill(Lang.t(if (rule.value == "1") (if (rule.months) "month" else "day") else if (rule.months) "months" else "days")) { onChange(rule.copy(months = !rule.months)) }
                }
                ValueKind.TAG -> {
                    Pill(Lang.name(rule.value).ifEmpty { "\u2026" }, onValue)
                    if (rule.value.isNotEmpty() && choices.tags.none { it.equals(rule.value, ignoreCase = true) }) Gone()
                }
                ValueKind.PLAYLIST -> {
                    val name = choices.playlists[rule.value]
                    Pill(if (name != null) Lang.name(name) else "\u2026", onValue)
                    if (rule.value.isNotEmpty() && name == null) Gone()
                }
                ValueKind.NONE -> Unit
            }
        }
    }
}

/** Says that what a rule names is not there any more. */
@Composable
private fun Gone() = Text(Lang.t("No longer available"), color = ZiroRed, fontSize = 13.sp)

/** A choice of a rule; a tap changes it. */
@Composable
private fun Pill(text: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(PillShape).background(ZiroSurfaceRaised).clickable(role = Role.Button, onClick = onClick).heightIn(min = 40.dp).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = ZiroTextPrimary, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The value of a rule that is typed. */
@Composable
private fun ValueField(value: String, number: Boolean, focused: Boolean = false, onFocused: () -> Unit = {}, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val asked = remember { FocusRequester() }
    if (focused) LaunchedEffect(Unit) {
        // The sheet that added the rule closes first.
        delay(150)
        runCatching { asked.requestFocus() }
        onFocused()
    }
    BasicTextField(
        value = value,
        onValueChange = { typed -> onChange(if (number) typed.filter(Char::isDigit).take(4) else typed.take(MAX_NAME)) },
        singleLine = true,
        cursorBrush = SolidColor(ZiroTextPrimary),
        textStyle = TextStyle(
            color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 15.sp, textAlign = if (number) TextAlign.Center else TextAlign.Start,
        ),
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = Modifier
            .then(if (number) Modifier.width(IntrinsicSize.Min).widthIn(min = 56.dp) else Modifier.fillMaxWidth())
            .focusRequester(asked)
            .semantics { contentDescription = Lang.t("Value") },
        decorationBox = { inner ->
            Box(
                Modifier.clip(PillShape).background(ZiroSurfaceSoft).heightIn(min = 40.dp).padding(horizontal = 12.dp),
                contentAlignment = if (number) Alignment.Center else Alignment.CenterStart,
            ) { inner() }
        },
    )
}

/** A line with a setting and what is chosen for it. */
@Composable
private fun SettingLine(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(16.dp))
        Text(value, Modifier.weight(1f), color = AppPalette, fontSize = 15.sp, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** The orders; one that can be turned around says its direction beside the check. */
@Composable
private fun OrderSheet(draft: SmartDraft, choices: RuleChoices, onChange: (SmartDraft) -> Unit, onDismiss: () -> Unit) {
    val current = draft.order
    SortBySheet(
        rows = choices.orders(current).map { order ->
            val selected = order == current
            val turns = selected && order.turns
            SortSheetRow(
                order.label,
                selected,
                direction = if (!turns) null else if (draft.turned) "Descending" else "Ascending",
                descending = if (turns) draft.turned else null,
            ) {
                onChange(draft.sorted(order, turned = turns && !draft.turned))
                if (!turns) onDismiss()
            }
        },
        onDismiss = onDismiss,
    )
}

/** Chooses the tag or playlist that [rule] names. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ValueSheet(rule: EditedRule, choices: RuleChoices, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val values = if (rule.field == RuleField.TAG) choices.tags.map { it to it } else choices.playlists.toList()
    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = ZiroSurface, shape = PlaylistSheetShape, dragHandle = { PlaylistSheetHandle() }) {
        Text(
            Lang.t(rule.field.label),
            Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
            color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold,
        )
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding()) {
            items(values, key = { it.first }) { (value, name) ->
                val chosen = value == rule.value
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(value) }.choice(chosen).heightIn(min = 48.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val colour: Color = if (chosen) AppPalette else ZiroTextPrimary
                    Text(Lang.name(name), Modifier.weight(1f), color = colour, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (chosen) Icon(PlaylistGlyphs.Check, contentDescription = null, tint = AppPalette, modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

/** Asks before changed rules are left without saving. */
@Composable
private fun LeaveQuestion(onLeave: () -> Unit, onStay: () -> Unit) {
    AlertDialog(
        onDismissRequest = onStay,
        containerColor = ZiroSurfaceRaised,
        title = { Text(Lang.t("Discard changes?"), color = ZiroTextPrimary, fontWeight = FontWeight.Bold) },
        confirmButton = { TextButton(onClick = onLeave) { Text(Lang.t("Discard"), color = ZiroTextPrimary, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = onStay) { Text(Lang.t("Keep editing"), color = ZiroTextSecondary) } },
    )
}
