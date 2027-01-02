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
package com.music.spotui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.music.spotui.cache.ThermalGuard
import com.music.spotui.power.PowerMode
import com.music.spotui.stream.Lang
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.FadingEdgeLength
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.screens.HomeFacet
import com.music.spotui.vibes.ChipStyle
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

/** The Wrapped chip gradient: lavender, periwinkle and a warm pale yellow. */
internal val WrappedChipColors = listOf(Color(0xFFA99CFF), Color(0xFF8FB0FF), Color(0xFFF3D98C))

/** The same gradient in deeper tones, for the Wrapped chip's name and outline on a light page. */
private val WrappedChipDeep = listOf(Color(0xFF5B47D8), Color(0xFF2B63D6), Color(0xFF8F6200))

/** The small pictures the Icons style draws beside each filter's name. */
enum class ChipGlyph { ALL, MUSIC, PODCASTS, AUDIOBOOKS, WRAPPED, FOLLOWING }

/**
 * One button of the Home filter bar: its name, its picture for the Icons style, whether it is
 * the Wrapped button, which keeps the Wrapped gradient in every style, and the narrower choice
 * that comes out from behind it while it is chosen, such as "Following" beside "Music".
 */
@Immutable
data class FilterChipItem(val label: String, val glyph: ChipGlyph, val wrapped: Boolean = false, val joined: FilterChipItem? = null)

/** The filter bar buttons for [facets], in their order, with translated names. "Following" belongs to those in [following]. */
fun filterChipItems(facets: List<HomeFacet>, following: Set<HomeFacet> = emptySet()): List<FilterChipItem> = facets.map { facet ->
    FilterChipItem(
        Lang.t(facet.label),
        ChipGlyph.valueOf(facet.name),
        wrapped = facet == HomeFacet.WRAPPED,
        joined = if (facet in following) FilterChipItem(Lang.t("Following"), ChipGlyph.FOLLOWING) else null,
    )
}

/**
 * The colours the filter bar draws with: on Home the colours of the active theme, in the
 * Customize editor the colours being edited, so its preview follows a colour change at once.
 */
@Immutable
data class ChipColors(
    val background: Color,
    val surface: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val outline: Color,
    val highlight: Color,
) {
    /** The accent colour for thin lines and names on the page. */
    val bright: Color get() = if (light) accent else lerp(accent, Color.White, 0.3f)

    /** Text drawn on the accent colour: the background colour on a light accent, white on a dark one. */
    val onAccent: Color get() = if (accent.luminance() > 0.3f) background else Color.White

    /**
     * The accent colour in a second tone, for the chip that is joined to a filled one: darker, or
     * lighter where the [ink] would not be read on the darker one.
     */
    fun second(ink: Color): Color {
        val darker = accent.shaded()
        val lighter = lerp(accent, Color.White, 0.24f)
        val read = contrast(darker, ink)
        return if (read >= 4.5f || read >= contrast(lighter, ink)) darker else lighter
    }

    /** Whether the page is light, so thin shapes and names need deep colours. */
    val light: Boolean get() = background.luminance() > 0.4f

    companion object {
        /** The colours of a ten-colour [palette] in the role order of ThemeStore.ROLES. */
        fun of(palette: IntArray): ChipColors = ChipColors(
            background = Color(palette[0]),
            surface = Color(palette[2]),
            text = Color(palette[4]),
            muted = Color(palette[5]),
            accent = Color(palette[6]),
            outline = Color(palette[7]),
            highlight = Color(palette[8]),
        )

        /** The colours of the active theme, black mode included. */
        fun theme(): ChipColors = of(IntArray(ThemeStore.DEFAULT.size) { ThemeStore.map(ThemeStore.DEFAULT[it]) })
    }
}

/** This colour as the second of two joined chips shows it. */
private fun Color.shaded(): Color = Color(red * 0.86f, green * 0.86f, blue * 0.86f, alpha)

private fun contrast(one: Color, other: Color): Float {
    val a = one.luminance() + 0.05f
    val b = other.luminance() + 0.05f
    return if (a > b) a / b else b / a
}

/** Dark text for the light Wrapped gradient. */
private val WrappedInk = Color(0xFF121212)

private val PillShape = CircleShape

/** Space above and below the chips inside the bar, where glows and lines can spill. */
private val BarGutter = 8.dp

/** Whether the Wrapped chip's light has passed across it in this session (Classic style). */
@Volatile
private var wrappedSweepPlayed = false

/**
 * Where the chips sit in the bar, and with them the marker (the Glass lens, the Segmented thumb
 * and the Tabs line), which stands on the chosen one. The places are read while drawing, so a chip
 * that moves redraws the bar without recomposing it.
 */
@Stable
private class ChipBarState {
    /** Each chip's box in the row, in pixels, by position. */
    val bounds = mutableStateMapOf<Int, Rect>()

    /** The boxes of the joined chips that show, by the position of the chip they come out of. */
    val joined = mutableStateMapOf<Int, Rect>()

    /** The chosen chip. A selection does not animate: the marker is on it in the frame that answers the tap. */
    var selected by mutableIntStateOf(-1)

    /** Whether the marker shows the Wrapped gradient instead of the accent colour. */
    var wrapped by mutableStateOf(false)

    /** Whether the chip that is joined to the chosen one is chosen too. */
    var joinedChosen by mutableStateOf(false)

    /** Where the chosen chip is once nothing moves any more. */
    var rest by mutableStateOf<ChipRest?>(null)

    val marker: Rect? get() = bounds[selected]

    /** The box around all [count] chips, whichever end the row begins at. */
    fun row(count: Int): Rect? {
        val first = bounds[0] ?: return null
        val last = joined[count - 1]?.let { bounds[count - 1]?.around(it) } ?: bounds[count - 1] ?: return null
        return first.around(last)
    }

    private fun Rect.around(other: Rect) = Rect(minOf(left, other.left), top, maxOf(right, other.right), bottom)
}

/**
 * Where the chosen chip rests, in pixels from the start of the row: it spans [start] to [end], with
 * the chip that is joined to it, the chip before it begins at [before], and the row is [width] long.
 */
private data class ChipRest(val before: Int, val start: Int, val end: Int, val width: Int)

/**
 * The scroll position that shows a chip spanning [start] to [end] (pixels along the scrolling
 * content) in full, with [margin] to spare at each edge, moving as little as possible from
 * [current]. Returns [current] when the chip already shows; a chip wider than the bar shows its
 * start. The result stays between 0 and [max].
 */
internal fun revealScroll(start: Float, end: Float, current: Int, viewport: Int, margin: Float, max: Int): Int {
    val goal = when {
        start - margin < current -> start - margin
        end + margin > current + viewport -> end + margin - viewport
        else -> return current
    }
    return goal.roundToInt().coerceIn(0, max.coerceAtLeast(0))
}

/** The length of the way of a joined chip; half of it is played ([com.music.spotui.ui.motion.QuickMotion]). */
internal const val JOINED_MS = 300

