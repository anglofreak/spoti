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
package com.music.spotui.share

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.Glide
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.lyrics.SpicyData
import com.music.spotui.lyrics.studio.StudioUiState
import com.music.spotui.lyrics.studio.buildStudioLines
import com.music.spotui.lyrics.studio.coverAccent
import com.music.spotui.lyrics.studio.lyricFontFamily
import com.music.spotui.lyrics.studio.readStudioConfig
import com.music.spotui.lyrics.studio.rememberLyricsFont
import com.music.spotui.play.SearchOverlay
import com.music.spotui.share.video.LyricClipRange
import com.music.spotui.share.video.LyricVideoSpec
import com.music.spotui.share.video.ShareVideoMaker
import com.music.spotui.stream.ClipSound
import com.music.spotui.stream.Lang
import com.music.spotui.ui.artist.shrinkingTap
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuScrim
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.components.rememberCopyLabel
import com.music.spotui.ui.theme.MenuSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.update.AppNotice
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Global entry point for the in-app share sheet. Any screen or menu can call [open], [openSong],
 * or [openItem] without hosting a sheet of its own.
 */
object ShareSheet {
    internal var current by mutableStateOf<ShareTarget?>(null)
        private set

    internal fun open(target: ShareTarget) {
        SearchOverlay.sheetOpening()
        current = target
    }

    /** Opens the share sheet for a song, preserving the exact link shared today (or null for local files). */
    fun openSong(
        song: SongsModel,
        link: String? = null,
        plainText: String = "",
        initialMode: ShareMode = ShareMode.SONG,
        initialPositionMs: Long = 0L,
    ) {
        val trackId = song.spotifyTrackId.orEmpty()
        val effectiveLink = link?.takeIf { it.isNotBlank() }
            ?: trackId.takeIf { it.isNotBlank() }?.let { "https://open.spotify.com/track/$it" }
        val fallback = plainText.ifBlank {
            Lang.format("Listening to {} by {}", song.title, song.singer)
        }
        val pos = if (initialPositionMs > 0L) initialPositionMs else currentPlayingPositionIfMatches(song)
        open(
            ShareTarget(
                kind = ShareTarget.KIND_SONG,
                title = song.title,
                subtitle = song.singer,
                coverUrl = song.coverUri,
                link = effectiveLink,
                plainText = fallback,
                trackId = trackId,
                song = song,
                initialMode = initialMode,
                initialPositionMs = pos,
            ),
        )
    }

    /** Opens the share sheet for an album, artist, playlist, show, or episode (single card, no switch). */
    fun openItem(
        kind: String,
        title: String,
        subtitle: String,
        coverUrl: String,
        link: String,
        cover: Bitmap? = null,
    ) {
        open(
            ShareTarget(
                kind = kind,
                title = title,
                subtitle = subtitle,
                coverUrl = coverUrl,
                initialCover = cover,
                link = link.takeIf { it.isNotBlank() },
                plainText = title,
            ),
        )
    }

    fun close() {
        current = null
    }

    private fun currentPlayingPositionIfMatches(song: SongsModel): Long {
        val player = SongPlayer.activeExoPlayer() ?: return 0L
        val req = SongPlayer.currentRequest
        if (req != null && req == song.url) return runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
        val mediaId = player.currentMediaItem?.mediaId.orEmpty()
        if (song.spotifyTrackId.isNotBlank() && mediaId.contains(song.spotifyTrackId)) {
            return runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
        }
        return 0L
    }
}

