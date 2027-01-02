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
package com.music.spotui.ui.extensions

import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.extensions.CatalogStatus
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionTexts
import com.music.spotui.extensions.ExtensionsState
import com.music.spotui.extensions.LosslessPrompt
import com.music.spotui.extensions.LosslessSources
import com.music.spotui.extensions.OrderRecommendations
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.CardText
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.components.shrinkingFrom
import com.music.spotui.ui.components.tallestText
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.backgroundToEdge
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.offWindowEdge
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.ui.window.toWindowEdge
import com.music.spotui.ui.window.windowLayout
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The extension store: Discover, Lossless, Search, Installed and Settings tabs over the store's own
 * bottom bar (the app's tab bar and mini player are hidden while it is open). The source orders are
 * arranged on the Settings quality pages.
 *
 * [initialTab] opens a tab directly, for example Lossless when the listener chose Lossless
 * quality without a lossless extension.
 */
@Composable
internal fun ExtensionStoreBody(
    store: ExtensionStore,
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenApproval: (String) -> Unit,
    onOpenDangerousMode: (String) -> Unit,
    initialTab: StoreTab = StoreTab.Discover,
) {
    val context = LocalContext.current
    val state by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    var tabName by rememberSaveable { mutableStateOf(initialTab.name) }
    val tab = StoreTab.valueOf(tabName)
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    val dialogs = remember { StoreDialogs() }
    // The cards tapped on this visit stay in Discover, where they show the progress and then "Open".
    val tapped = remember { mutableStateSetOf<String>() }

    LaunchedEffect(store) { store.refreshCatalog(force = false) }

    // Whether a lossless source is active is read off the main thread whenever the installed
    // extensions change.
    var losslessActive by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }
    LaunchedEffect(state.installed, refreshKey) {
        losslessActive = withContext(Dispatchers.Default) { runCatching { LosslessSources.anyActive() }.getOrDefault(false) }
    }

    val install: (ExtensionListing) -> Unit = { listing ->
        tapped += listing.id
        if (listing.hostAccounts.isNotEmpty() && !state.allowHostAccounts) {
            dialogs.hostAccountInstall = listing
        } else {
            scope.launch { installWithOffer(context, store, listing) }
        }
    }
    val update: (ExtensionListing) -> Unit = { listing -> scope.launch { store.update(listing.id) } }
    val open: (ExtensionListing) -> Unit = { listing -> onOpenDetail(listing.id) }

    // The system file picker for "Install from a file". `.sxt` has no MIME type the picker knows,
    // so every file is offered and the choice is checked after it is read.
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { installExtensionFile(context, uri, store) }
    }
    val installFromFile: () -> Unit = {
        runCatching { pickFile.launch(arrayOf("*/*")) }
            .onFailure { AppNotice.error(Lang.t("No file picker available")) }
    }

    BackHandler(enabled = category != null || tab != StoreTab.Discover) {
        if (category != null) category = null else tabName = StoreTab.Discover.name
    }

    // The catalogue is written in English, so only listeners of other languages need it translated.
    val written = remember(state.discover, state.installed) {
        if (ExtensionTexts.target() == "en") emptyList() else storeListings(state)
    }
    val translations = rememberExtensionTranslations(
        remember(written) { listedTexts(written) },
        remember(written) { written.map { it.name } },
    )
    val updates = state.installed.count { it.phase is ExtensionPhase.UpdateAvailable }
    CompositionLocalProvider(LocalExtensionText provides translations::of) {
        Column(Modifier.fillMaxSize().backgroundToEdge(StorePalette.Background)) {
            StoreStatusScrim(StorePalette.Background, resetKey = tab to category, modifier = Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = tab to category,
                    transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) using SizeTransform(clip = false) },
                    label = "store tab",
                ) { (shown, shownCategory) ->
                    when (shown) {
                        StoreTab.Discover -> if (shownCategory != null) {
                            StoreCategoryPage(
                                key = shownCategory,
                                state = state,
                                tapped = tapped,
                                onBack = { category = null },
                                onOpen = open,
                                onInstall = install,
                                onUpdate = update,
                            )
                        } else {
                            StoreDiscover(
                                state = state,
                                tapped = tapped,
                                losslessActive = losslessActive,
                                updates = updates,
                                onBack = onBack,
                                onOpen = open,
                                onInstall = install,
                                onUpdate = update,
                                onCategory = { category = it },
                                onTab = { tabName = it.name },
                                onRetry = { scope.launch { store.refreshCatalog(force = true) } },
                            )
                        }
                        StoreTab.Lossless -> StoreLossless(
                            state = state,
                            losslessActive = losslessActive,
                            onOpen = open,
                            onInstall = install,
                            onUpdate = update,
                            onTurnOn = { listing -> scope.launch { store.setEnabled(listing.id, true) } },
                            onChanged = { refreshKey++ },
                        )
                        StoreTab.Search -> StoreSearch(
                            state = state,
                            onOpen = open,
                            onInstall = install,
                            onUpdate = update,
                        )
                        StoreTab.Installed -> StoreInstalled(
                            store = store,
                            state = state,
                            dialogs = dialogs,
                            onOpenDetail = onOpenDetail,
                            onOpenApproval = onOpenApproval,
                            onOpenDangerousMode = onOpenDangerousMode,
                            onDiscover = { tabName = StoreTab.Discover.name },
                        )
                        StoreTab.Settings -> StoreSettings(store, state, dialogs, installFromFile)
                    }
                }
            }
            StoreBottomBar(selected = tab, badge = updates > 0) { picked ->
                category = null
                tabName = picked.name
            }
        }
    }

    StoreDialogHost(store = store, state = state, dialogs = dialogs)
}