/** The spring that brings the chosen chip and the one before it into view. */
private val BarSpring = spring<Float>(dampingRatio = 1f, stiffness = 1_750f)

/**
 * The filter chips at the top of Home in the chosen [style], in one row that scrolls sideways and
 * fades at its ends. [selected] is the position of the chosen chip; [onSelect] receives the
 * position of a tapped one. The tapped chip shows as chosen at once, with no selection
 * animation, so the bar answers in the same frame as the feed below it. A chosen chip that is cut
 * off at an edge slides into view. With [enabled] off the bar is a picture only (the Customize
 * editor's style tiles). Nothing moves at all while the phone saves battery.
 *
 * The chosen chip's joined one, if it has one, slides out from behind it and moves the chips after
 * it along; it goes back when another chip is chosen. [joinedChosen] tells whether it is chosen
 * too, and [onJoined] is called when it is tapped.
 */
@Composable
fun FilterChipBar(
    items: List<FilterChipItem>,
    selected: Int,
    onSelect: (Int) -> Unit,
    style: ChipStyle,
    colors: ChipColors,
    modifier: Modifier = Modifier,
    edgePadding: Dp = 16.dp,
    enabled: Boolean = true,
    joinedChosen: Boolean = false,
    onJoined: () -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    // While the phone saves battery the press feedback, the Wrapped chip's light and the slide of
    // a cut-off chip into view are left out too.
    val quiet = remember { PowerMode.heatFloor(context) != ThermalGuard.NONE }
    val bar = remember { ChipBarState() }
    val scroll = rememberScrollState()
    var viewport by remember { mutableIntStateOf(0) }
    // Applied after composition and before drawing, so the marker is drawn on the new chip in
    // the frame that shows the new selection.
    SideEffect {
        bar.selected = selected
        bar.wrapped = items.getOrNull(selected)?.wrapped == true
        bar.joinedChosen = joinedChosen
    }
    if (enabled) LaunchedEffect(bar, quiet) {
        snapshotFlow { bar.rest to viewport }.collectLatest { (rest, width) ->
            if (rest == null || width == 0) return@collectLatest
            val pad = with(density) { edgePadding.roundToPx() }
            val goal = barScroll(rest.before, rest.start, rest.end, rest.width, pad, width, with(density) { FadingEdgeLength.toPx() })
            if (goal != scroll.value) {
                if (quiet) scroll.scrollTo(goal) else scroll.animateScrollTo(goal, BarSpring)
            }
        }
    }
    val gap = gapOf(style)
    val out = items.mapIndexed { index, item -> key(index) { rememberJoined(item.joined != null && index == selected, quiet) } }
    Box(
        modifier
            .onSizeChanged { viewport = it.width }
            .horizontalFadingEdges(scroll)
            .then(if (enabled) Modifier else Modifier.clearAndSetSemantics { }),
    ) {
        Layout(
            contents = listOf(
                {
                    items.forEachIndexed { index, item ->
                        val chip = ChipSpec(item, index == selected, index, colors, bar, quiet, enabled) { onSelect(index) }
                        Chip(style, chip, Modifier.onPlaced { bar.bounds.place(index, it) })
                    }
                },
                {
                    items.forEachIndexed { index, item ->
                        val joined = item.joined ?: return@forEachIndexed
                        if (!out[index].shown) return@forEachIndexed
                        DisposableEffect(index) { onDispose { bar.joined.remove(index) } }
                        val chosen = index == selected
                        val chip = ChipSpec(joined, chosen && joinedChosen, index, colors, bar, quiet, enabled && chosen, onJoined)
                        JoinedChip(style, chip, Modifier.layoutId(index).onPlaced { bar.joined.place(index, it) })
                    }
                },
            ),
            modifier = Modifier
                .horizontalScroll(scroll, enabled = enabled)
                .padding(horizontal = edgePadding, vertical = BarGutter)
                .drawBehind { drawMarker(style, bar, colors, items.size) },
        ) { (chipParts, joinedParts), _ ->
            val chips = chipParts.map { it.measure(Constraints()) }
            val joined = joinedParts.associate { it.layoutId as Int to it.measure(Constraints()) }
            val between = gap.roundToPx()
            val width = (chips.sumOf { it.width + between } - between).coerceAtLeast(0)
            val height = (chips + joined.values).maxOfOrNull { it.height } ?: 0
            bar.rest = chips.getOrNull(selected)?.let { chosen ->
                val start = chips.take(selected).sumOf { it.width + between }
                val more = joined[selected]?.width ?: 0
                val before = if (selected > 0) start - between - chips[selected - 1].width else start
                ChipRest(before, start, start + chosen.width + more, width + more)
            }
            // The row is as long as it gets, so the way of a joined chip only places the chips anew.
            layout(width + joined.values.sumOf { it.width }, height) {
                var x = 0
                chips.forEachIndexed { index, chip ->
                    chip.placeRelative(x, (height - chip.height) / 2, zIndex = 1f)
                    x += chip.width
                    joined[index]?.let { part ->
                        val reach = (part.width * out[index].way.value).roundToInt()
                        part.placeRelative(x + reach - part.width, (height - part.height) / 2)
                        x += reach
                    }
                    x += between
                }
            }
        }
    }
}

/** Notes the box of a chip that was placed. */
private fun SnapshotStateMap<Int, Rect>.place(index: Int, at: LayoutCoordinates) {
    val place = Rect(at.positionInParent(), at.size.toSize())
    if (this[index] != place) this[index] = place
}

/**
 * Where the bar scrolls to for the chosen chip, in pixels: the chip [before] it stands at the start,
 * [pad] from the edge, so the way back stays in sight. A chip that has no room beside that one keeps
 * its end in view. The row is [width] long without its padding, and the bar shows [viewport] of it.
 */
internal fun barScroll(before: Int, start: Int, end: Int, width: Int, pad: Int, viewport: Int, margin: Float): Int {
    val most = (width + pad * 2 - viewport).coerceAtLeast(0)
    return revealScroll(start + pad.toFloat(), end + pad.toFloat(), before.coerceIn(0, most), viewport, margin, most)
}

/** How far a joined chip has come out ([way], from 0 to 1), and whether anything of it is [shown]. */
@Stable
private class JoinedWay(val way: State<Float>, private val open: State<Boolean>) {
    val shown: Boolean by derivedStateOf { open.value || way.value > 0f }
}

/** The way of a joined chip, which is out while [open]. A tap on its way turns it around where it is. */
@Composable
private fun rememberJoined(open: Boolean, quiet: Boolean): JoinedWay {
    val way = animateFloatAsState(
        if (open) 1f else 0f,
        if (quiet) snap() else tween(JOINED_MS, easing = FastOutSlowInEasing),
        label = "joined-chip",
    )
    val isOpen = rememberUpdatedState(open)
    return remember(way) { JoinedWay(way, isOpen) }
}