/**
 * Draws the active share sheet inside [com.music.spotui.App]'s [SheetsOverAll] overlay. Nothing
 * runs until a sheet is opened, and everything is released when it closes, except a video that the
 * listener asked to save, which is finished first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheetHost() {
    val target = ShareSheet.current ?: return
    AppModalBottomSheet(
        onDismissRequest = { ShareSheet.close() },
        containerColor = MenuSurface,
        shape = MenuSheetShape,
        scrimColor = MenuScrim,
        dragHandle = null,
    ) {
        ShareSheetContent(target = target, onDismiss = { ShareSheet.close() })
    }
}

@Composable
private fun ShareSheetContent(target: ShareTarget, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val config = LocalConfiguration.current

    val studioConfig = remember(target) { readStudioConfig(app) }
    val chromeFont = rememberLyricsFont()
    val lyricFont = remember(chromeFont, studioConfig.font, studioConfig.fontAdded) {
        lyricFontFamily(studioConfig.font, chromeFont, studioConfig.fontAdded)
    }

    // Cover, blurred cover, card color, and Studio accent. The cover belongs to the image cache and is never recycled here.
    var art by remember(target) { mutableStateOf<ShareArt?>(null) }
    LaunchedEffect(target) {
        art = withContext(Dispatchers.IO) {
            val cover = target.initialCover ?: target.coverUrl.takeIf { it.isNotBlank() }?.let { url ->
                runCatching { Glide.with(app).asBitmap().load(url).submit(600, 600).get() }.getOrNull()
            }
            ShareArt(
                cover,
                target.initialBlurred ?: cover?.let { makeBlurredPreview(it) },
                ShareCardRenderer.cardColorFrom(cover),
                target.initialAccent ?: cover?.let { coverAccent(it) },
            )
        }
    }

    // Lyrics lines (passed in from LineMenu, or looked up once via SpicyData for songs).
    var allLines by remember(target) { mutableStateOf(target.initialLines.orEmpty()) }
    LaunchedEffect(target) {
        if (!target.isSong || target.initialLines != null) return@LaunchedEffect
        SpicyData.request(
            app,
            target.trackId,
            target.title,
            target.subtitle,
            target.song?.album.orEmpty(),
            target.song?.durationMs?.toLong() ?: 0L,
            object : SpicyData.Callback {
                override fun done(data: JSONObject?, status: String?, cached: Boolean) {
                    if (data != null && allLines.isEmpty()) {
                        allLines = buildStudioLines(data, studioConfig)
                    }
                }

                override fun preview(data: JSONObject?, incomplete: Boolean) {
                    if (data != null && allLines.isEmpty()) {
                        allLines = buildStudioLines(data, studioConfig)
                    }
                }
            },
        )
    }

    val sungLines = remember(allLines) { allLines.filter { !it.isGap && it.text.isNotBlank() } }
    val modes = remember(target.isSong, allLines) { availableShareModes(target.isSong, allLines) }

    // Selected lines for the Lyrics card and clip range for the Video card.
    var selectedRange by remember(target, sungLines) {
        mutableStateOf(
            target.initialSelectedRange?.let { r ->
                if (sungLines.isEmpty()) IntRange.EMPTY
                else r.first.coerceIn(0, sungLines.lastIndex)..r.last.coerceIn(r.first.coerceIn(0, sungLines.lastIndex), sungLines.lastIndex)
            } ?: LyricSelection.defaultRange(sungLines, target.initialPositionMs),
        )
    }
    val songDurationMs = target.song?.durationMs?.toLong() ?: 0L
    var videoClip by remember(target, sungLines) {
        mutableStateOf(
            LyricClipRange.defaultClip(
                sung = sungLines,
                startLineHint = target.initialSelectedRange?.first,
                positionMs = target.initialPositionMs,
                songDurationMs = songDurationMs,
            ),
        )
    }
    var videoPortrait by remember(target) { mutableStateOf(false) }
    var cardBackground by remember(target) { mutableStateOf(CardBackground.COLOR) }
    var pickedLyricsColor by remember(target) { mutableStateOf<Int?>(null) }
    var editingLyrics by remember(target) { mutableStateOf(false) }

    val pagerState = rememberPagerState(initialPage = modes.indexOf(target.initialMode).coerceAtLeast(0), pageCount = { modes.size })
    // When Lyrics/Video arrive asynchronously and the sheet was opened requesting Lyrics, jump to it.
    var jumpedToInitial by remember(target) { mutableStateOf(target.initialMode == ShareMode.SONG) }
    LaunchedEffect(modes) {
        if (!jumpedToInitial) {
            val wanted = modes.indexOf(target.initialMode)
            if (wanted >= 0) {
                jumpedToInitial = true
                pagerState.scrollToPage(wanted)
            }
        }
    }
    val activeMode = modes.getOrElse(pagerState.currentPage) { ShareMode.SONG }

    val iconPx = with(LocalDensity.current) { CIRCLE.roundToPx() }
    val installedApps by produceState(emptyList<ShareApp>(), target) {
        value = withContext(Dispatchers.IO) { ShareApps.load(app, iconPx) }
    }

    // The cards are shown as the pictures that are shared, so a tap on Save or on an app finds them ready.
    val coverColor = art?.color ?: ShareCardRenderer.cardColorFrom(target.initialCover)
    val songCard by produceState<Bitmap?>(null, target, art, cardBackground) {
        val ready = art ?: return@produceState
        value = withContext(Dispatchers.Default) {
            ShareCardRenderer.renderSongCard(app, target.title, target.subtitle, ready.cover, ready.color, cardBackground)
        }
    }
    val lyricsColor = pickedLyricsColor ?: coverColor
    val chosenLines = remember(sungLines, selectedRange) {
        if (selectedRange.isEmpty()) emptyList()
        else sungLines.subList(selectedRange.first, (selectedRange.last + 1).coerceAtMost(sungLines.size)).map { it.text }
    }
    val lyricsCard by produceState<Bitmap?>(null, target, art, chosenLines, lyricsColor) {
        val ready = art ?: return@produceState
        if (chosenLines.isEmpty()) return@produceState
        value = withContext(Dispatchers.Default) {
            ShareCardRenderer.renderLyricsCard(
                app, chosenLines, target.title, target.subtitle, Lang.t("Song"), ready.cover, lyricsColor, studioConfig.font, studioConfig.fontAdded,
            )
        }
    }

    // Studio state object shared with ShareVideoCard live preview.
    val previewStudioState = remember(target, allLines, art, studioConfig) {
        StudioUiState().apply {
            title = target.title
            artist = target.subtitle
            trackId = target.trackId
            lines = allLines
            loading = false
            this.config = studioConfig
            isPlaying = true
            active = true
            cover = art?.cover?.takeUnless { it.isRecycled }?.asImageBitmap()
            blurred = art?.blurred?.takeUnless { it.isRecycled }?.asImageBitmap()
            accent = art?.accent?.let { Color(it) }
        }
    }

    // The video begins to be made as soon as the listener rests on it, and is made anew when they change it.
    val sound = remember(target) { ClipSound.of(app, target.song) }
    val maker = remember(target) { ShareVideoMaker(context, target) }
    DisposableEffect(maker) { onDispose { maker.close() } }
    val videoSpec by remember(target, sungLines) {
        derivedStateOf {
            art?.takeIf { allLines.isNotEmpty() }?.let { ready ->
                LyricVideoSpec(
                    title = target.title,
                    artist = target.subtitle,
                    trackId = target.trackId,
                    lines = allLines,
                    config = studioConfig,
                    cover = ready.cover?.takeUnless { it.isRecycled },
                    blurred = ready.blurred?.takeUnless { it.isRecycled },
                    accent = ready.accent,
                    startMs = videoClip.startMs,
                    endMs = videoClip.endMs,
                    portrait = videoPortrait,
                    sound = sound,
                )
            }
        }
    }
    LaunchedEffect(maker, videoSpec, activeMode) {
        val spec = videoSpec
        if (activeMode != ShareMode.VIDEO || spec == null) return@LaunchedEffect maker.rest()
        delay(VIDEO_REST_MS)
        maker.prepare(spec)
    }
    var savedMark by remember(activeMode, selectedRange, videoClip, videoPortrait, cardBackground, lyricsColor) { mutableStateOf(false) }

    /** Hands [then] the video as it is set now; its button [tap] shows how far it is until then. */
    fun withVideo(tap: String, keeps: Boolean = false, then: suspend (File) -> Unit) {
        scope.launch { maker.take(snapshotFlow { videoSpec }.filterNotNull().first(), tap, keeps, then) }
    }

    /** Hands [then] the card of the page as it is shown. */
    fun withCard(then: suspend (Bitmap) -> Unit) {
        val lyrics = activeMode == ShareMode.LYRICS
        scope.launch { then(snapshotFlow { if (lyrics) lyricsCard else songCard }.filterNotNull().first()) }
    }

    /** Sends what the page shows to [to], or to the system's list of apps. */
    fun send(tap: String, to: ShareApp?) {
        when {
            activeMode == ShareMode.VIDEO -> withVideo(tap) { file ->
                ShareApps.shareMedia(context, ShareCache.uriFor(app, file), ShareMime.VIDEO, to)
                onDismiss()
            }
            activeMode == ShareMode.SONG && to?.place?.takesCard != true && (target.link != null || to == null) -> {
                ShareApps.shareText(context, target.link ?: target.plainText, target.title, to)
                onDismiss()
            }
            else -> withCard { card ->
                val uri = withContext(Dispatchers.IO) { runCatching { ShareCache.writeImage(app, card, "card").second }.getOrNull() }
                if (uri == null) return@withCard AppNotice.error(Lang.t("Couldn't make the image"))
                ShareApps.shareMedia(context, uri, ShareMime.IMAGE, to)
                onDismiss()
            }
        }
    }

    fun save() {
        if (activeMode == ShareMode.VIDEO) {
            withVideo("save", keeps = true) { file ->
                val saved = withContext(Dispatchers.IO) { ShareApps.saveVideoToGallery(context, file, target.title) }
                savedMark = saved
                // The button that would show it is gone when the sheet was closed meanwhile.
                if (!saved) AppNotice.error(Lang.t("Couldn't save")) else if (maker.closed) AppNotice.success(Lang.t("Saved"))
            }
        } else {
            savedMark = true
            withCard { card ->
                if (withContext(Dispatchers.IO) { ShareApps.saveImageToGallery(context, card, target.title) }) return@withCard
                savedMark = false
                AppNotice.error(Lang.t("Couldn't save"))
            }
        }
    }

    val isLandscape = config.screenWidthDp > config.screenHeightDp
    if (editingLyrics && sungLines.isNotEmpty()) {
        BackHandler { editingLyrics = false }
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = (config.screenHeightDp * 0.9f).dp),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                MenuSheetHandle(below = 6.dp)
            }
            EditLyricsPanel(
                sungLines = sungLines,
                selectedRange = selectedRange,
                lineFont = lyricFont,
                card = lyricsCard,
                colors = remember(coverColor) { ShareCardRenderer.lyricsColors(coverColor) },
                color = lyricsColor,
                sideways = isLandscape,
                onColor = { pickedLyricsColor = it },
                onSelect = { selectedRange = it },
                onDone = { editingLyrics = false },
            )
        }
        return
    }

    val cardHeight = if (isLandscape) {
        // What the row of apps, the handle and the system's bars leave.
        (config.screenHeightDp - 200).dp.coerceIn(130.dp, 230.dp)
    } else {
        (config.screenHeightDp * 0.47f).dp.coerceIn(220.dp, 368.dp)
    }
    val copyLabel = rememberCopyLabel(
        when (activeMode) {
            ShareMode.SONG -> if (target.link != null) Lang.t("Copy link") else Lang.t("Copy")
            ShareMode.LYRICS -> Lang.t("Copy image")
            ShareMode.VIDEO -> Lang.t("Copy video")
        },
    )

    fun copy() {
        when (activeMode) {
            ShareMode.SONG -> if (ShareApps.copyText(app, target.link ?: target.plainText)) copyLabel.confirm()
            ShareMode.LYRICS -> withCard { card ->
                val copied = withContext(Dispatchers.IO) {
                    runCatching { ShareApps.copyMediaUri(app, "Lyrics", ShareCache.writeImage(app, card, "lyrics").second) }.getOrDefault(false)
                }
                if (copied) copyLabel.confirm() else AppNotice.error(Lang.t("Couldn't make the image"))
            }
            ShareMode.VIDEO -> withVideo("copy") { file ->
                if (ShareApps.copyMediaUri(app, "Video", ShareCache.uriFor(app, file))) copyLabel.confirm()
            }
        }
    }

    val cards: @Composable (Modifier) -> Unit = { modifier ->
        BoxWithConstraints(
            modifier = modifier.height(cardHeight),
            contentAlignment = Alignment.Center,
        ) {
            val widest = (maxWidth - 56.dp).coerceIn(180.dp, 356.dp)
            val upright = cardHeight * SONG_CARD_SHAPE
            fun widthOf(mode: ShareMode) = when (mode) {
                ShareMode.SONG -> upright
                ShareMode.LYRICS -> minOf(widest, cardHeight)
                ShareMode.VIDEO -> if (videoPortrait) upright else minOf(widest, cardHeight * (16f / 9f))
            }
            HorizontalPager(
                state = pagerState,
                contentPadding = PaddingValues(horizontal = (maxWidth - widest) / 2),
                pageSpacing = CARD_GAP,
                beyondViewportPageCount = 2,
                modifier = Modifier.fillMaxSize().then(if (isLandscape) Modifier.horizontalFadingEdges(pagerState) else Modifier),
            ) { page ->
                val mode = modes[page]
                Box(
                    Modifier.fillMaxSize().besideNeighbours(pagerState, page, modes.map(::widthOf), widest),
                    // As in the official app, the cards stand on one line, whatever their height is.
                    contentAlignment = if (mode == ShareMode.VIDEO) Alignment.Center else Alignment.BottomCenter,
                ) {
                    when (mode) {
                        ShareMode.SONG -> ShareCard(songCard, Color(coverColor), Modifier.size(upright, cardHeight))
                        ShareMode.LYRICS -> ShareCard(lyricsCard, Color(lyricsColor), Modifier.size(widthOf(mode)))
                        ShareMode.VIDEO -> ShareVideoCard(
                            uiState = previewStudioState,
                            clip = videoClip,
                            speed = sound.speed,
                            portrait = videoPortrait,
                            hasAudio = !maker.silent,
                            active = activeMode == ShareMode.VIDEO,
                            modifier = Modifier.width(widthOf(mode)),
                        )
                    }
                }
            }
        }
    }
    val controls: @Composable () -> Unit = {
        // Segmented white-pill mode switch (hidden when only Song is available).
        if (modes.size > 1) {
            ShareModeSwitch(
                modes = modes,
                selectedIndex = pagerState.currentPage,
                onSelect = { idx -> scope.launch { pagerState.animateScrollToPage(idx) } },
            )
        }

        // Per-mode customization row below the switch.
        Spacer(Modifier.height(16.dp))
        when (activeMode) {
            ShareMode.SONG -> BackgroundSwatchRow(
                baseColor = coverColor,
                selected = cardBackground,
                onSelect = { cardBackground = it },
            )
            ShareMode.LYRICS -> EditLyricsPill(onClick = { editingLyrics = true })
            ShareMode.VIDEO -> VideoTrimControls(
                sungLines = sungLines,
                clip = videoClip,
                speed = sound.speed,
                portrait = videoPortrait,
                songDurationMs = songDurationMs,
                onClipChange = { videoClip = it },
                onTogglePortrait = { videoPortrait = !videoPortrait },
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MenuSheetHandle(below = 14.dp)
        if (isLandscape) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                cards(Modifier.weight(1f))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { controls() }
            }
        } else {
            cards(Modifier.fillMaxWidth())
            if (modes.size > 1) Spacer(Modifier.height(17.dp))
            controls()
        }

        Spacer(Modifier.height(if (isLandscape) 12.dp else 22.dp))
        HorizontalDivider(color = ZiroTextPrimary.copy(alpha = 0.14f))
        Spacer(Modifier.height(14.dp))

        // Copy, Save, the installed apps and More.
        val mime = when (activeMode) {
            ShareMode.SONG -> if (target.link != null) ShareMime.TEXT else ShareMime.IMAGE
            ShareMode.LYRICS -> ShareMime.IMAGE
            ShareMode.VIDEO -> ShareMime.VIDEO
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        ) {
            item(key = "copy") {
                val link = activeMode == ShareMode.SONG && target.link != null
                ShareCircle(copyLabel.text, if (link) MenuGlyphs.Link else MenuGlyphs.Copy, maker.progress("copy"), onClick = ::copy)
            }
            item(key = "save") {
                ShareCircle(
                    if (savedMark) Lang.t("Saved") else Lang.t("Save"),
                    if (savedMark) MenuGlyphs.Checked else MenuGlyphs.Download,
                    maker.progress("save"),
                    onClick = { if (!savedMark) save() },
                )
            }
            items(installedApps, key = { it.place.id }) { place ->
                val takes = place.takes(if (mime == ShareMime.TEXT && place.place.takesCard) ShareMime.IMAGE else mime)
                ShareCircle(
                    Lang.name(place.label),
                    MenuGlyphs.Sms,
                    maker.progress(place.place.id),
                    enabled = takes,
                    picture = place.icon.takeUnless { place.place.id == "sms" },
                    onClick = { send(place.place.id, place) },
                )
            }
            item(key = "more") {
                ShareCircle(Lang.t("More"), MenuGlyphs.Dots, maker.progress("more"), onClick = { send("more", null) })
            }
        }
    }
}