/** Installs [listing], whose card then shows it, and offers Lossless with it when that choice is waiting. */
internal suspend fun installWithOffer(context: android.content.Context, store: ExtensionStore, listing: ExtensionListing) {
    if (!store.install(listing.id)) return
    if (listing.lossless && LosslessPrompt.pending(context) != null) {
        AppNotice.show(
            Lang.format("{} added", listing.name),
            AppNoticeKind.SUCCESS,
            AppNotice.LONG_MS,
            Lang.t("Use Lossless"),
        ) {
            LosslessPrompt.switchToLossless(context)
            LosslessSetupNotice.afterLosslessOn(context)
        }
    }
}

/** Listings of the store, without duplicates: the catalog, other developers' extensions, then installed-only ones. */
internal fun storeListings(state: ExtensionsState): List<ExtensionListing> =
    (state.discover + state.found + state.installed).associateBy { it.id }.values.toList()

/** The [listings] that Discover shows: what is not installed yet, and what was [tapped] on this visit. */
internal fun toDiscover(listings: List<ExtensionListing>, tapped: Set<String>): List<ExtensionListing> =
    listings.filter { it.phase is ExtensionPhase.NotInstalled || it.phase is ExtensionPhase.Installing || it.id in tapped }

/**
 * Extensions for the featured cards: all that play music, lossless ones and the most used first.
 * The others are only shown when every one that plays music is installed.
 */
internal fun featured(all: List<ExtensionListing>): List<ExtensionListing> {
    val offered = all.filter { it.phase !is ExtensionPhase.Broken }
    return offered.filter { ExtensionFeature.Play in it.features }.ifEmpty { offered }
        .sortedWith(
            // A card that is being installed from here keeps its place.
            compareByDescending<ExtensionListing> { (it.phase as? ExtensionPhase.NotInstalled)?.available != false }
                .thenByDescending { it.lossless }
                .thenByDescending { it.installs },
        )
}

/** How long a featured card stays before the next one comes. */
private const val FEATURED_MS = 5_000L

/** How often the featured cards can come round; the first card lies in the middle, so both ways are open. */
private const val FEATURED_ROUNDS = 1_000

/** The most dots under the featured cards; with more cards, the row of dots moves along. */
private const val FEATURED_DOTS = 9

internal fun brandOf(listing: ExtensionListing): Color =
    listing.brandColor?.let { Color(it.toInt()) } ?: StorePalette.Accent

// ---------------------------------------------------------------------------------------------
// Discover
// ---------------------------------------------------------------------------------------------