@Composable
private fun Chip(style: ChipStyle, chip: ChipSpec, place: Modifier) = when (style) {
    ChipStyle.CLASSIC -> ClassicChip(chip, place)
    ChipStyle.GLASS -> GlassChip(chip, place)
    ChipStyle.SEGMENTED -> SegmentChip(chip, place)
    ChipStyle.TABS -> TabChip(chip, place)
    ChipStyle.NEON -> NeonChip(chip, place)
    ChipStyle.AURORA -> AuroraChip(chip, place)
    ChipStyle.ICONS -> IconChip(chip, place)
    ChipStyle.OUTLINE -> OutlineChip(chip, place)
}

/** Space between chips in each style; the Segmented chips share one track. */
private fun gapOf(style: ChipStyle): Dp = when (style) {
    ChipStyle.SEGMENTED -> 0.dp
    ChipStyle.TABS -> 2.dp
    else -> 8.dp
}

/**
 * Everything one chip needs to draw itself. [still] is always true: a change of selection shows at
 * once in every style. [quiet] is true while the phone saves battery, which also leaves out the
 * press feedback and the Wrapped chip's light.
 */
private class ChipSpec(
    val item: FilterChipItem,
    val selected: Boolean,
    val index: Int,
    val colors: ChipColors,
    val bar: ChipBarState,
    val quiet: Boolean,
    val enabled: Boolean,
    val onClick: () -> Unit,
) {
    val still: Boolean get() = true

    /** A chip with another one joined to it keeps its size while it is held, so the two do not come apart. */
    val steady: Boolean get() = quiet || (selected && item.joined != null)
}

// ---------------------------------------------------------------------------------------------
// Shared pieces
// ---------------------------------------------------------------------------------------------

/** The text style of chip names: the theme's font at 14 sp on a 20 sp line. */
@Composable
private fun labelStyle(weight: FontWeight): TextStyle = LocalTextStyle.current.merge(
    TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = weight, letterSpacing = 0.sp),
)

/**
 * A chip's name, laid out once and drawn while drawing, so colour changes during a selection
 * animation redraw it without recomposing. [paint] draws the laid-out text.
 */
@Composable
private fun ChipLabel(text: String, style: TextStyle, modifier: Modifier = Modifier, paint: DrawScope.(TextLayoutResult) -> Unit) {
    val measurer = rememberTextMeasurer()
    val layout = remember(text, style, measurer) { measurer.measure(text, style, maxLines = 1, softWrap = false) }
    val density = LocalDensity.current
    val width = with(density) { layout.size.width.toDp() }
    val height = with(density) { layout.size.height.toDp() }
    Canvas(modifier.size(width, height)) { paint(layout) }
}

/**
 * Runs [block] each time [key] changes after the chip was first shown, so one-off selection
 * animations play in answer to a tap and not when a chip appears already chosen.
 */
@Composable
private fun OnChange(key: Any?, block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(key) {
        if (first[0]) {
            first[0] = false
            return@LaunchedEffect
        }
        block()
    }
}

/** A 0-to-1 value that follows [on] over [millis] milliseconds, or jumps when [still]. */
@Composable
private fun rememberChoice(on: Boolean, still: Boolean, millis: Int = 200): State<Float> =
    animateFloatAsState(if (on) 1f else 0f, if (still) snap() else tween(millis, easing = FastOutSlowInEasing), label = "chip-choice")

/** A slight shrink while the chip is held down, applied while drawing. */
@Composable
private fun Modifier.pressScale(source: MutableInteractionSource, still: Boolean): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(
        if (pressed && !still) 0.94f else 1f,
        spring(dampingRatio = 0.55f, stiffness = 900f),
        label = "chip-press",
    )
    return this.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

/** Makes a chip a tab that can be tapped and reports whether it is chosen; nothing while disabled. */
private fun Modifier.chipClick(spec: ChipSpec, source: MutableInteractionSource, indication: androidx.compose.foundation.Indication? = null): Modifier =
    if (!spec.enabled) this else this
        .clickable(interactionSource = source, indication = indication, role = Role.Tab, onClick = spec.onClick)
        .semantics {
            contentDescription = spec.item.label
            role = Role.Tab
            selected = spec.selected
        }

/** The common size of every chip: at least 32 dp tall, growing with large text. */
private fun Modifier.chipBox(start: Dp, end: Dp = start): Modifier =
    this.heightIn(min = 32.dp).padding(start = start, end = end, top = 6.dp, bottom = 6.dp)

private fun wrappedBrush(left: Float, right: Float, alpha: Float = 1f, deep: Boolean = false): Brush = Brush.horizontalGradient(
    (if (deep) WrappedChipDeep else WrappedChipColors).let { stops -> if (alpha >= 1f) stops else stops.map { it.copy(alpha = it.alpha * alpha) } },
    startX = left,
    endX = right,
)

/** A rounded outline [width] wide drawn just inside the bounds. */
private fun DrawScope.insideOutline(brush: Brush, width: Float, alpha: Float = 1f) {
    drawRoundRect(
        brush = brush,
        topLeft = Offset(width / 2f, width / 2f),
        size = Size(size.width - width, size.height - width),
        cornerRadius = CornerRadius((size.height - width) / 2f),
        style = Stroke(width),
        alpha = alpha,
    )
}

/** Where a centred label sits along its chip, from the chip's box in the bar and the label's width. */
private fun labelLeft(chip: Rect, labelWidth: Float): Float = chip.left + (chip.width - labelWidth) / 2f

private fun labelTop(chip: Rect, labelHeight: Float): Float = chip.top + (chip.height - labelHeight) / 2f

// ---------------------------------------------------------------------------------------------
// Markers drawn behind the chips
// ---------------------------------------------------------------------------------------------

private fun DrawScope.drawMarker(style: ChipStyle, bar: ChipBarState, colors: ChipColors, count: Int) {
    when (style) {
        ChipStyle.GLASS -> drawGlassLens(bar, colors)
        ChipStyle.SEGMENTED -> drawSegmentTrack(bar, colors, count)
        ChipStyle.TABS -> drawTabLine(bar, colors, count)
        else -> Unit
    }
}