/** What the cards and the video take from the cover. */
private class ShareArt(val cover: Bitmap?, val blurred: Bitmap?, val color: Int, val accent: Int?)

/** How long the video page has to stay as it is before its video is begun. */
private const val VIDEO_REST_MS = 350L

private val CIRCLE = 56.dp
private val CARD_GAP = 16.dp
private const val SONG_CARD_SHAPE = 207f / 368f

/**
 * Puts the card of [page] next to the edge of its neighbours. The pager gives every page the width [stride], but the cards
 * have [widths] of their own, which would leave gaps between them.
 */
@Composable
private fun Modifier.besideNeighbours(pager: PagerState, page: Int, widths: List<Dp>, stride: Dp): Modifier {
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val middles = widths.middles()
    return graphicsLayer {
        val at = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, middles.lastIndex.toFloat())
        val before = at.toInt()
        val shown = lerp(middles[before], middles[minOf(before + 1, middles.lastIndex)], at - before)
        translationX = direction * ((middles[page] - shown) - (stride + CARD_GAP) * (page - at)).toPx()
    }
}

/** Where the middle of each card lies when cards of these widths stand side by side; the first is at 0. */
private fun List<Dp>.middles(): List<Dp> =
    indices.runningFold(0.dp) { at, i -> if (i + 1 < size) at + this[i] / 2 + CARD_GAP + this[i + 1] / 2 else at }.take(size)

