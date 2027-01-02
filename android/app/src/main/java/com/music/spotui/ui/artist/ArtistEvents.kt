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

package com.music.spotui.ui.artist

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.entity.ArtistEvent
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.DateText
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.viewmodel.ArtistViewModel
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.AppNotice
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import kotlin.math.min

/** How many concerts the tab "Events" lists before "See all events". */
internal const val SHOWN_EVENTS = 5

/** The day and, when it is known, the local hour at which a concert begins. */
internal class EventTime(val day: LocalDate, val time: LocalDateTime?, val moment: OffsetDateTime?)

/** Reads the start of an event: a time with or without the offset of its place, or only a day. */
internal fun eventTime(start: String): EventTime? {
    runCatching { OffsetDateTime.parse(start) }.getOrNull()?.let { return EventTime(it.toLocalDate(), it.toLocalDateTime(), it) }
    runCatching { LocalDateTime.parse(start) }.getOrNull()?.let { return EventTime(it.toLocalDate(), it, null) }
    return runCatching { LocalDate.parse(start.take(DAY_LENGTH)) }.getOrNull()?.let { EventTime(it, null, null) }
}

private const val DAY_LENGTH = 10

/** A concert of the artist [name]: its day, its town, and its hour and place. A tap opens its page, the plus adds it to the calendar. */
@Composable
internal fun EventRow(event: ArtistEvent, name: String) {
    val context = LocalContext.current
    val time = remember(event.start) { eventTime(event.start) } ?: return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.4.dp)
            .clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button) { openEvent(context, "concert/${event.id}") }
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)).background(ZiroSurfaceRaised),
        ) {
            // The tile keeps its size with large text, so its two lines grow only as far as they fit.
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, min(density.fontScale, 1.25f))) {
                Text(Lang.name(DateText.of(time.day, "MMM")), color = ZiroTextPrimary, fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(Lang.name("${time.day.dayOfMonth}"), color = ZiroTextPrimary, fontSize = 18.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp, top = 1.5.dp, end = 4.dp)) {
            Text(Lang.name(event.city.ifBlank { event.title }), color = ZiroTextPrimary, fontSize = 16.sp, lineHeight = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val hour = listOfNotNull(DateText.of(time.day, "EEE"), time.time?.let { DateText.of(it, "jm") }).joinToString(", ")
            Text(
                Lang.name(listOf(hour, event.venue).filter { it.isNotBlank() }.joinToString(" • ")),
                color = PageGrey,
                fontSize = 13.sp,
                lineHeight = 17.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        MarkButton(MenuGlyphs.PlusCircle, "Add to calendar", { addToCalendar(context, event, name, time) }, tint = PageGrey)
    }
}

/** Opens a page about concerts at the service that lists them. */
internal fun openEvent(context: Context, page: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/$page"))) }
        .onFailure { AppNotice.error(Lang.t("Unable to open this link")) }
}

/** Offers the concert to the phone's calendar, which asks before it is saved. */
private fun addToCalendar(context: Context, event: ArtistEvent, name: String, time: EventTime) {
    val begin = time.moment?.toInstant() ?: time.day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()
    val add = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, event.title.ifBlank { name })
        .putExtra(CalendarContract.Events.EVENT_LOCATION, listOf(event.venue, event.city).filter { it.isNotBlank() }.joinToString(", "))
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin.toEpochMilli())
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, time.time == null)
    runCatching { context.startActivity(add) }.onFailure { AppNotice.error(Lang.t("No calendar app")) }
}

/** The page behind "See all events": the concerts that are known, and a way to the others. */
@Composable
fun ArtistEventsScreen(navController: NavController, artistName: String, artistId: String) {
    val model: ArtistViewModel = hiltViewModel()
    val overview by model.overview.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(artistName, artistId) { model.loadArtistOverview(artistName, artistId) }
    val share: @Composable (ArtistOverviewModel) -> Unit = { MarkButton(MenuGlyphs.Share, "Share", { shareArtist(context, ArtistsModel(it.name, it.avatarImage, it.id), page = "/concerts") }, tint = ZiroTextPrimary) }
    SubPage(navController, artistName, overview, model, artistId, share) { artist ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(top = 12.dp, bottom = bottomChromeInset())) {
            item(key = "artist") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, RowPress, role = Role.Button) { navController.navigateUp() }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    ArtistPicture(artist.avatarImage, 48.dp)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(Lang.name(artist.name), color = ZiroTextPrimary, fontSize = 16.sp, lineHeight = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Artist", color = PageGrey, fontSize = 13.sp, lineHeight = 20.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            items(artist.events, key = { it.id }) { EventRow(it, artist.name) }
            if (artist.eventCount > artist.events.size) {
                item(key = "others") { ListPill("Show all", { openEvent(context, "artist/${artist.id}/concerts") }) }
            }
        }
    }
}
