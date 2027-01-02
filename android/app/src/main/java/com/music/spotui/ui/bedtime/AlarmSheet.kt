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
package com.music.spotui.ui.bedtime

import android.Manifest
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.music.spotui.R
import com.music.spotui.alarm.AlarmNotices
import com.music.spotui.alarm.AlarmPlan
import com.music.spotui.alarm.AlarmSettings
import com.music.spotui.alarm.MusicAlarm
import com.music.spotui.play.ChosenList
import com.music.spotui.play.ListPicker
import com.music.spotui.power.BackgroundUse
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOptionRow
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.onboarding.ToggleRow
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.delay

/** The alarm on the Bedtime page: its switch, and a sheet with its time, its days and its music. */
@Composable
internal fun AlarmRow(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val now by AlarmSettings.state(context).collectAsState()
    val plan = now?.plan ?: AlarmPlan()
    var open by rememberSaveable { mutableStateOf(false) }
    var obstacle by remember { mutableStateOf(AlarmObstacle.first(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        // It may have rung meanwhile, and the listener may have been in the system settings.
        AlarmSettings.refresh(context)
        obstacle = AlarmObstacle.first(context)
    }
    // It can ring, be put off and end in its notification while this page is open.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if (plan.on) LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(LOOK_AGAIN_MS)
                AlarmSettings.refresh(context)
            }
        }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { obstacle = AlarmObstacle.first(context) }
    val set: (AlarmPlan) -> Unit = { changed ->
        if (!AlarmSettings.set(context, changed)) AppNotice.error(Lang.t("Alarm not set"))
        obstacle = AlarmObstacle.first(context)
        if (changed.on && obstacle == AlarmObstacle.NOTIFICATIONS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    ToggleRow(
        title = Lang.t("Alarm"),
        caption = alarmText(now, plan, obstacle),
        on = plan.on,
        onTurnOn = { set(plan.copy(on = true)) },
        onTurnOff = { set(plan.copy(on = false)) },
        onOpen = { open = true },
        icon = { Icon(MenuGlyphs.AlarmClock, null, tint = Color.White, modifier = Modifier.padding(10.dp)) },
        modifier = modifier,
    )
    if (open) AlarmSheet(plan, now?.list ?: ChosenList.LIKED, obstacle.takeIf { plan.on }, set) { open = false }
}

private const val LOOK_AGAIN_MS = 5_000L

/** When the alarm rings next, or what keeps it from being heard. */
private fun alarmText(now: AlarmSettings.Now?, plan: AlarmPlan, obstacle: AlarmObstacle?): String {
    val snoozed = now?.snoozed ?: 0L
    val rest = when {
        plan.on && obstacle != null -> Lang.t(obstacle.label)
        plan.on && snoozed != 0L -> {
            val until = Instant.ofEpochMilli(snoozed).atZone(ZoneId.systemDefault())
            return Lang.format("Snoozed until {}", timeText(until.hour * 60 + until.minute))
        }
        // While it rings, the next time of a single alarm is not tomorrow.
        now?.rings == true && plan.days == 0 -> ""
        else -> daysText(plan)
    }
    return listOf(timeText(plan.minute), rest).filter(String::isNotEmpty).joinToString(" · ")
}

/** Changing the time or the days turns the alarm on, as in the phone's clock. */
@Composable
internal fun AlarmSheet(plan: AlarmPlan, list: ChosenList, obstacle: AlarmObstacle?, onChange: (AlarmPlan) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            Box(Modifier.fillMaxWidth().padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
                val density = LocalDensity.current
                Text(
                    Lang.name(timeText(plan.minute)),
                    color = ZiroTextPrimary,
                    // Large already; it does not grow with the size of the text in the system.
                    fontSize = with(density) { 54.dp.toSp() },
                    fontWeight = FontWeight.Light,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .clickable(role = Role.Button) { pickTime(context, plan.minute) { onChange(plan.copy(on = true, minute = it)) } }
                        .padding(horizontal = 24.dp, vertical = 4.dp),
                )
            }
        },
    ) {
        DayRow(plan, Modifier.align(Alignment.CenterHorizontally)) { onChange(it.copy(on = true)) }
        MenuOptionRow(MenuGlyphs.Notes, ListPicker.title(list)) { ListPicker.open(context) { AlarmSettings.choose(context, it) } }
        if (obstacle != null) MenuOptionRow(MenuGlyphs.Info, Lang.t(obstacle.label), tint = ZiroRed) { obstacle.open(context) }
    }
}