/** One of the cards, as the picture that is shared, or its [color] until that is drawn. */
@Composable
internal fun ShareCard(picture: Bitmap?, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(16.dp)).background(color)) {
        if (picture != null) {
            Image(remember(picture) { picture.asImageBitmap() }, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** Segmented switch with a sliding white pill matching Spotify's Song | Lyrics | Video control. */
@Composable
private fun ShareModeSwitch(
    modes: List<ShareMode>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val darkSheet = MenuSurface.luminance() < 0.5f
    val pillFill = if (darkSheet) Color.White else Color(0xFF1A1A1A)
    val pillInk = if (darkSheet) Color.Black else Color.White
    BoxWithConstraints(
        modifier = Modifier
            .padding(horizontal = 44.dp)
            .widthIn(max = 322.dp)
            .fillMaxWidth()
            .height(30.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))
            .clip(CircleShape)
            .background(ZiroTextPrimary.copy(alpha = 0.14f)),
    ) {
        val segWidth = maxWidth / modes.size
        val pillOffset by animateDpAsState(
            targetValue = segWidth * selectedIndex.coerceIn(0, modes.lastIndex),
            animationSpec = tween(180),
            label = "shareModePill",
        )
        Box(
            modifier = Modifier
                .offset(x = pillOffset)
                .width(segWidth)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(pillFill),
        )
        Row(Modifier.fillMaxSize()) {
            modes.forEachIndexed { index, mode ->
                val isSelected = index == selectedIndex
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .shrinkingTap(0.95f, role = Role.Tab) { onSelect(index) }
                        .semantics { selected = isSelected },
                ) {
                    Text(
                        text = when (mode) {
                            ShareMode.SONG -> Lang.t("Song")
                            ShareMode.LYRICS -> Lang.t("Lyrics")
                            ShareMode.VIDEO -> Lang.t("Video")
                        },
                        color = if (isSelected) pillInk else ZiroTextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Four circles under the Song card: cover colour, cover-to-black gradient, black, and the photo on paper. */
@Composable
private fun BackgroundSwatchRow(
    baseColor: Int,
    selected: CardBackground,
    onSelect: (CardBackground) -> Unit,
) {
    val color = Color(baseColor)
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        CardBackground.entries.forEach { bg ->
            val fill = when (bg) {
                CardBackground.COLOR -> Modifier.background(color)
                CardBackground.GRADIENT -> Modifier.background(Brush.verticalGradient(listOf(color, Color(0xFF0E0E0E))))
                CardBackground.BLACK -> Modifier.background(Color(0xFF101010))
                CardBackground.PAPER -> Modifier
            }
            Swatch(bg == selected, fill, onClick = { onSelect(bg) }) {
                if (bg == CardBackground.PAPER) Icon(MenuGlyphs.CoverArt, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(17.dp))
            }
        }
    }
}

/** A round choice of a colour or a look, with a white ring around the one in use. */
@Composable
internal fun Swatch(chosen: Boolean, fill: Modifier, onClick: () -> Unit, content: @Composable () -> Unit = {}) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .shrinkingTap(role = Role.RadioButton, onClick = onClick)
            .size(32.dp)
            .clip(CircleShape)
            .then(fill)
            .border(2.dp, if (chosen) ZiroTextPrimary else ZiroTextPrimary.copy(alpha = 0.3f), CircleShape)
            .semantics {
                selected = chosen
                contentDescription = Lang.t("Background")
            },
    ) { content() }
}

/** Pill button below the Lyrics switch that opens the line picker. */
@Composable
private fun EditLyricsPill(onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .shrinkingTap(0.95f, onClick = onClick)
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(ZiroSurfaceRaised)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Icon(MenuGlyphs.Pencil, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = Lang.t("Edit lyrics"),
            color = ZiroTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/** One place of the row: its [mark], or the [picture] of an app, over its name, with a ring while it waits for the video. */
@Composable
private fun ShareCircle(
    label: String,
    mark: ImageVector,
    progress: Float?,
    enabled: Boolean = true,
    picture: Bitmap? = null,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .shrinkingTap(enabled = enabled, onClick = onClick)
            .width(74.dp)
            .alpha(if (enabled) 1f else 0.36f),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(CIRCLE).clip(CircleShape).background(ZiroSurfaceRaised)) {
            if (picture != null) {
                Image(remember(picture) { picture.asImageBitmap() }, contentDescription = null, modifier = Modifier.fillMaxSize())
            } else {
                Icon(mark, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(22.dp))
            }
            if (progress != null) {
                val ring by animateFloatAsState(progress, tween(200, easing = LinearEasing), label = "shareRing")
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 3.dp.toPx()
                    drawCircle(Color.Black.copy(alpha = 0.45f))
                    drawArc(
                        Color.White, startAngle = -90f, sweepAngle = 360f * ring.coerceIn(0.03f, 1f), useCenter = false,
                        topLeft = Offset(stroke, stroke), size = Size(size.width - stroke * 2, size.height - stroke * 2),
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = label,
            color = ZiroTextPrimary,
            // With large text no more than what still keeps a word such as "Messages" on one line.
            fontSize = LocalDensity.current.fontScale.let { 12.sp * (minOf(it, 1.25f) / it) },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            lineHeight = 1.25.em,
        )
    }
}

/** Fast small blurred copy of [source] for the Studio video backdrop when SpicyArt has none cached. */
private fun makeBlurredPreview(source: Bitmap): Bitmap? = runCatching {
    val size = 48
    val small = Bitmap.createScaledBitmap(source, size, size, true)
    val pixels = IntArray(size * size)
    small.getPixels(pixels, 0, size, 0, 0, size, size)
    val temp = IntArray(size * size)
    repeat(2) {
        boxBlurPass(pixels, temp, size, size, horizontal = true)
        boxBlurPass(temp, pixels, size, size, horizontal = false)
    }
    small.setPixels(pixels, 0, size, 0, 0, size, size)
    small
}.getOrNull()

private fun boxBlurPass(src: IntArray, dst: IntArray, w: Int, h: Int, horizontal: Boolean) {
    val radius = 3
    for (y in 0 until h) {
        for (x in 0 until w) {
            var r = 0
            var g = 0
            var b = 0
            var count = 0
            for (d in -radius..radius) {
                val sx = if (horizontal) (x + d).coerceIn(0, w - 1) else x
                val sy = if (horizontal) y else (y + d).coerceIn(0, h - 1)
                val c = src[sy * w + sx]
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                b += c and 0xFF
                count++
            }
            dst[y * w + x] = (0xFF shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
        }
    }
}