/** The Glass lens: a frosted pill with a bright rim and a soft coloured glow beneath it. */
private fun DrawScope.drawGlassLens(bar: ChipBarState, colors: ChipColors) {
    val m = bar.marker ?: return
    if (m.width <= 0f) return
    val w = if (bar.wrapped) 1f else 0f
    val r = m.height / 2f
    val glow = lerp(colors.accent, WrappedChipColors[0], w)
    val drop = 1.5.dp.toPx()
    for (k in 1..4) {
        val spread = k * 2.dp.toPx()
        drawRoundRect(
            color = glow.copy(alpha = 0.075f * (5 - k) / 4f),
            topLeft = Offset(m.left - spread, m.top - spread + drop),
            size = Size(m.width + spread * 2f, m.height + spread * 2f),
            cornerRadius = CornerRadius(r + spread),
        )
    }
    drawRoundRect(
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0.10f)), startY = m.top, endY = m.bottom),
        m.topLeft,
        m.size,
        CornerRadius(r),
    )
    drawRoundRect(colors.accent.copy(alpha = 0.2f), m.topLeft, m.size, CornerRadius(r), alpha = 1f - w)
    if (w > 0f) drawRoundRect(wrappedBrush(m.left, m.right), m.topLeft, m.size, CornerRadius(r), alpha = 0.45f * w)
    val line = 1.dp.toPx()
    drawRoundRect(
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.6f), Color.White.copy(alpha = 0.06f)), startY = m.top, endY = m.bottom),
        topLeft = Offset(m.left + line / 2f, m.top + line / 2f),
        size = Size(m.width - line, m.height - line),
        cornerRadius = CornerRadius(r - line / 2f),
        style = Stroke(line),
    )
    // A faint light along the top edge, as on curved glass.
    val y = m.top + 2.5.dp.toPx()
    drawLine(
        Brush.horizontalGradient(
            listOf(Color.Transparent, Color.White.copy(alpha = 0.34f), Color.Transparent),
            startX = m.left + r * 0.6f,
            endX = m.right - r * 0.6f,
        ),
        Offset(m.left + r * 0.6f, y),
        Offset(m.right - r * 0.6f, y),
        strokeWidth = 1.dp.toPx(),
        cap = StrokeCap.Round,
    )
}

/** The Segmented track under every chip and the thumb that marks the chosen one. */
private fun DrawScope.drawSegmentTrack(bar: ChipBarState, colors: ChipColors, count: Int) {
    if (count == 0) return
    val row = bar.row(count) ?: return
    val pad = 3.dp.toPx()
    val track = row.inflate(pad)
    val round = CornerRadius(track.height / 2f)
    drawRoundRect(colors.surface, track.topLeft, track.size, round)
    // A shade along the top inner edge gives the track depth.
    drawRoundRect(
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.24f), Color.Transparent), startY = track.top, endY = track.top + track.height * 0.5f),
        track.topLeft,
        track.size,
        round,
    )
    val m = bar.marker ?: return
    val r = CornerRadius(m.height / 2f)
    drawRoundRect(Color.Black.copy(alpha = 0.3f), Offset(m.left, m.top + 1.5.dp.toPx()), m.size, r)
    drawRoundRect(colors.accent, m.topLeft, m.size, r)
    val w = if (bar.wrapped) 1f else 0f
    if (w > 0f) drawRoundRect(wrappedBrush(m.left, m.right), m.topLeft, m.size, r, alpha = w)
    drawRoundRect(
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.Transparent), startY = m.top, endY = m.top + m.height * 0.6f),
        m.topLeft,
        m.size,
        r,
    )
}

/** The Tabs baseline, the line under the chosen name and the light that rises from it. */
private fun DrawScope.drawTabLine(bar: ChipBarState, colors: ChipColors, count: Int) {
    if (count == 0) return
    val row = bar.row(count) ?: return
    val hair = 1.dp.toPx()
    drawLine(colors.text.copy(alpha = 0.1f), Offset(row.left, row.bottom - hair / 2f), Offset(row.right, row.bottom - hair / 2f), strokeWidth = hair)
    val m = bar.marker ?: return
    val inset = 10.dp.toPx()
    val left = m.left + inset
    val right = m.right - inset
    if (right <= left) return
    val thick = 3.dp.toPx()
    val w = if (bar.wrapped) 1f else 0f
    val tint = lerp(colors.accent, WrappedChipColors[0], w)
    val centre = Offset((left + right) / 2f, m.bottom)
    val half = (right - left) / 2f + inset * 0.6f
    // The glow is a circle squashed into a low ellipse and cut at the line.
    clipRect(top = m.top - BarGutter.toPx(), bottom = m.bottom) {
        withTransform({ scale(1f, (m.height * 0.95f) / half, pivot = centre) }) {
            drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = 0.32f), Color.Transparent), center = centre, radius = half), radius = half, center = centre)
        }
    }
    bar.joined[bar.selected]?.let { more ->
        // It comes out from under the first line, whichever way the row runs.
        val from = minOf(left, more.left + inset)
        val to = maxOf(right, more.right - inset)
        val tone = if (bar.joinedChosen) colors.second(colors.background) else colors.accent.copy(alpha = 0.32f)
        drawRoundRect(tone, Offset(from, m.bottom - thick), Size(to - from, thick), CornerRadius(thick / 2f))
    }
    drawRoundRect(colors.accent, Offset(left, m.bottom - thick), Size(right - left, thick), CornerRadius(thick / 2f))
    if (w > 0f) drawRoundRect(wrappedBrush(left, right), Offset(left, m.bottom - thick), Size(right - left, thick), CornerRadius(thick / 2f), alpha = w)
}

// ---------------------------------------------------------------------------------------------
// The styles
// ---------------------------------------------------------------------------------------------

/**
 * Classic: solid pills in the interface style's surface; the chosen one takes the accent colour.
 * Wrapped is a dark pill with the gradient outline, filled with the gradient when chosen.
 */
@Composable
private fun ClassicChip(spec: ChipSpec, modifier: Modifier) {
    if (spec.item.wrapped) {
        ClassicWrappedChip(spec, modifier)
        return
    }
    val colors = spec.colors
    val on by rememberChoice(spec.selected, spec.still, 160)
    val source = remember { MutableInteractionSource() }
    val fill = lerp(colors.surface, colors.accent, on)
    val ink = lerp(colors.text, colors.background, on)
    Box(
        contentAlignment = Alignment.Center,
        // The shape is named for the fill as well: glass and outlined chips draw their edge along it.
        modifier = modifier.clip(PillShape).themedBackground(fill, PillShape)
            .chipClick(spec, source, LocalIndication.current)
            .chipBox(14.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.Medium)) { drawText(it, color = ink) }
    }
}

@Composable
private fun ClassicWrappedChip(spec: ChipSpec, modifier: Modifier) {
    val sweep = remember { Animatable(if (wrappedSweepPlayed || spec.quiet || !spec.enabled) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (sweep.value < 1f) sweep.animateTo(1f, tween(1_400, easing = FastOutSlowInEasing))
        if (spec.enabled) wrappedSweepPlayed = true
    }
    val selected = spec.selected
    val source = remember { MutableInteractionSource() }
    val surface = spec.colors.surface
    val deep = spec.colors.light
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(PillShape)
            .drawBehind {
                val brush = wrappedBrush(0f, size.width, deep = deep && !selected)
                if (selected) {
                    drawRoundRect(brush, cornerRadius = CornerRadius(size.height / 2f))
                } else {
                    drawRoundRect(surface, cornerRadius = CornerRadius(size.height / 2f))
                    insideOutline(brush, 1.5.dp.toPx())
                }
                val p = sweep.value
                if (p < 1f) {
                    val x = size.width * (-0.4f + 1.8f * p)
                    drawRect(
                        Brush.linearGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.45f), Color.Transparent),
                            start = Offset(x - size.height, 0f),
                            end = Offset(x + size.height, size.height),
                        ),
                    )
                }
            }
            .chipClick(spec, source, LocalIndication.current)
            .chipBox(14.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.Bold)) { drawText(it, color = if (selected) WrappedInk else if (deep) spec.colors.text else Color.White) }
    }
}

