@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.andrewhnn.foldsync.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first

/**
 * Where the phone folds, in dp from the window's left ([upright]) or top edge. [half]: it is held half open, so each side of
 * the fold is a surface of its own.
 */
data class Fold(val upright: Boolean, val from: Dp, val to: Dp, val half: Boolean = false)

/** The window's shape decides the layout: one column and a bar below, or two halves that meet at the fold. */
enum class Layout { ONE, SIDES, STACK }

val WIDE = 600.dp

/** A half smaller than this, either way, is no use. */
private val MIN_HALF = 200.dp

fun layoutFor(width: Dp, height: Dp, fold: Fold?): Layout = when {
    fold?.half == true && !fold.upright && fold.from >= MIN_HALF && height - fold.to >= MIN_HALF -> Layout.STACK
    fold?.half == true && fold.upright -> if (fold.splits(width)) Layout.SIDES else Layout.ONE
    width >= WIDE -> Layout.SIDES
    else -> Layout.ONE
}

/** Both sides of an upright fold are wide enough for half a page. */
private fun Fold.splits(width: Dp) = upright && from - RAIL >= MIN_HALF && width - to >= MIN_HALF

private val Tab.icon: ImageVector get() = when (this) {
    Tab.WATCH -> Icons.Watch
    Tab.HEADPHONES -> Icons.Headphones
    Tab.DEVICE -> Icons.Laptop
    Tab.CONFIG -> Icons.Tune
}

@Composable
fun BridgeScreen(state: Bridge, on: BridgeActions, tab: Tab, onTab: (Tab) -> Unit, fold: Fold? = null) {
    val scheme = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalContentColor provides scheme.onSurface) {
        BoxWithConstraints(Modifier.fillMaxSize().background(scheme.surface)) {
            // How far each half of each tab is scrolled, in pixels. It outlives folding, which swaps the layout.
            val places = rememberSaveable { IntArray(Tab.entries.size * 2) }
            val layout = layoutFor(maxWidth, maxHeight, fold)
            val width = maxWidth
            val height = maxHeight
            if (layout == Layout.ONE) Column(Modifier.fillMaxSize()) {
                Pages(tab, Modifier.weight(1f)) { shown ->
                    OneColumn(places, shown.ordinal * 2, { First(shown, state, on) }, { Second(shown, state, on) })
                }
                ShortNavigationBar {
                    for (t in Tab.entries) ShortNavigationBarItem(
                        selected = t == tab, onClick = { onTab(t) }, icon = { Icon(t.icon, null) }, label = { Label(t) },
                    )
                }
            } else Row(Modifier.fillMaxSize()) {
                WideNavigationRail(Modifier.width(RAIL), arrangement = Arrangement.Center) {
                    for (t in Tab.entries) WideNavigationRailItem(
                        selected = t == tab, onClick = { onTab(t) }, icon = { Icon(t.icon, null) }, label = { Label(t) }, railExpanded = false,
                    )
                }
                Pages(tab, Modifier.weight(1f)) { shown -> Halves(layout, width, height, fold, places, shown.ordinal * 2, { First(shown, state, on) }, { Second(shown, state, on) }) }
            }
        }
    }
}

private val RAIL = 96.dp

/** One line, also with large text: four names side by side can't grow without limit. */
@Composable
private fun Label(tab: Tab) {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale.coerceAtMost(1.15f))) { Text(tab.label, maxLines = 1, softWrap = false) }
}

/** The two halves of a page, with the fold in the gap between them. Each scrolls by itself. */
@Composable
private fun Halves(layout: Layout, width: Dp, height: Dp, fold: Fold?, places: IntArray, at: Int, first: @Composable () -> Unit, second: @Composable () -> Unit) {
    if (layout == Layout.STACK && fold != null) Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(fold.from.coerceIn(0.dp, height))) {
            Scroll(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End), rememberKept(places, at), centred = true) { first() }
        }
        Box(Modifier.weight(1f).padding(top = (fold.to - fold.from).coerceIn(0.dp, height))) {
            Scroll(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.End), rememberKept(places, at + 1)) { second() }
        }
    } else {
        // Without a fold, as in a wide split screen, the halves are equally wide.
        val rest = width - RAIL
        val upright = fold?.takeIf { it.splits(width) }
        val left = if (upright != null) upright.from - RAIL else rest / 2
        val gap = if (upright != null) upright.to - upright.from else 0.dp
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(left).fillMaxHeight()) {
                Scroll(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical), rememberKept(places, at), centred = true) { first() }
            }
            Box(Modifier.weight(1f).padding(start = gap).fillMaxHeight()) {
                Scroll(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End), rememberKept(places, at + 1)) { second() }
            }
        }
    }
}

/**
 * False when the page only jumped up to its own end, as it does when a fold makes it shorter. Kept places stay as they
 * were then, so unfolding brings them back. Nobody scrolls up and ends at the end.
 */
fun movedByHand(from: Int, to: Int, end: Int) = to != from && !(to < from && to == end)

/** Where this half was scrolled to, kept in [places]. */
@Composable
private fun rememberKept(places: IntArray, at: Int): ScrollState {
    val scroll = rememberScrollState(places[at])
    LaunchedEffect(scroll) {
        var last = places[at]
        snapshotFlow { scroll.value }.collect {
            if (movedByHand(last, it, scroll.maxValue)) places[at] = it
            last = it
        }
    }
    return scroll
}

/** Both halves in one column. Its place counts as one in the first half, and past that as one in the second. */
@Composable
private fun OneColumn(places: IntArray, at: Int, first: @Composable () -> Unit, second: @Composable () -> Unit) {
    val scroll = rememberScrollState(places[at])
    var above by remember { mutableIntStateOf(0) }
    LaunchedEffect(scroll) {
        val height = snapshotFlow { above }.first { it > 0 }
        if (places[at + 1] > 0) scroll.scrollTo(height + places[at + 1])
        // Folding alone changes neither place, and scrolling in the second half leaves the first one's.
        var last = scroll.value
        snapshotFlow { scroll.value }.collect {
            if (movedByHand(last, it, scroll.maxValue)) {
                if (it <= above) places[at] = it
                places[at + 1] = (it - above).coerceAtLeast(0)
            }
            last = it
        }
    }
    Scroll(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal), scroll) {
        Column(Modifier.onSizeChanged { above = it.height }, Arrangement.spacedBy(16.dp)) { first() }
        second()
    }
}

@Composable
private fun Scroll(insets: WindowInsets, scroll: ScrollState, centred: Boolean = false, content: @Composable () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    // The space for the system bars scrolls with the page, so the page runs on behind them. At the top it fades out before the clock.
    val space = insets.asPaddingValues()
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).heightIn(min = maxHeight).padding(space).padding(16.dp),
        if (centred) Arrangement.spacedBy(16.dp, Alignment.CenterVertically) else Arrangement.spacedBy(16.dp),
        Alignment.CenterHorizontally,
    ) { Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), Arrangement.spacedBy(16.dp)) { content() } }
    val bar = space.calculateTopPadding()
    if (bar > 0.dp) {
        val surface = MaterialTheme.colorScheme.surface
        val fade = 16.dp
        Box(Modifier.fillMaxWidth().height(bar + fade).background(Brush.verticalGradient(bar / (bar + fade) to surface, 1f to surface.copy(alpha = 0f))))
    }
}

@Composable
private fun Pages(tab: Tab, modifier: Modifier, page: @Composable (Tab) -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        tab, modifier.fillMaxSize(),
        { (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), .95f)) togetherWith fadeOut(tween(80)) },
        label = "tab",
    ) { shown -> page(shown) }
}