@Composable
private fun StoreDiscover(
    state: ExtensionsState,
    tapped: Set<String>,
    losslessActive: Boolean,
    updates: Int,
    onBack: () -> Unit,
    onOpen: (ExtensionListing) -> Unit,
    onInstall: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
    onCategory: (String) -> Unit,
    onTab: (StoreTab) -> Unit,
    onRetry: () -> Unit,
) {
    val all = toDiscover(state.discover, tapped)
    val hero = remember(all) { featured(all) }
    LazyColumn(Modifier.toWindowEdge().fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp, toEdge = true)) {
        item(key = "hero") {
            if (hero.isNotEmpty()) {
                FeaturedHero(hero, updates, onBack, onOpen, onInstall, onUpdate) { onTab(StoreTab.Installed) }
            } else {
                StoreTopBar(Lang.t("Extensions"), onBack = onBack)
            }
        }
        item(key = "chips") {
            val chipList = rememberLazyListState()
            LazyRow(
                state = chipList,
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(top = 16.dp, bottom = 8.dp).horizontalFadingEdges(chipList),
            ) {
                item { StoreChip(Lang.t("Top charts"), StoreGlyph.Chart) { onCategory(CATEGORY_TOP) } }
                item { StoreChip(Lang.t("Lossless"), StoreGlyph.Lossless) { onTab(StoreTab.Lossless) } }
                item { StoreChip(Lang.t("Music sources"), StoreGlyph.Play) { onCategory(CATEGORY_PLAY) } }
                item { StoreChip(Lang.t("Downloads"), StoreGlyph.Download) { onCategory(CATEGORY_DOWNLOAD) } }
                item { StoreChip(Lang.t("Lyrics"), StoreGlyph.Lyrics) { onCategory(CATEGORY_LYRICS) } }
                item { StoreChip(Lang.t("Looks"), StoreGlyph.Look) { onCategory(CATEGORY_LOOK) } }
            }
        }
        if (state.catalogStatus is CatalogStatus.Offline) {
            item(key = "offline") {
                StoreNoticeCard(
                    title = Lang.t("Couldn't load the store"),
                    body = Lang.t("Your extensions still work."),
                    action = Lang.t("Retry"),
                    onAction = onRetry,
                )
            }
        }
        if (!losslessActive) {
            item(key = "lossless_promo") {
                LosslessPromo(all.filter { it.lossless && it.id != hero.firstOrNull()?.id }) { onTab(StoreTab.Lossless) }
            }
        }
        val suggested = all.sortedWith(
            compareByDescending<ExtensionListing> { it.lossless }.thenByDescending { it.installs },
        )
        if (suggested.isNotEmpty()) {
            item(key = "suggested_header") {
                StoreSectionHeader(Lang.t("Suggested for you"), modifier = Modifier.padding(top = 14.dp)) { onCategory(CATEGORY_ALL) }
            }
            item(key = "suggested") { TileRow(suggested.take(10), onOpen) }
        }
        val lossless = all.filter { it.lossless }
        if (lossless.isNotEmpty()) {
            item(key = "lossless_header") {
                StoreSectionHeader(
                    Lang.t("Lossless sources"),
                    modifier = Modifier.padding(top = 18.dp),
                ) { onTab(StoreTab.Lossless) }
            }
            items(lossless.take(3), key = { "lossless_" + it.id }) { listing ->
                StoreListRow(listing, { onOpen(listing) }, { onInstall(listing) }, { onUpdate(listing) })
            }
        }
        val top = all.sortedByDescending { it.installs }.take(5)
        if (top.isNotEmpty()) {
            item(key = "top_header") {
                StoreSectionHeader(Lang.t("Top charts"), modifier = Modifier.padding(top = 18.dp)) { onCategory(CATEGORY_TOP) }
            }
            itemsIndexed(top, key = { _, it -> "top_" + it.id }) { index, listing ->
                StoreListRow(listing, { onOpen(listing) }, { onInstall(listing) }, { onUpdate(listing) }, rank = index + 1)
            }
        }
        val fresh = all.filter { !it.updatedAt.isNullOrBlank() }.sortedByDescending { it.updatedAt }
        if (fresh.size >= 2) {
            item(key = "new_header") {
                StoreSectionHeader(Lang.t("New and noteworthy"), modifier = Modifier.padding(top = 18.dp))
            }
            item(key = "new") { TileRow(fresh.take(10), onOpen) }
        }
        val extras = all.filter {
            !it.lossless && (ExtensionFeature.Lyrics in it.features || ExtensionFeature.Look in it.features ||
                ExtensionFeature.Blocks in it.features)
        }
        if (extras.isNotEmpty()) {
            item(key = "extras_header") {
                StoreSectionHeader(Lang.t("Lyrics and looks"), modifier = Modifier.padding(top = 18.dp)) { onCategory(CATEGORY_LYRICS) }
            }
            item(key = "extras") { TileRow(extras.take(10), onOpen) }
        }
        val others = toDiscover(state.found, tapped)
        if (others.isNotEmpty()) {
            item(key = "others_header") {
                StoreSectionHeader(Lang.t("From other developers"), modifier = Modifier.padding(top = 18.dp)) { onCategory(CATEGORY_OTHERS) }
            }
            items(others.take(5), key = { "others_" + it.id }) { listing ->
                StoreListRow(listing, { onOpen(listing) }, { onInstall(listing) }, { onUpdate(listing) })
            }
        }
        item(key = "footer") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StoreIcon(StoreGlyph.Shield, StorePalette.TextSecondary, size = 18.dp)
                Spacer(Modifier.width(10.dp))
                StoreText(
                    Lang.t("Every extension runs in a sandbox."),
                    12.sp,
                    color = StorePalette.TextSecondary,
                    maxLines = 3,
                    lineHeight = 16.sp,
                )
            }
        }
    }
}