/**
 * Glass: faint frosted pills with a bright rim. A lens sits behind the chosen chip, and its name
 * is bright exactly where the lens covers it.
 */
@Composable
private fun GlassChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val bar = spec.bar
    val index = spec.index
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val clip = remember { Path() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pressScale(source, spec.steady)
            .drawBehind {
                drawFrost(colors, if (wrapped) wrappedBrush(0f, size.width, 0.8f, deep = colors.light) else null)
            }
            .chipClick(spec, source)
            .chipBox(15.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            if (wrapped) drawText(layout, brush = wrappedBrush(0f, size.width, deep = colors.light)) else drawText(layout, color = colors.text.copy(alpha = 0.74f))
            val chip = bar.bounds[index] ?: return@ChipLabel
            val lens = (bar.marker ?: return@ChipLabel).translate(-labelLeft(chip, size.width), -labelTop(chip, size.height))
            clip.reset()
            clip.addRoundRect(RoundRect(lens, CornerRadius(lens.height / 2f)))
            clipPath(clip) { drawText(layout, color = if (wrapped && !colors.light) Color.White else colors.text) }
        }
    }
}

/** A faint frosted pill with a bright rim, or with the given one. */
private fun DrawScope.drawFrost(colors: ChipColors, rim: Brush? = null) {
    drawRoundRect(colors.text.copy(alpha = 0.055f), cornerRadius = CornerRadius(size.height / 2f))
    insideOutline(rim ?: Brush.verticalGradient(listOf(colors.text.copy(alpha = 0.2f), colors.text.copy(alpha = 0.04f))), 1.dp.toPx())
}

/**
 * Segmented: the chips share one track, and a raised thumb marks the chosen one. The names change
 * colour exactly where the thumb covers them.
 */
@Composable
private fun SegmentChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val bar = spec.bar
    val index = spec.index
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val clip = remember { Path() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pressScale(source, spec.steady)
            .chipClick(spec, source)
            .chipBox(15.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            if (wrapped) drawText(layout, brush = wrappedBrush(0f, size.width, deep = colors.light)) else drawText(layout, color = colors.text.copy(alpha = 0.72f))
            val chip = bar.bounds[index] ?: return@ChipLabel
            val thumb = (bar.marker ?: return@ChipLabel).translate(-labelLeft(chip, size.width), -labelTop(chip, size.height))
            clip.reset()
            clip.addRoundRect(RoundRect(thumb, CornerRadius(thumb.height / 2f)))
            val ink = if (bar.wrapped) WrappedInk else colors.onAccent
            clipPath(clip) { drawText(layout, color = ink) }
        }
    }
}

/** Tabs: names only, the chosen one bright, with a glowing line under it. */
@Composable
private fun TabChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val on = rememberChoice(spec.selected, spec.still, 220)
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pressScale(source, spec.steady)
            .chipClick(spec, source)
            .chipBox(12.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            val k = on.value
            if (wrapped) {
                drawText(layout, brush = wrappedBrush(0f, size.width, deep = colors.light), alpha = 0.72f + 0.28f * k)
            } else {
                drawText(layout, color = lerp(colors.muted, colors.text, k))
            }
        }
    }
}

/**
 * Neon: dark pills with a faint outline. The chosen one is lit like a neon tube, with a bright
 * core line, a bloom around it and a glow on its name.
 */
@Composable
private fun NeonChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val selected = spec.selected
    val glow = remember { Animatable(if (selected) 1f else 0f) }
    OnChange(selected) {
        when {
            spec.still || !spec.enabled -> glow.snapTo(if (selected) 1f else 0f)
            selected -> glow.animateTo(
                1f,
                keyframes {
                    durationMillis = 440
                    0.85f at 50 using LinearEasing
                    0.18f at 110 using LinearEasing
                    0.95f at 170 using LinearEasing
                    0.5f at 230 using LinearEasing
                    1f at 440 using FastOutSlowInEasing
                },
            )
            else -> glow.animateTo(0f, tween(200))
        }
    }
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val tube = if (wrapped) WrappedChipColors[0] else colors.accent
    val plate = neonPlate(colors)
    val name = neonName(colors)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pressScale(source, spec.steady)
            .drawBehind { drawNeonTube(plate, colors, tube, glow.value, wrapped) }
            .chipClick(spec, source)
            .chipBox(15.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            val g = glow.value
            val shadow = if (g > 0.01f) Shadow(tube.copy(alpha = 0.9f * g), blurRadius = 10.dp.toPx() * g) else null
            if (wrapped) {
                drawText(layout, brush = wrappedBrush(0f, size.width), alpha = 0.75f + 0.25f * g, shadow = shadow)
            } else {
                drawText(layout, color = lerp(name, lerp(tube, Color.White, if (colors.light) 0.6f else 0.3f), g), shadow = shadow)
            }
        }
    }
}

/** A tube only looks lit on something dark, so on a light page each chip brings its own plate. */
private fun neonPlate(colors: ChipColors) = Color.Black.copy(alpha = if (colors.light) 0.86f else 0.28f)

private fun neonName(colors: ChipColors) = if (colors.light) Color.White.copy(alpha = 0.8f) else colors.muted

/** The plate of a Neon chip and its [tube], which is lit to the degree [g]. */
private fun DrawScope.drawNeonTube(plate: Color, colors: ChipColors, tube: Color, g: Float, wrapped: Boolean = false) {
    val r = CornerRadius(size.height / 2f)
    drawRoundRect(plate, cornerRadius = r)
    if (g > 0f) drawRoundRect(tube.copy(alpha = 0.1f * g), cornerRadius = r)
    val rest = if (wrapped) wrappedBrush(0f, size.width, 0.55f) else SolidColor(colors.text.copy(alpha = 0.16f))
    insideOutline(rest, 1.dp.toPx(), alpha = 1f - g)
    if (g <= 0f) return
    val tubeBrush = if (wrapped) wrappedBrush(0f, size.width) else SolidColor(tube)
    for ((width, alpha) in NEON_BLOOM) {
        drawRoundRect(tubeBrush, cornerRadius = r, style = Stroke(width.toPx()), alpha = alpha * g)
    }
    val coreBrush = if (wrapped) wrappedBrush(0f, size.width) else SolidColor(lerp(tube, Color.White, 0.45f))
    insideOutline(coreBrush, 1.5.dp.toPx(), alpha = g)
}

/** The bloom around a lit Neon chip: stroke widths and their strengths, widest first. */
private val NEON_BLOOM = listOf(11.dp to 0.05f, 7.dp to 0.09f, 4.dp to 0.18f)

/**
 * Aurora: plain pills; the chosen one is filled with a sweep of colours around the accent, with a
 * glossy top and a soft light on its right edge.
 */
