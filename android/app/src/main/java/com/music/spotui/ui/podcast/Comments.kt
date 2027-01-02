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

import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.podcast.npv.CommentAccess
import com.music.spotui.podcast.npv.CommentAuthor
import com.music.spotui.podcast.npv.CommentPage
import com.music.spotui.podcast.npv.EpisodeComment
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.ArtistGlyphs
import com.music.spotui.ui.artist.MarkButton
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroRed
import java.time.Instant
import java.util.Locale

private val Sheet = Color(0xFF1F1F1F)
private val Subdued = Color(0xFFB3B3B3)

/** The surface of the buttons and fields on a card or sheet of comments. */
private val Raised = Color.White.copy(alpha = 0.13f)

/** How many comments a card shows. */
private const val ON_CARD = 2

/** The emoji with which the official app lets a listener react. */
private val REACTIONS = listOf("❤️", "😂", "😮", "🥺", "👎")

/**
 * The comments of an episode on its page and below its player: the first two and a field that opens all
 * of them. [title] and [showName] stand above the full list.
 */
@Composable
internal fun CommentsCard(episodeId: String, title: String, showName: String, page: CommentPage, back: Color, modifier: Modifier = Modifier) {
    var sheet by remember { mutableStateOf(false) }
    var replyTo by remember { mutableStateOf<EpisodeComment?>(null) }
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp)).background(back).padding(16.dp)) {
        CardHead(Lang.t("Comments"), if (page.total > 0) Lang.format("Show all ({})", page.total) else null) { sheet = true }
        if (page.access == CommentAccess.DISABLED && page.comments.isEmpty()) {
            Text(
                restriction(page.access).orEmpty(),
                color = Subdued,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
            )
        } else {
            if (page.comments.isEmpty()) {
                Text(Lang.t("No comments yet. Be the first to share what you think."), color = Subdued, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
            }
            page.comments.take(ON_CARD).forEachIndexed { index, comment ->
                if (index > 0) HorizontalDivider(thickness = 0.5.dp, color = Color.White.copy(alpha = 0.16f))
                CommentItem(episodeId, comment, short = true) {
                    replyTo = it
                    sheet = true
                }
            }
            Prompt(page.access) { sheet = true }
        }
    }
    if (sheet) {
        CommentsSheet(episodeId, title, showName, replyTo) {
            sheet = false
            replyTo = null
        }
    }
}

/** The heading of a card; [action] at its end is in the accent and opens all of what the card shows. */
@Composable
internal fun CardHead(title: String, action: String? = null, onAction: () -> Unit = {}) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
    if (action != null) {
        Text(
            action,
            color = ZiroRed,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onAction).padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
        )
    }
}

/** The reason commenting is not open, or null when the account may comment. */
private fun restriction(access: CommentAccess): String? = when (access) {
    CommentAccess.OPEN, CommentAccess.HIDDEN -> null
    CommentAccess.DISABLED -> Lang.t("The host has turned off comments for this episode.")
    CommentAccess.NEW_ACCOUNT -> Lang.t("New accounts can't comment yet.")
    CommentAccess.ALREADY_COMMENTED -> Lang.t("You've already commented on this episode.")
    CommentAccess.RESTRICTED -> Lang.t("Commenting isn't available for your account.")
}

@Composable
private fun Prompt(access: CommentAccess, onClick: () -> Unit) {
    val reason = restriction(access)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .heightIn(min = 46.dp)
            .clip(CircleShape)
            .background(Raised)
            .clickable(enabled = reason == null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) { Text(reason ?: Lang.t("Leave a comment…"), color = Subdued, fontSize = 14.sp) }
}