@Composable
private fun TileRow(listings: List<ExtensionListing>, onOpen: (ExtensionListing) -> Unit) {
    val textHeight = tallestText(listings, StoreTileWidth) { listOf(CardText(it.name, 14f, 18f), CardText("", 12f)) }
    LazyRow(
        contentPadding = pagePadding(side = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.acrossPage().padding(top = 8.dp),
    ) {
        items(listings, key = { it.id }) { listing -> StoreAppTile(listing, textHeight) { onOpen(listing) } }
    }
}

/** The picture that an extension's author made for the store, which fades into the card below it. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ExtensionBanner(address: String, modifier: Modifier) {
    GlideImage(
        model = address,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        requestBuilderTransform = LeanArtwork.transform,
        modifier = modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0.55f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
            },
    )
}

/**
 * The featured card at the top of Discover, which reaches behind the status bar: the extension's icon
 * in a haze of its own colours, or the author's own picture, with a headline and the action button.
 * Several featured extensions page sideways, and by themselves while nobody touches them. After the
 * last one comes the first.
 */
@Composable
private fun FeaturedHero(
    listings: List<ExtensionListing>,
    updates: Int,
    onBack: () -> Unit,
    onOpen: (ExtensionListing) -> Unit,
    onInstall: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
    onUpdates: () -> Unit,
) {
    val count = listings.size
    val pager = key(listings.map { it.id }) {
        rememberPagerState(initialPage = if (count > 1) count * (FEATURED_ROUNDS / 2) else 0) { if (count > 1) count * FEATURED_ROUNDS else 1 }
    }
    val held by pager.interactionSource.collectIsDraggedAsState()
    val lifecycle = LocalLifecycleOwner.current
    val context = LocalContext.current
    LaunchedEffect(pager, held) {
        // A screen reader would lose the card it reads.
        val read = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
        if (held || count < 2 || read) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(FEATURED_MS)
                pager.animateScrollToPage(pager.currentPage + 1)
            }
        }
    }
    // The headline and the action fit into a low window together with the picture.
    val low = windowLayout().lowLandscape
    Box(Modifier.acrossPage(toEdge = true)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth()) { page ->
            val listing = listings[page % count]
            val banner = listing.screenshots.firstOrNull()
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 30.dp, bottomEnd = 30.dp))
                    .quietClick(role = Role.Button) { onOpen(listing) },
            ) {
                ExtensionHaze(listing.iconUrl, brandOf(listing), Modifier.matchParentSize())
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.16f), 0.3f to Color.Transparent, 0.62f to Color.Black.copy(alpha = 0.5f), 1f to Color.Black.copy(alpha = 0.78f)),
                    ),
                )
                Column {
                    Box(Modifier.fillMaxWidth().height(if (low) 156.dp else 300.dp)) {
                        if (banner != null) {
                            ExtensionBanner(banner, Modifier.fillMaxSize())
                        } else {
                            ExtensionIcon(
                                listing.name, listing.iconUrl, listing.brandColor,
                                size = if (low) 88.dp else 124.dp,
                                id = listing.id,
                                modifier = Modifier
                                    .statusBarsPadding()
                                    .align(if (low) Alignment.CenterEnd else Alignment.Center)
                                    .insidePage(toEdge = true)
                                    .padding(top = if (low) 0.dp else 20.dp, end = if (low) 72.dp else 0.dp)
                                    .shadow(28.dp, RoundedCornerShape(percent = 22), clip = false),
                            )
                        }
                        Row(
                            Modifier.align(Alignment.BottomStart).insidePage(toEdge = true).padding(horizontal = 24.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (listing.lossless) {
                                LosslessBadge(onDark = false)
                            } else {
                                StoreText(
                                    categoryOf(listing) ?: Lang.t("Extension"),
                                    13.sp,
                                    color = Color.White.copy(alpha = 0.8f),
                                    weight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    // The same lines for every card, so the page below stays where it is; a longer text gets smaller.
                    val lines = if (low) 1 else 2
                    BasicText(
                        xt(listing.tagline.ifBlank { listing.name }),
                        style = TextStyle(color = Color.White, fontFamily = AppSans, fontWeight = FontWeight.Bold, lineHeight = 1.2.em),
                        maxLines = lines,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = shrinkingFrom(30.sp, 18.sp),
                        modifier = Modifier.insidePage(toEdge = true).padding(horizontal = 24.dp).fillMaxWidth().height(with(LocalDensity.current) { (36.5f * lines).sp.toDp() }),
                    )
                    Row(
                        Modifier.insidePage(toEdge = true).fillMaxWidth().padding(start = 24.dp, end = 20.dp, top = if (low) 12.dp else 18.dp, bottom = 26.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (banner != null) {
                            ExtensionIcon(listing.name, listing.iconUrl, listing.brandColor, size = 52.dp, id = listing.id)
                            Spacer(Modifier.width(14.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            StoreText(listing.name, 17.sp, color = Color.White, weight = FontWeight.Medium)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                StoreText(listing.publisherName, 13.sp, Modifier.weight(1f, fill = false), Color.White.copy(alpha = 0.72f))
                                if (listing.installs > 0) StoreCount(StoreGlyph.Download, Lang.t("Installs"), shortCount(listing.installs))
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        StoreActionButton(listing, { onInstall(listing) }, { onUpdate(listing) }, { onOpen(listing) })
                    }
                }
            }
        }
        // Top bar over the card: leave the store on the left, updates on the right.
        Row(
            Modifier.offWindowEdge().fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIconButton(StoreGlyph.Back, Lang.t("Back"), onBack)
            Spacer(Modifier.weight(1f))
            Box {
                RoundIconButton(StoreGlyph.Bell, Lang.t("Updates"), onUpdates)
                if (updates > 0) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(StorePalette.Accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        StoreText(updates.coerceAtMost(9).toString(), 11.sp, color = Color.Black, weight = FontWeight.Bold)
                    }
                }
            }
        }
        if (count > 1) {
            val shown = pager.currentPage % count
            val dots = minOf(count, FEATURED_DOTS)
            val first = (shown - dots / 2).coerceIn(0, count - dots)
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (i in first until first + dots) {
                    Box(
                        Modifier
                            .size(width = if (i == shown) 16.dp else 6.dp, height = 6.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (i == shown) 0.9f else 0.35f)),
                    )
                }
            }
        }
    }
}

/** A round translucent button with a line icon, for the top bar over the featured card. */
@Composable
private fun RoundIconButton(glyph: StoreGlyph, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.32f))
            .quietClick(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        StoreIcon(glyph, Color.White, size = 22.dp)
    }
}