@Composable
private fun AuroraChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val selected = spec.selected
    val sweep = remember { Animatable(if (selected) 1f else 0f) }
    val shown = rememberChoice(selected, spec.still, 180)
    OnChange(selected) {
        if (!selected) return@OnChange
        if (spec.still || !spec.enabled) {
            sweep.snapTo(1f)
        } else {
            sweep.snapTo(0f)
            sweep.animateTo(1f, tween(380, easing = FastOutSlowInEasing))
        }
    }
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val stops = remember(colors.accent, colors.highlight, wrapped) { if (wrapped) WrappedChipColors else auroraStops(colors.accent, colors.highlight) }
    val ink = if (wrapped) WrappedInk else if (stops[1].luminance() > 0.3f) colors.background else Color.White
    val bar = spec.bar
    val index = spec.index
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .pressScale(source, spec.steady)
            .clip(PillShape)
            .drawBehind {
                drawRect(colors.surface)
                val on = shown.value
                if (wrapped) insideOutline(wrappedBrush(0f, size.width), 1.dp.toPx(), alpha = 1f - on)
                if (on <= 0f) return@drawBehind
                val edge = size.width * sweep.value
                clipRect(right = edge) {
                    drawRect(Brush.linearGradient(stops, start = Offset(0f, size.height), end = Offset(size.width, 0f)), alpha = on)
                    drawRect(
                        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), Color.Transparent), endY = size.height * 0.6f),
                        alpha = on,
                    )
                }
                if (sweep.value < 1f) {
                    val glowWidth = 14.dp.toPx()
                    drawRect(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.4f * on), Color.Transparent),
                            startX = edge - glowWidth,
                            endX = edge + glowWidth * 0.4f,
                        ),
                        topLeft = Offset(edge - glowWidth, 0f),
                        size = Size(glowWidth * 1.4f, size.height),
                    )
                }
            }
            .chipClick(spec, source)
            .chipBox(15.dp),
    ) {
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            drawText(layout, color = colors.text)
            val on = shown.value
            val chip = bar.bounds[index] ?: return@ChipLabel
            if (on <= 0f) return@ChipLabel
            val edge = chip.width * sweep.value - (chip.width - size.width) / 2f
            if (edge <= 0f) return@ChipLabel
            clipRect(right = edge) { drawText(layout, color = lerp(colors.text, ink, on)) }
        }
    }
}

/** Three colours for the Aurora sweep: the accent and two neighbours on the colour wheel. */
private fun auroraStops(accent: Color, highlight: Color): List<Color> {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(accent.toArgbInt(), hsv)
    if (hsv[1] < 0.15f) return listOf(accent, lerp(accent, highlight, 0.5f), highlight)
    fun shifted(degrees: Float): Color {
        val out = hsv.copyOf()
        out[0] = (out[0] + degrees + 360f) % 360f
        return Color(android.graphics.Color.HSVToColor(out))
    }
    return listOf(shifted(-28f), accent, shifted(42f))
}

private fun Color.toArgbInt(): Int = android.graphics.Color.argb(
    (alpha * 255f).roundToInt(),
    (red * 255f).roundToInt(),
    (green * 255f).roundToInt(),
    (blue * 255f).roundToInt(),
)

/**
 * Icons: a small picture beside each name. The chosen chip is filled with the accent colour.
 */
@Composable
private fun IconChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val selected = spec.selected
    val on = rememberChoice(selected, spec.still, 180)
    val pop = remember { Animatable(1f) }
    OnChange(selected) {
        if (!selected || spec.still || !spec.enabled) return@OnChange
        pop.snapTo(0.55f)
        pop.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 520f))
    }
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val onFill = if (wrapped) WrappedInk else colors.onAccent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .pressScale(source, spec.steady)
            .clip(PillShape)
            .drawBehind {
                drawRect(colors.surface)
                val k = on.value
                if (k > 0f) {
                    if (wrapped) drawRect(wrappedBrush(0f, size.width), alpha = k) else drawRect(colors.accent, alpha = k)
                }
            }
            .chipClick(spec, source)
            .chipBox(start = 11.dp, end = 14.dp),
    ) {
        Canvas(
            Modifier
                .size(16.dp)
                .graphicsLayer { scaleX = pop.value; scaleY = pop.value },
        ) {
            val k = on.value
            if (wrapped && k < 1f) {
                drawGlyph(spec.item.glyph, wrappedBrush(0f, size.width), alpha = 1f - k)
                if (k > 0f) drawGlyph(spec.item.glyph, SolidColor(onFill), alpha = k)
            } else {
                drawGlyph(spec.item.glyph, SolidColor(lerp(colors.text, onFill, k)))
            }
        }
        Spacer(Modifier.width(6.dp))
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            drawText(layout, color = lerp(colors.text, onFill, on.value))
        }
    }
}

/**
 * Outline: thin outlined pills. The chosen one is tinted, its outline takes the accent colour and
 * a tick shows in front of the name.
 */
@Composable
private fun OutlineChip(spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val selected = spec.selected
    val on = rememberChoice(selected, spec.still, 200)
    val room by animateDpAsState(
        if (selected) 18.dp else 0.dp,
        if (spec.still) snap() else spring(dampingRatio = 0.8f, stiffness = 600f),
        label = "chip-tick-room",
    )
    val tick = remember { Animatable(if (selected) 1f else 0f) }
    OnChange(selected) {
        if (!selected) {
            tick.snapTo(0f)
        } else if (spec.still || !spec.enabled) {
            tick.snapTo(1f)
        } else {
            tick.snapTo(0f)
            tick.animateTo(1f, tween(300, delayMillis = 60, easing = FastOutSlowInEasing))
        }
    }
    val source = remember { MutableInteractionSource() }
    val wrapped = spec.item.wrapped
    val bright = colors.bright
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .pressScale(source, spec.steady)
            .drawBehind {
                val k = on.value
                val r = CornerRadius(size.height / 2f)
                if (k > 0f) {
                    if (wrapped) drawRoundRect(wrappedBrush(0f, size.width), cornerRadius = r, alpha = 0.2f * k)
                    else drawRoundRect(colors.accent, cornerRadius = r, alpha = 0.16f * k)
                }
                val width = (1f + 0.5f * k).dp.toPx()
                val line = if (wrapped) wrappedBrush(0f, size.width) else SolidColor(lerp(colors.text.copy(alpha = 0.3f), colors.accent, k))
                insideOutline(line, width)
            }
            .chipClick(spec, source)
            .chipBox(start = 12.dp, end = 14.dp),
    ) {
        Tick(room, tick.asState()) { width -> if (wrapped) wrappedBrush(0f, width, deep = colors.light) else SolidColor(bright) }
        ChipLabel(spec.item.label, labelStyle(FontWeight.SemiBold)) { layout ->
            if (wrapped) drawText(layout, brush = wrappedBrush(0f, size.width, deep = colors.light)) else drawText(layout, color = lerp(colors.text, bright, on.value))
        }
    }
}