/**
 * Every comment on the episode, with more loaded as the list nears its end, and a field to
 * write a comment or a reply. Nothing is published until the listener taps Post.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommentsSheet(episodeId: String, title: String, showName: String, startReply: EpisodeComment?, onDismiss: () -> Unit) {
    val page = EpisodeNow.known(episodeId)?.comments
    var replyTo by remember { mutableStateOf(startReply) }
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Sheet,
        dragHandle = { MenuSheetHandle() },
    ) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Box(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                MarkButton(ArtistGlyphs.Down, "Close", onDismiss, modifier = Modifier.align(Alignment.CenterStart).padding(start = 4.dp), iconSize = 18.dp)
                Column(Modifier.align(Alignment.Center).padding(horizontal = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(Lang.t("Comments"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    if (title.isNotBlank()) Text(Lang.name(title), color = Subdued, fontSize = 11.5.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (showName.isNotBlank()) Text(facts(Lang.t("Podcast"), Lang.name(showName)), color = Subdued, fontSize = 11.5.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = Color.White.copy(alpha = 0.16f))
            val list = page?.comments.orEmpty()
            val state = rememberLazyListState()
            val nearEnd by remember(list.size) { derivedStateOf { (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.size - 3 } }
            LaunchedEffect(nearEnd, list.size) { if (nearEnd) EpisodeNow.moreComments(episodeId) }
            LazyColumn(state = state, modifier = Modifier.weight(1f, fill = false)) {
                itemsIndexed(list, key = { _, comment -> comment.uri }) { index, comment ->
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        if (index > 0) HorizontalDivider(thickness = 0.5.dp, color = Color.White.copy(alpha = 0.16f))
                        CommentItem(episodeId, comment, short = false) { replyTo = it }
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = Color.White.copy(alpha = 0.16f))
            val reason = page?.let { restriction(it.access) }
            if (reason != null && replyTo == null) {
                Text(reason, color = Subdued, fontSize = 13.sp, modifier = Modifier.padding(20.dp))
            } else {
                Composer(episodeId, replyTo) { replyTo = null }
            }
        }
    }
}

/** The field for a comment, or for the reply to [replyTo], which [onReplied] ends. */
@Composable
private fun Composer(episodeId: String, replyTo: EpisodeComment?, onReplied: () -> Unit) {
    val context = LocalContext.current
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    if (replyTo != null) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(Lang.format("Replying to {}", nameOf(replyTo.author)), color = Subdued, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(Lang.t("Cancel"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable(role = Role.Button, onClick = onReplied).padding(8.dp))
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).clip(RoundedCornerShape(23.dp)).background(Raised).padding(horizontal = 16.dp, vertical = 13.dp)) {
            if (draft.isEmpty()) Text(Lang.t(if (replyTo != null) "Write a reply…" else "Leave a comment…"), color = Subdued, fontSize = 14.sp)
            BasicTextField(
                value = draft,
                onValueChange = { draft = it.take(500) },
                textStyle = TextStyle(color = Color.White, fontFamily = AppSans, fontSize = 14.sp),
                cursorBrush = SolidColor(Color.White),
                maxLines = 5,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (draft.isNotBlank()) {
            Text(
                Lang.t("Post"),
                color = if (sending) Subdued else ZiroRed,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .clickable(enabled = !sending, role = Role.Button) {
                        sending = true
                        EpisodeNow.send(context, episodeId, draft, replyTo) { ok ->
                            sending = false
                            if (ok) {
                                draft = ""
                                onReplied()
                            }
                        }
                    }
                    .padding(8.dp),
            )
        }
    }
    Text(Lang.t("Comments are posted publicly with your Spotify profile name."), color = Subdued, fontSize = 11.sp, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp))
}

private fun nameOf(author: CommentAuthor): String = author.name.ifBlank { null }?.let { Lang.name(it) } ?: Lang.t("Listener")

