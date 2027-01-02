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

package com.music.spotui.ui.podcast

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.share.ShareSheet
import com.music.spotui.share.ShareTarget
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.CoverPicture
import com.music.spotui.ui.artist.FOLLOW_OUTLINE
import com.music.spotui.ui.artist.HeadingSpacing
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.artist.OutlinedPill
import com.music.spotui.ui.artist.PlayCircle
import com.music.spotui.ui.artist.VerifiedMark
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import java.util.Locale

/** The parts of a show's page. */
internal enum class ShowTab(val label: String) { EPISODES("Episodes"), ABOUT("About"), MORE("More like this") }

/** What the buttons of a show's page do. */
internal class ShowHeadActions(val follow: () -> Unit, val bell: () -> Unit, val settings: () -> Unit, val play: () -> Unit, val chart: () -> Unit)

/** The state of the buttons of a show's page. */
internal class ShowHeadState(
    /** Whether an account is there with which a show can be followed. */
    val account: Boolean,
    val following: Boolean,
    val tells: Boolean,
    /** Whether one of its episodes plays, or null while it has none. Only the play button reads it. */
    val playing: State<Boolean>?,
)

/** The cover of a show with its name and publisher beside it, its rating and topics, and its buttons, before which [previews] stand. [name] stands in for a show that is not read yet. */
@Composable
internal fun ShowHead(show: ShowInfo?, name: String, cover: String, state: ShowHeadState, actions: ShowHeadActions, previews: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            CoverPicture(cover, 112.dp)
            Column(Modifier.padding(start = 16.dp).weight(1f)) {
                Text(
                    Lang.name(show?.name ?: name),
                    color = ZiroTextPrimary,
                    fontSize = 23.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = HeadingSpacing,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                val publisher = show?.publisher.orEmpty()
                if (publisher.isNotBlank()) {
                    Text(
                        Lang.name(publisher),
                        color = ZiroTextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                if (show?.verified == true) {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        VerifiedMark(size = 16.dp, label = null, overPhoto = true)
                        Text(
                            Lang.t("Verified by Spotify"),
                            color = ZiroTextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        }
        if (show != null && (show.rating != null || show.topics.isNotEmpty() || show.place > 0)) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 11.dp).heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                if (show.place > 0) {
                    Text(
                        Lang.format("#{} in Top Podcasts", show.place),
                        color = ZiroTextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = actions.chart).padding(vertical = 6.dp),
                    )
                    if (show.rating != null) Text(FACT, color = ZiroTextSecondary, fontSize = 13.sp)
                }
                Rating(show, PodcastGlyphs.Star)
                val topics = show.topics.take(2).joinToString(FACT) { Lang.name(it) }
                if (topics.isNotEmpty()) {
                    Text(
                        if (show.rating != null || show.place > 0) FACT + topics else topics,
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 7.dp).height(54.dp), verticalAlignment = Alignment.CenterVertically) {
            previews()
            if (state.account) {
                OutlinedPill(
                    label = Lang.t(if (state.following) "Following" else "Follow"),
                    onClick = actions.follow,
                    description = Lang.format(if (state.following) "Unfollow {}" else "Follow {}", show?.name ?: name),
                    outline = ZiroTextPrimary.copy(alpha = FOLLOW_OUTLINE),
                )
                MarkButton(
                    if (state.tells) PodcastGlyphs.BellOn else PodcastGlyphs.Bell,
                    "New episodes",
                    actions.bell,
                    modifier = Modifier.semantics { stateDescription = Lang.t(if (state.tells) "On" else "Off") },
                    tint = if (state.tells) ZiroRed else ZiroTextSecondary,
                )
            }
            MarkButton(
                PodcastGlyphs.Gear,
                "Podcast settings",
                actions.settings,
                tint = ZiroTextSecondary,
                modifier = if (state.account) Modifier else Modifier.offset(x = (-12).dp),
            )
            Spacer(Modifier.weight(1f))
            state.playing?.let { PlayCircle(it.value, actions.play) }
        }
    }
}

/** The rating of a show and how many listeners gave one. */
@Composable
internal fun Rating(show: ShowInfo, star: ImageVector, colour: Color = ZiroTextSecondary) {
    val rating = show.rating ?: return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(star, contentDescription = null, tint = colour, modifier = Modifier.size(16.dp))
        Text(ratingText(rating, show.ratings), color = colour, fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(start = 3.dp))
    }
}

/** "4.8 (4.6K)", or "4.8" when the number of ratings is not known. */
internal fun ratingText(rating: Double, count: Int): String {
    val stars = String.format(Locale.ROOT, "%.1f", rating)
    fun short(value: Double, unit: String) = String.format(Locale.ROOT, "%.1f", value).removeSuffix(".0") + unit
    return when {
        count <= 0 -> stars
        count < 1_000 -> "$stars ($count)"
        count < 999_950 -> "$stars (${short(count / 1_000.0, "K")})"
        else -> "$stars (${short(count / 1_000_000.0, "M")})"
    }
}

/** The names of the page's parts, the open one underlined in the accent. */
@Composable
internal fun ShowTabs(open: ShowTab, onOpen: (ShowTab) -> Unit) {
    val accent = ZiroRed
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
        for (tab in ShowTab.entries) {
            val chosen = tab == open
            Box(
                Modifier
                    .height(46.dp)
                    .selectable(chosen, remember { MutableInteractionSource() }, indication = null, role = Role.Tab) { onOpen(tab) }
                    .padding(horizontal = 8.dp)
                    .drawBehind {
                        if (chosen) drawRect(accent, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx()))
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    Lang.t(tab.label),
                    color = if (chosen) ZiroTextPrimary else ZiroTextSecondary,
                    fontSize = 15.sp,
                    fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Which episodes are listed and how they are sorted; a tap opens the sheet that changes it. */
@Composable
internal fun EpisodeChoiceLine(filter: EpisodeFilter, sort: EpisodeSort, onClick: () -> Unit) = Row(
    Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = Lang.t("Filter and sort"), onClick = onClick).padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Icon(PodcastGlyphs.Choice, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(24.dp))
    Text(
        facts(Lang.t(filter.label), Lang.t(sort.label)),
        color = ZiroTextPrimary,
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 12.dp),
    )
}

/** A round mark on the page's own colour, over its top; [shade] says how much of its dark round is seen. */
@Composable
internal fun ShadedMark(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, shade: () -> Float) {
    MarkButton(
        icon,
        label,
        onClick,
        modifier = modifier.drawBehind { drawCircle(Color.Black.copy(alpha = 0.4f * shade()), 20.dp.toPx()) },
    )
}

/** Opens the share sheet for [episode], at [startMs] when a chapter of it is meant. */
internal fun shareEpisode(episode: EpisodeInfo, startMs: Long = 0L) = shareEpisode(episode.id, episode.title, episode.showName, episode.cover, startMs)

internal fun shareEpisode(id: String, title: String, showName: String, cover: String, startMs: Long = 0L) =
    ShareSheet.openItem(ShareTarget.KIND_EPISODE, title, showName, cover, EpisodePages.link(id) + if (startMs > 0L) "?t=" + startMs / 1000L else "")

/** Opens the share sheet for [show]. */
internal fun shareShow(show: ShowInfo) =
    ShareSheet.openItem(ShareTarget.KIND_SHOW, show.name, show.publisher, show.cover, "https://open.spotify.com/show/${show.id}")