/** The tick of a chosen Outline chip in a space [room] wide, drawn as far as [part]. */
@Composable
private fun Tick(room: Dp, part: State<Float>, brush: (width: Float) -> Brush) {
    val whole = remember { Path() }
    val drawn = remember { Path() }
    val measure = remember { PathMeasure() }
    Canvas(Modifier.width(room).height(16.dp)) {
        val p = part.value
        if (p <= 0f) return@Canvas
        val s = 14.dp.toPx()
        val top = (size.height - s) / 2f
        whole.reset()
        whole.moveTo(s * 0.1f, top + s * 0.55f)
        whole.lineTo(s * 0.4f, top + s * 0.82f)
        whole.lineTo(s * 0.92f, top + s * 0.22f)
        measure.setPath(whole, false)
        drawn.reset()
        measure.getSegment(0f, measure.length * p, drawn, true)
        // The space between the tick and the name is at the end of the room, whichever side that is.
        translate(left = if (layoutDirection == LayoutDirection.Rtl) size.width - s else 0f) {
            drawPath(drawn, brush(s), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// The chip that is joined to a chosen one
// ---------------------------------------------------------------------------------------------

/** The space between the chip it comes out of and its name, a little less than the space after the name. */
private val JoinedStart = 12.dp

/**
 * The narrower choice that comes out from behind the chosen chip, as "Following" does beside
 * "Music": in each style a second one of its chips, which goes on below the first. When it is
 * chosen too, it shows the colour of the first in a second tone. Its box is only the part that is
 * seen once it is out; its face reaches further back.
 */
@Composable
private fun JoinedChip(style: ChipStyle, spec: ChipSpec, modifier: Modifier) {
    val colors = spec.colors
    val on = spec.selected
    val source = remember { MutableInteractionSource() }
    val aurora = if (style != ChipStyle.AURORA) emptyList() else remember(colors.accent, colors.highlight) {
        auroraStops(colors.accent, colors.highlight).drop(1).reversed().map { it.shaded() }
    }
    val face = when (style) {
        ChipStyle.CLASSIC -> Modifier.clip(PillShape)
            .themedBackground(if (on) colors.second(colors.background) else colors.surface, PillShape)
            .indication(source, LocalIndication.current)
        ChipStyle.GLASS -> Modifier.drawBehind {
            drawFrost(colors)
            if (!on) return@drawBehind
            val round = CornerRadius(size.height / 2f)
            drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.05f))), cornerRadius = round)
            drawRoundRect(colors.accent.copy(alpha = 0.16f), cornerRadius = round)
            insideOutline(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.4f), Color.White.copy(alpha = 0.05f))), 1.dp.toPx())
        }
        ChipStyle.SEGMENTED -> Modifier.drawBehind {
            val round = CornerRadius(size.height / 2f)
            drawRoundRect(if (on) colors.second(colors.onAccent) else colors.text.copy(alpha = 0.1f), cornerRadius = round)
            if (on) drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.Transparent), endY = size.height * 0.6f), cornerRadius = round)
        }
        // The line below both names is drawn with the marker.
        ChipStyle.TABS -> Modifier
        ChipStyle.NEON -> Modifier.drawBehind { drawNeonTube(neonPlate(colors), colors, colors.accent.shaded(), if (on) 0.8f else 0f) }
        ChipStyle.AURORA -> Modifier.clip(PillShape).drawBehind {
            drawRect(colors.surface)
            if (!on) return@drawBehind
            drawRect(Brush.linearGradient(aurora, start = Offset(size.height, size.height), end = Offset(size.width, 0f)))
            drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.Transparent), endY = size.height * 0.6f))
        }
        ChipStyle.ICONS -> Modifier.clip(PillShape).drawBehind { drawRect(if (on) colors.second(colors.onAccent) else colors.surface) }
        ChipStyle.OUTLINE -> Modifier.drawBehind {
            if (on) drawRoundRect(colors.accent, cornerRadius = CornerRadius(size.height / 2f), alpha = 0.16f)
            insideOutline(SolidColor(if (on) colors.accent else colors.text.copy(alpha = 0.3f)), (if (on) 1.5f else 1f).dp.toPx())
        }
    }
    val ink = when (style) {
        ChipStyle.CLASSIC -> if (on) colors.background else colors.text
        ChipStyle.GLASS -> if (on) colors.text else colors.text.copy(alpha = 0.74f)
        ChipStyle.SEGMENTED -> if (on) colors.onAccent else colors.text.copy(alpha = 0.72f)
        ChipStyle.TABS -> if (on) colors.text else colors.muted
        ChipStyle.NEON -> if (on) lerp(colors.accent, Color.White, if (colors.light) 0.6f else 0.3f) else neonName(colors)
        ChipStyle.AURORA -> when {
            !on -> colors.text
            contrast(aurora[1], colors.background) > contrast(aurora[1], Color.White) -> colors.background
            else -> Color.White
        }
        ChipStyle.ICONS -> if (on) colors.onAccent else colors.text
        ChipStyle.OUTLINE -> if (on) colors.bright else colors.text
    }
    Box(modifier.fromBehind(spec.bar, spec.index, straight = style == ChipStyle.TABS, light = if (style == ChipStyle.NEON) NEON_BLOOM.first().first / 2 else 0.dp).chipClick(spec, source)) {
        Spacer(Modifier.matchParentSize().reachBack().then(face))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.chipBox(
                start = if (style == ChipStyle.TABS) 4.dp else JoinedStart,
                end = when (style) {
                    ChipStyle.CLASSIC, ChipStyle.ICONS, ChipStyle.OUTLINE -> 14.dp
                    ChipStyle.TABS -> 12.dp
                    else -> 15.dp
                },
            ),
        ) {
            if (style == ChipStyle.ICONS) {
                Canvas(Modifier.size(16.dp)) { drawGlyph(spec.item.glyph, SolidColor(ink)) }
                Spacer(Modifier.width(6.dp))
            }
            if (style == ChipStyle.OUTLINE && on) Tick(18.dp, remember { mutableStateOf(1f) }) { SolidColor(ink) }
            ChipLabel(spec.item.label, labelStyle(if (style == ChipStyle.CLASSIC) FontWeight.Medium else FontWeight.SemiBold)) { layout ->
                val glow = if (style == ChipStyle.NEON && on) Shadow(colors.accent.copy(alpha = 0.7f), blurRadius = 10.dp.toPx()) else null
                drawText(layout, color = ink, shadow = glow)
            }
        }
    }
}

/** Makes this face begin behind the chip it comes out of, so its round end there is never seen. */
private fun Modifier.reachBack(): Modifier = layout { measurable, constraints ->
    val back = constraints.maxHeight
    val face = measurable.measure(Constraints.fixed(constraints.maxWidth + back, constraints.maxHeight))
    layout(constraints.maxWidth, constraints.maxHeight) { face.placeRelative(-back, 0) }
}

/**
 * Draws a joined chip only where the chip at [index], which it comes out of, does not cover it. That
 * chip can be seen through in some styles, so the part behind it is left out. The chips there end
 * round, or at a [straight] line in a style without shapes. A chip that shines [light] far around
 * itself keeps that space too, so the light of the two does not add up there.
 */
