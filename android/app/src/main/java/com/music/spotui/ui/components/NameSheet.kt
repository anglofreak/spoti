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
package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import kotlinx.coroutines.delay

/**
 * Asks for a short name: Cancel, the [title] and [action] above one field that holds [initial], all of
 * it selected. A name equal to [unchanged] is not offered for saving.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun NameSheet(
    title: String,
    action: String,
    maxLength: Int,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    initial: String = "",
    unchanged: String? = null,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val name = value.text.trim()
    val ready = name.isNotEmpty() && name != unchanged

    fun save() {
        if (!ready) return
        keyboard?.hide()
        onDismiss()
        onSave(name)
    }

    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurface,
        shape = MenuSheetShape,
        dragHandle = { MenuSheetHandle() },
    ) {
        SheetKeyboardInset()
        LaunchedEffect(Unit) {
            // The keyboard rises with the sheet once the field is on screen.
            delay(80)
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 20.dp)) {
            NameSheetTop(title, action, ready, onCancel = {
                keyboard?.hide()
                onDismiss()
            }, onSave = ::save)
            BasicTextField(
                value = value,
                onValueChange = { if (it.text.length <= maxLength) value = it },
                singleLine = true,
                cursorBrush = SolidColor(ZiroTextPrimary),
                textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 16.sp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(ZiroSurfaceRaised)
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .focusRequester(focus),
            )
        }
    }
}

/**
 * Cancel, the [title] and [action] in one row, the title in the middle of the sheet. Where long words or
 * large text leave too little room for that, the title moves aside, and where a word of it would be
 * broken, it has a line of its own above the buttons.
 */
@Composable
internal fun NameSheetTop(title: String, action: String, ready: Boolean, onCancel: () -> Unit, onSave: () -> Unit) {
    Layout(
        content = {
            SheetTextButton(Lang.t("Cancel"), onClick = onCancel)
            Text(title, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            SheetTextButton(action, ready, accent = true, onClick = onSave)
        },
        modifier = Modifier.fillMaxWidth(),
    ) { (cancel, middle, save), constraints ->
        val width = constraints.maxWidth
        val gap = 12.dp.roundToPx()
        val button = Constraints(maxWidth = (width - gap) / 2)
        val start = cancel.measure(button)
        val end = save.measure(button)
        val row = maxOf(40.dp.roundToPx(), start.height, end.height)
        val left = start.width + gap
        val right = width - end.width - gap
        val above = middle.minIntrinsicWidth(row) > right - left
        val text = middle.measure(Constraints(maxWidth = if (above) width else right - left))
        val buttons = if (above) text.height else 0
        val height = if (above) buttons + row else maxOf(row, text.height)
        layout(width, height) {
            val middleOfRow = (buttons + height) / 2
            start.placeRelative(0, middleOfRow - start.height / 2)
            end.placeRelative(width - end.width, middleOfRow - end.height / 2)
            val centered = (width - text.width) / 2
            if (above) text.placeRelative(centered, 0) else text.placeRelative(centered.coerceIn(left, right - text.width), (height - text.height) / 2)
        }
    }
}

/** A word at the top of a sheet that acts as its button. */
@Composable
private fun SheetTextButton(text: String, enabled: Boolean = true, accent: Boolean = false, onClick: () -> Unit) {
    val color = if (accent) ZiroRed else ZiroTextPrimary
    Text(
        text,
        Modifier
            .clickable(remember { MutableInteractionSource() }, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        color = if (enabled) color else color.copy(alpha = 0.4f),
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
    )
}