/** The plain top bar of the store's other pages: an optional back arrow and a large title. */
@Composable
internal fun StoreTopBar(title: String, subtitle: String? = null, onBack: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 6.dp)) {
        if (onBack != null) {
            Row(
                Modifier
                    .padding(horizontal = 12.dp)
                    .heightIn(min = 44.dp)
                    .quietClick(role = Role.Button, onClick = onBack),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StoreIcon(StoreGlyph.Back, StorePalette.Accent, size = 22.dp)
                StoreText(Lang.t("Back"), 16.sp, color = StorePalette.Accent)
            }
        } else {
            Spacer(Modifier.height(14.dp))
        }
        StoreText(title, 32.sp, weight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp))
        if (subtitle != null) {
            StoreText(
                subtitle,
                14.sp,
                color = StorePalette.TextSecondary,
                maxLines = 4,
                lineHeight = 19.sp,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
    }
}

/** A rounded card with a title, a line of text and a button, used for notices and offers. */
@Composable
internal fun StoreNoticeCard(
    title: String,
    body: String,
    action: String? = null,
    onAction: () -> Unit = {},
    eyebrow: String? = null,
    accent: Boolean = false,
    secondary: String? = null,
    onSecondary: () -> Unit = {},
) {
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(StorePalette.Surface)
            .let { if (accent) it.border(1.dp, StorePalette.Accent.copy(alpha = 0.45f), RoundedCornerShape(18.dp)) else it }
            .padding(18.dp),
    ) {
        if (eyebrow != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StoreIcon(StoreGlyph.Spark, StorePalette.Accent, size = 14.dp, filled = true)
                Spacer(Modifier.width(6.dp))
                StoreText(eyebrow, 12.sp, color = StorePalette.Accent, weight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(6.dp))
        }
        StoreText(title, 17.sp, weight = FontWeight.SemiBold, maxLines = 2, lineHeight = 22.sp)
        if (body.isNotBlank()) {
            StoreText(body, 14.sp, color = StorePalette.TextSecondary, maxLines = 3, lineHeight = 19.sp, modifier = Modifier.padding(top = 4.dp))
        }
        if (action != null || secondary != null) {
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (action != null) StorePill(action, primary = true, onClick = onAction)
                if (secondary != null) StorePill(secondary, primary = false, onClick = onSecondary)
            }
        }
    }
}