@Composable
private fun CommentItem(episodeId: String, comment: EpisodeComment, short: Boolean, onReply: (EpisodeComment) -> Unit) {
    var showReplies by remember(comment.uri) { mutableStateOf(false) }
    var revealed by remember(comment.uri) { mutableStateOf(!comment.sensitive) }
    var choosing by remember(comment.uri) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        Avatar(comment.author, 32.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(nameOf(comment.author), color = Color.White, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(facts(agoText(comment.createdIso), if (comment.pinned) Lang.t("Pinned") else ""), color = Subdued, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1)
            if (revealed) {
                Text(
                    Lang.name(comment.text),
                    color = Color.White,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = if (short) 4 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            } else {
                Text(
                    Lang.t("This comment may be sensitive. Tap to show it."),
                    color = Subdued,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 6.dp).clickable { revealed = true },
                )
            }
            Row(Modifier.padding(top = 10.dp).height(38.dp), verticalAlignment = Alignment.CenterVertically) {
                if (choosing) {
                    ReactionChoice { emoji ->
                        choosing = false
                        EpisodeNow.react(episodeId, comment, emoji)
                    }
                } else {
                    if (comment.reactions > 0) {
                        Reactions(comment) { EpisodeNow.react(episodeId, comment, if (comment.myReaction == null) REACTIONS.first() else null) }
                        Spacer(Modifier.size(8.dp))
                    }
                    if (comment.myReaction == null) {
                        val label = Lang.t("Add a reaction")
                        Box(
                            Modifier.size(32.dp).clip(CircleShape).background(Raised).clickable(role = Role.Button) { choosing = true }.semantics { contentDescription = label },
                            contentAlignment = Alignment.Center,
                        ) { Icon(PodcastGlyphs.React, contentDescription = null, tint = Subdued, modifier = Modifier.size(18.dp)) }
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(
                        Lang.t("Reply"),
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button) { onReply(comment) }.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
            if (comment.replyCount > 0) {
                Row(
                    Modifier
                        .padding(top = 10.dp)
                        .heightIn(min = 32.dp)
                        .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button) {
                            showReplies = !showReplies
                            if (showReplies && comment.replies.size < comment.replyCount) EpisodeNow.loadReplies(episodeId, comment)
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showReplies) {
                        Text(Lang.t("Hide replies"), color = Subdued, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    } else {
                        Row(Modifier.padding(end = 6.dp), horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                            comment.replies.map { it.author }.distinctBy { it.uri }.take(3).forEach { Avatar(it, 22.dp) }
                        }
                        Text(
                            if (comment.replyCount == 1) Lang.t("1 reply") else Lang.format("{} replies", comment.replyCount),
                            color = Subdued,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                    Icon(if (showReplies) ArtistGlyphs.Up else ArtistGlyphs.Down, contentDescription = null, tint = Subdued, modifier = Modifier.padding(start = 8.dp).size(14.dp))
                }
                if (showReplies) comment.replies.forEach { reply ->
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Avatar(reply.author, 24.dp)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(nameOf(reply.author), color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(agoText(reply.createdIso), color = Subdued, fontSize = 12.sp, lineHeight = 16.sp)
                            Text(Lang.name(reply.text), color = Color.White, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
        }
    }
}

/** The commonest reactions to [comment] and how many there are; a tap adds the listener's own or takes it back. */
@Composable
private fun Reactions(comment: EpisodeComment, onClick: () -> Unit) {
    val mine = comment.myReaction != null
    val shown = (listOfNotNull(comment.myReaction) + comment.topReactions).distinct().take(3).ifEmpty { REACTIONS.take(1) }
    Row(
        Modifier
            .height(38.dp)
            .clip(CircleShape)
            .border(1.dp, if (mine) ZiroRed else Color.White.copy(alpha = 0.22f), CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy((-3).dp),
    ) {
        for (emoji in shown) Text(emoji, fontSize = 15.sp, maxLines = 1)
        Text(comment.reactions.toString(), color = if (mine) ZiroRed else Subdued, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.padding(start = 11.dp))
    }
}

@Composable
private fun ReactionChoice(onChoose: (String) -> Unit) = Row(
    Modifier.height(38.dp).clip(CircleShape).background(Raised).padding(horizontal = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    for (emoji in REACTIONS) {
        Box(Modifier.size(38.dp).clip(CircleShape).clickable(role = Role.Button) { onChoose(emoji) }, contentAlignment = Alignment.Center) { Text(emoji, fontSize = 18.sp, maxLines = 1) }
    }
}

@Composable
private fun Avatar(author: CommentAuthor, size: Dp) = Box(
    Modifier.size(size).clip(if (author.isShow) RoundedCornerShape(4.dp) else CircleShape).background(Color(0xFF3A3A3A)),
    contentAlignment = Alignment.Center,
) {
    if (author.image.isNotBlank()) {
        ResilientArtworkImage(url = author.image, modifier = Modifier.fillMaxSize(), compact = true)
    } else {
        Text(author.name.take(1).uppercase(), color = Color.White, fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.Bold)
    }
}

/** How long ago [iso] was, in the words of the app's language: "3 hours ago", "1 month ago". */
internal fun agoText(iso: String, now: Long = System.currentTimeMillis()): String {
    val at = runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull() ?: return ""
    val minutes = ((now - at) / 60_000L).coerceAtLeast(0L)
    val (count, unit) = when {
        minutes < 1 -> return Lang.t("now")
        minutes < HOUR -> minutes to RelativeDateTimeFormatter.RelativeUnit.MINUTES
        minutes < DAY -> minutes / HOUR to RelativeDateTimeFormatter.RelativeUnit.HOURS
        minutes < 7 * DAY -> minutes / DAY to RelativeDateTimeFormatter.RelativeUnit.DAYS
        minutes < 30 * DAY -> minutes / (7 * DAY) to RelativeDateTimeFormatter.RelativeUnit.WEEKS
        minutes < 365 * DAY -> minutes / (30 * DAY) to RelativeDateTimeFormatter.RelativeUnit.MONTHS
        else -> minutes / (365 * DAY) to RelativeDateTimeFormatter.RelativeUnit.YEARS
    }
    val language = runCatching { ULocale.forLanguageTag(Lang.tag()) }.getOrNull() ?: ULocale.forLocale(Locale.getDefault())
    return RelativeDateTimeFormatter.getInstance(language).format(count.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
}

private const val HOUR = 60L
private const val DAY = 24 * HOUR