private fun Modifier.fromBehind(bar: ChipBarState, index: Int, straight: Boolean, light: Dp): Modifier {
    val cover = Path()
    val shine = Path()
    val inside = Path()
    return drawWithContent {
        val own = bar.joined[index] ?: return@drawWithContent
        val front = (bar.bounds[index] ?: return@drawWithContent).translate(-own.left, -own.top)
        val round = if (straight) 0f else front.height / 2f
        val spill = BarGutter.toPx()
        val toRight = layoutDirection == LayoutDirection.Ltr
        clipRect(
            left = if (toRight) front.right - round else -spill,
            top = -spill,
            right = if (toRight) size.width + spill else front.left + round,
            bottom = size.height + spill,
        ) {
            if (straight) {
                this@drawWithContent.drawContent()
                return@clipRect
            }
            // It goes on below the soft edge of the chip in front, so the page does not shine through between them.
            cover.rewind()
            cover.addRoundRect(RoundRect(front.deflate(0.75f), CornerRadius(round)))
            if (light == 0.dp) {
                clipPath(cover, ClipOp.Difference) { this@drawWithContent.drawContent() }
                return@clipRect
            }
            shine.rewind()
            shine.addRoundRect(RoundRect(front.inflate(light.toPx()), CornerRadius(round + light.toPx())))
            inside.rewind()
            inside.addRect(Rect(front.left, 0f, size.width, size.height))
            shine.op(shine, inside, PathOperation.Difference)
            clipPath(cover, ClipOp.Difference) { clipPath(shine, ClipOp.Difference) { this@drawWithContent.drawContent() } }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Glyphs for the Icons style
// ---------------------------------------------------------------------------------------------

/** Draws the picture of [glyph] filling this square: a grid, a note, a microphone, a book, a person or a sparkle. */
internal fun DrawScope.drawGlyph(glyph: ChipGlyph, brush: Brush, alpha: Float = 1f) {
    val s = size.minDimension
    val line = s * 0.11f
    val stroke = Stroke(line, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (glyph) {
        ChipGlyph.ALL -> {
            val cell = s * 0.4f
            val gap = s * 0.14f
            val start = (s - cell * 2 - gap) / 2f
            for (row in 0..1) for (col in 0..1) {
                drawRoundRect(
                    brush,
                    topLeft = Offset(start + col * (cell + gap), start + row * (cell + gap)),
                    size = Size(cell, cell),
                    cornerRadius = CornerRadius(cell * 0.3f),
                    alpha = alpha,
                )
            }
        }
        ChipGlyph.MUSIC -> {
            val head = Rect(s * 0.12f, s * 0.62f, s * 0.5f, s * 0.92f)
            drawOval(brush, head.topLeft, head.size, alpha = alpha)
            val stemX = head.right - line / 2f
            drawLine(brush, Offset(stemX, head.center.y), Offset(stemX, s * 0.1f), strokeWidth = line, cap = StrokeCap.Round, alpha = alpha)
            val flag = Path().apply {
                moveTo(stemX, s * 0.1f)
                cubicTo(s * 0.62f, s * 0.2f, s * 0.92f, s * 0.26f, s * 0.86f, s * 0.52f)
            }
            drawPath(flag, brush, style = stroke, alpha = alpha)
        }
        ChipGlyph.PODCASTS -> {
            val body = Rect(s * 0.34f, s * 0.06f, s * 0.66f, s * 0.6f)
            drawRoundRect(brush, body.topLeft, body.size, CornerRadius(body.width / 2f), alpha = alpha)
            val cup = Path().apply {
                moveTo(s * 0.18f, s * 0.42f)
                cubicTo(s * 0.18f, s * 0.86f, s * 0.82f, s * 0.86f, s * 0.82f, s * 0.42f)
            }
            drawPath(cup, brush, style = stroke, alpha = alpha)
            drawLine(brush, Offset(s * 0.5f, s * 0.76f), Offset(s * 0.5f, s * 0.94f), strokeWidth = line, cap = StrokeCap.Round, alpha = alpha)
        }
        ChipGlyph.AUDIOBOOKS -> {
            val left = Path().apply {
                moveTo(s * 0.5f, s * 0.26f)
                cubicTo(s * 0.38f, s * 0.16f, s * 0.2f, s * 0.14f, s * 0.08f, s * 0.18f)
                lineTo(s * 0.08f, s * 0.82f)
                cubicTo(s * 0.2f, s * 0.78f, s * 0.38f, s * 0.8f, s * 0.5f, s * 0.9f)
            }
            val right = Path().apply {
                moveTo(s * 0.5f, s * 0.26f)
                cubicTo(s * 0.62f, s * 0.16f, s * 0.8f, s * 0.14f, s * 0.92f, s * 0.18f)
                lineTo(s * 0.92f, s * 0.82f)
                cubicTo(s * 0.8f, s * 0.78f, s * 0.62f, s * 0.8f, s * 0.5f, s * 0.9f)
            }
            drawPath(left, brush, style = stroke, alpha = alpha)
            drawPath(right, brush, style = stroke, alpha = alpha)
            drawLine(brush, Offset(s * 0.5f, s * 0.26f), Offset(s * 0.5f, s * 0.9f), strokeWidth = line * 0.8f, cap = StrokeCap.Round, alpha = alpha)
        }
        ChipGlyph.FOLLOWING -> {
            // A person with a check beside the shoulder.
            drawCircle(brush, s * 0.19f, Offset(s * 0.4f, s * 0.27f), alpha = alpha)
            val shoulders = Path().apply {
                moveTo(s * 0.06f, s * 0.92f)
                cubicTo(s * 0.06f, s * 0.52f, s * 0.4f, s * 0.5f, s * 0.54f, s * 0.6f)
            }
            drawPath(shoulders, brush, style = stroke, alpha = alpha)
            val check = Path().apply {
                moveTo(s * 0.52f, s * 0.8f)
                lineTo(s * 0.67f, s * 0.93f)
                lineTo(s * 0.95f, s * 0.6f)
            }
            drawPath(check, brush, style = stroke, alpha = alpha)
        }
        ChipGlyph.WRAPPED -> {
            // A four-pointed sparkle with curved sides, and a small one beside it.
            fun sparkle(cx: Float, cy: Float, r: Float) = Path().apply {
                moveTo(cx, cy - r)
                quadraticTo(cx + r * 0.16f, cy - r * 0.16f, cx + r, cy)
                quadraticTo(cx + r * 0.16f, cy + r * 0.16f, cx, cy + r)
                quadraticTo(cx - r * 0.16f, cy + r * 0.16f, cx - r, cy)
                quadraticTo(cx - r * 0.16f, cy - r * 0.16f, cx, cy - r)
                close()
            }
            drawPath(sparkle(s * 0.42f, s * 0.56f, s * 0.42f), brush, alpha = alpha)
            drawPath(sparkle(s * 0.82f, s * 0.2f, s * 0.17f), brush, alpha = alpha)
        }
    }
}