/** The seven days, beginning with the first of the week where the listener lives. */
@Composable
private fun DayRow(plan: AlarmPlan, modifier: Modifier, onChange: (AlarmPlan) -> Unit) {
    val locale = Locale.getDefault()
    val first = WeekFields.of(locale).firstDayOfWeek
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.widthIn(max = 420.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        for (ahead in 0L..6L) {
            val day = first.plus(ahead)
            val chosen = plan.rings(day)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .aspectRatio(1f)
                    .clip(CircleShape)
                    .background(if (chosen) ZiroRed else ZiroTextPrimary.copy(alpha = 0.08f))
                    .toggleable(chosen, role = Role.Checkbox) { onChange(plan.with(day, it)) }
                    .semantics { contentDescription = Lang.name(day.getDisplayName(TextStyle.FULL_STANDALONE, locale)) },
            ) {
                Text(
                    Lang.name(day.getDisplayName(TextStyle.NARROW_STANDALONE, locale)),
                    color = if (chosen) onAccent() else ZiroTextSecondary,
                    // The circles are as wide as the sheet allows, so the letter keeps its size.
                    fontSize = with(LocalDensity.current) { 15.dp.toSp() },
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}

/** On which days [plan] rings, in a word where there is one. */
internal fun daysText(plan: AlarmPlan, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String = when (plan.days) {
    AlarmPlan.EVERY_DAY -> Lang.t("Every day")
    AlarmPlan.WORKDAYS -> Lang.t("Weekdays")
    AlarmPlan.WEEKEND -> Lang.t("Weekends")
    0 -> if (!plan.on) "" else {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        Lang.t(if (dayOf(plan.next(now, zone), zone) == today) "Today" else "Tomorrow")
    }
    else -> {
        val first = WeekFields.of(Locale.getDefault()).firstDayOfWeek
        (0L..6L).map { first.plus(it) }.filter(plan::rings).joinToString(", ") { it.getDisplayName(TextStyle.SHORT_STANDALONE, Locale.getDefault()) }
    }
}

private fun dayOf(moment: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(moment).atZone(zone).toLocalDate()

private fun pickTime(context: Context, minute: Int, onPicked: (Int) -> Unit) {
    val dialog = TimePickerDialog(
        context, R.style.Theme_Spotui_Alert, { _, hour, minutes -> onPicked(hour * 60 + minutes) }, minute / 60, minute % 60, DateFormat.is24HourFormat(context),
    )
    dialog.setButton(AlertDialog.BUTTON_POSITIVE, Lang.t("OK"), dialog)
    dialog.setButton(AlertDialog.BUTTON_NEGATIVE, Lang.t("Cancel"), dialog)
    dialog.show()
}

/** What keeps the alarm from being heard or seen as it should, with the page of the system that changes it. */
internal enum class AlarmObstacle(val label: String) {
    EXACT("Exact alarms are off"),
    RESTRICTED("Background use is restricted"),
    NOTIFICATIONS("Notifications are off"),
    VOLUME("Alarm volume is 0"),
    LOCK_SCREEN("Not shown on the lock screen"),
    ;

    fun open(context: Context) {
        val app = Uri.parse("package:${context.packageName}")
        val intent = when (this) {
            EXACT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, app) else return
            RESTRICTED -> return BackgroundUse.openSettings(context)
            NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            VOLUME -> Intent(Settings.ACTION_SOUND_SETTINGS)
            LOCK_SCREEN -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, app) else return
        }
        runCatching { context.startActivity(intent) }
    }

    companion object {
        fun first(context: Context): AlarmObstacle? = when {
            !MusicAlarm.isExact(context) -> EXACT
            BackgroundUse.restricted(context) -> RESTRICTED
            !AlarmNotices.allowed(context) -> NOTIFICATIONS
            context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) == 0 -> VOLUME
            !AlarmNotices.allowedOnLock(context) -> LOCK_SCREEN
            else -> null
        }
    }
}