/** The card that offers lossless extensions while none is installed, with the icons of the first ones in [offered]. */
@Composable
private fun LosslessPromo(offered: List<ExtensionListing>, onOpen: () -> Unit) {
    Box(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .quietClick(role = Role.Button, onClick = onOpen),
    ) {
        ExtensionHaze(offered.firstOrNull()?.iconUrl, StorePalette.Accent, Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.42f)))
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                LosslessBadge(onDark = false)
                Spacer(Modifier.height(10.dp))
                StoreText(Lang.t("Hear songs in lossless FLAC"), 20.sp, color = Color.White, weight = FontWeight.Bold, maxLines = 3, lineHeight = 25.sp)
                Spacer(Modifier.height(14.dp))
                StorePill(Lang.t("See lossless extensions"), primary = true, onClick = onOpen)
            }
            Spacer(Modifier.width(12.dp))
            // Each icon stands half behind the one before it.
            Column(verticalArrangement = Arrangement.spacedBy((-22).dp)) {
                offered.take(3).forEachIndexed { index, listing ->
                    ExtensionIcon(
                        listing.name, listing.iconUrl, listing.brandColor,
                        size = 58.dp,
                        id = listing.id,
                        modifier = Modifier
                            .zIndex(-index.toFloat())
                            .offset(x = if (index % 2 == 0) (-10).dp else 6.dp)
                            .rotate(if (index % 2 == 0) -8f else 9f),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Category pages
// ---------------------------------------------------------------------------------------------

internal const val CATEGORY_ALL = "all"
internal const val CATEGORY_TOP = "top"
internal const val CATEGORY_PLAY = "play"
internal const val CATEGORY_DOWNLOAD = "download"
internal const val CATEGORY_LYRICS = "lyrics"
internal const val CATEGORY_LOOK = "look"
internal const val CATEGORY_OTHERS = "others"

@Composable
private fun StoreCategoryPage(
    key: String,
    state: ExtensionsState,
    tapped: Set<String>,
    onBack: () -> Unit,
    onOpen: (ExtensionListing) -> Unit,
    onInstall: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
) {
    val all = toDiscover(storeListings(state), tapped)
    val (title, list) = when (key) {
        CATEGORY_TOP -> Lang.t("Top charts") to all.sortedByDescending { it.installs }
        CATEGORY_PLAY -> Lang.t("Music sources") to all.filter { ExtensionFeature.Play in it.features }
        CATEGORY_DOWNLOAD -> Lang.t("Downloads") to all.filter { ExtensionFeature.Download in it.features }
        CATEGORY_LYRICS -> Lang.t("Lyrics") to all.filter { ExtensionFeature.Lyrics in it.features }
        CATEGORY_LOOK -> Lang.t("Looks") to all.filter { ExtensionFeature.Look in it.features || ExtensionFeature.Blocks in it.features }
        CATEGORY_OTHERS -> Lang.t("From other developers") to toDiscover(state.found, tapped)
        else -> Lang.t("All extensions") to all.sortedBy { it.name.lowercase() }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp)) {
        item(key = "top") { StoreTopBar(title, onBack = onBack) }
        if (list.isEmpty()) {
            item(key = "empty") {
                StoreText(
                    Lang.t("Nothing here yet."),
                    15.sp,
                    color = StorePalette.TextSecondary,
                    modifier = Modifier.padding(20.dp),
                )
            }
        }
        // Listing keys carry a prefix so an extension id can never equal one of the fixed row
        // keys above ("top", "empty"); a repeated key stops the list.
        itemsIndexed(list, key = { _, it -> "x_" + it.id }) { index, listing ->
            StoreListRow(
                listing,
                { onOpen(listing) },
                { onInstall(listing) },
                { onUpdate(listing) },
                rank = if (key == CATEGORY_TOP) index + 1 else null,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Lossless
// ---------------------------------------------------------------------------------------------

@Composable
private fun StoreLossless(
    state: ExtensionsState,
    losslessActive: Boolean,
    onOpen: (ExtensionListing) -> Unit,
    onInstall: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
    onTurnOn: (ExtensionListing) -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val all = remember(state) { storeListings(state).filter { it.lossless } }
    val installed = all.filter { it.phase !is ExtensionPhase.NotInstalled }
    val available = all.filter { it.phase is ExtensionPhase.NotInstalled }
    var losslessOn by remember { mutableStateOf(LosslessPrompt.losslessChosen(context)) }
    var pendingKey by remember { mutableStateOf(LosslessPrompt.pending(context)) }
    val pending = pendingKey != null
    val installedButOff = installed.isNotEmpty() && installed.none { it.enabled }
    val host = SpotishitPlugins.host
    val switchLossless: () -> Unit = {
        LosslessPrompt.switchToLossless(context)
        pendingKey = null
        losslessOn = LosslessPrompt.losslessChosen(context)
        onChanged()
        LosslessSetupNotice.afterLosslessOn(context)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp)) {
        item(key = "top") {
            StoreTopBar(Lang.t("Lossless"))
        }
        when {
            !losslessActive && installedButOff -> item(key = "prompt") {
                StoreNoticeCard(
                    eyebrow = if (pending) Lang.t("You chose Lossless") else null,
                    title = Lang.t("Your lossless sources are off"),
                    body = Lang.t("Turn one on below."),
                    accent = true,
                )
            }
            !losslessActive -> item(key = "prompt") {
                StoreNoticeCard(
                    eyebrow = if (pending) Lang.t("You chose Lossless") else null,
                    title = Lang.t("No lossless source installed yet"),
                    body = Lang.t("Install one below."),
                    accent = true,
                )
            }
            // Offer to switch back to Lossless once a source is ready.
            pending -> item(key = "pending") {
                StoreNoticeCard(
                    eyebrow = Lang.t("You chose Lossless"),
                    title = Lang.t("A lossless source is ready"),
                    body = Lang.t(
                        if (pendingKey == "cell_quality") "Switch mobile data quality to Lossless now?"
                        else "Switch Wi-Fi quality to Lossless now?",
                    ),
                    action = Lang.t("Use Lossless"),
                    onAction = switchLossless,
                    accent = true,
                )
            }
            !losslessOn -> item(key = "switch") {
                StoreNoticeCard(
                    eyebrow = Lang.t("Ready"),
                    title = Lang.t("Lossless quality is off"),
                    body = "",
                    action = Lang.t("Use Lossless"),
                    onAction = switchLossless,
                    accent = true,
                )
            }
        }
        if (installed.isNotEmpty()) {
            item(key = "installed_header") { StoreSectionHeader(Lang.t("Installed"), modifier = Modifier.padding(top = 10.dp)) }
            items(installed, key = { "i_" + it.id }) { listing ->
                val summary = host?.dispatcher?.sourceTimings?.summary(listing.id, true)
                val measured = summary?.let { com.music.spotui.plugin.host.dispatch.OrderAdvice.measureOf(it) }
                StoreListRow(
                    listing,
                    { onOpen(listing) },
                    { onInstall(listing) },
                    { onUpdate(listing) },
                    // Measured times describe a working source; one that is off or waiting for its
                    // sign-in shows that state instead.
                    detail = measured?.takeIf { listing.enabled && listing.account !is ExtensionAccount.SignedOut }
                        ?.let { measureText(it.servedMs, it.servedRate, it.samples, withSamples = false) }
                        ?: xt(extensionStatusPhrase(listing)),
                    onTurnOn = { onTurnOn(listing) },
                )
            }
        }
        if (available.isNotEmpty()) {
            item(key = "available_header") {
                StoreSectionHeader(Lang.t("Get a lossless source"), modifier = Modifier.padding(top = 14.dp))
            }
            items(available, key = { "a_" + it.id }) { listing ->
                StoreListRow(listing, { onOpen(listing) }, { onInstall(listing) }, { onUpdate(listing) }, detail = xt(listing.tagline))
            }
        }
        if (all.isEmpty()) {
            item(key = "none") {
                StoreText(
                    Lang.t("None right now."),
                    15.sp,
                    color = StorePalette.TextSecondary,
                    maxLines = 3,
                    modifier = Modifier.padding(20.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Search
// ---------------------------------------------------------------------------------------------

private enum class SearchFilter(val label: String) { All("All"), Lossless("Lossless"), Play("Plays music"), Download("Downloads"), Lyrics("Lyrics"), Look("Looks") }

@Composable
private fun StoreSearch(
    state: ExtensionsState,
    onOpen: (ExtensionListing) -> Unit,
    onInstall: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filterName by rememberSaveable { mutableStateOf(SearchFilter.All.name) }
    val filter = SearchFilter.valueOf(filterName)
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val all = remember(state) { storeListings(state) }
    val words = query.trim().lowercase().split(' ').filter { it.isNotBlank() }
    val results = all.filter { listing ->
        val text = (listing.name + " " + listing.tagline + " " + listing.description + " " + listing.publisherName).lowercase()
        words.all { it in text } && when (filter) {
            SearchFilter.All -> true
            SearchFilter.Lossless -> listing.lossless
            SearchFilter.Play -> ExtensionFeature.Play in listing.features
            SearchFilter.Download -> ExtensionFeature.Download in listing.features
            SearchFilter.Lyrics -> ExtensionFeature.Lyrics in listing.features
            SearchFilter.Look -> ExtensionFeature.Look in listing.features || ExtensionFeature.Blocks in listing.features
        }
    }.sortedWith(compareByDescending<ExtensionListing> { it.name.lowercase().startsWith(words.firstOrNull() ?: "") }.thenBy { it.name.lowercase() })
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp)) {
        item(key = "field") {
            Column(Modifier.statusBarsPadding().padding(top = 12.dp)) {
                Row(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(StorePalette.Surface)
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StoreIcon(StoreGlyph.Search, StorePalette.TextSecondary, size = 20.dp)
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) StoreText(Lang.t("Search extensions"), 17.sp, color = StorePalette.TextSecondary)
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = StorePalette.TextPrimary, fontSize = 17.sp, fontFamily = AppSans),
                            cursorBrush = SolidColor(StorePalette.Accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Box(Modifier.size(32.dp).quietClick(role = Role.Button) { query = "" }, contentAlignment = Alignment.Center) {
                            StoreIcon(StoreGlyph.Close, StorePalette.TextSecondary, size = 18.dp)
                        }
                    }
                }
                val filterList = rememberLazyListState()
                LazyRow(
                    state = filterList,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 12.dp, bottom = 6.dp).horizontalFadingEdges(filterList),
                ) {
                    items(SearchFilter.entries) { f ->
                        val on = f == filter
                        Box(
                            Modifier
                                .heightIn(min = 34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (on) StorePalette.Accent else StorePalette.Surface)
                                .quietClick(role = Role.Button) { filterName = f.name }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            StoreText(
                                Lang.t(f.label),
                                14.sp,
                                color = if (on) Color.Black else StorePalette.TextPrimary,
                                weight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
        if (results.isEmpty()) {
            item(key = "empty") {
                StoreText(
                    if (query.isBlank()) Lang.t("No extensions in this group yet.") else Lang.format("Nothing matches \"{}\".", query.trim()),
                    15.sp,
                    color = StorePalette.TextSecondary,
                    maxLines = 3,
                    modifier = Modifier.padding(20.dp),
                )
            }
        } else if (query.isBlank()) {
            item(key = "browse") { StoreSectionHeader(Lang.t("Browse all"), modifier = Modifier.padding(top = 8.dp)) }
        }
        // Prefixed for the same reason as the category list: "field", "empty" and "browse" are
        // fixed keys in this list.
        items(results, key = { "x_" + it.id }) { listing ->
            StoreListRow(listing, { onOpen(listing) }, { onInstall(listing) }, { onUpdate(listing) }, detail = xt(listing.tagline))
        }
    }
}

/**
 * One line about a measured source: how long it takes to start and how many songs it has, or, for
 * a source that returned no audio in any measured lookup, how long it took to give up.
 */
private fun measureText(servedMs: Long, servedRate: Double, samples: Int, withSamples: Boolean): String {
    val instant = servedMs < OrderRecommendations.INSTANT_MS
    if (servedRate <= 0.0) {
        return when {
            !withSamples -> Lang.format("No audio in {} tries", samples)
            instant -> Lang.format("No audio in {} tries · answers at once", samples)
            else -> Lang.format("No audio in {} tries · gives up after {}", samples, OrderRecommendations.seconds(servedMs))
        }
    }
    val songs = (servedRate * 10).toInt().coerceIn(0, 10)
    val start = if (instant) Lang.t("Starts at once") else Lang.format("Starts in {}", OrderRecommendations.seconds(servedMs))
    return if (withSamples) {
        Lang.format("{} · has {} of 10 songs · {} plays measured", start, songs, samples)
    } else {
        Lang.format("{} · has {} of 10 songs", start, songs)
    }
}
