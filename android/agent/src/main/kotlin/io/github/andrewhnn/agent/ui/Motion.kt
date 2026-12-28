@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.andrewhnn.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/*
 * How things move. All of it uses the theme's springs, and Android's "Remove animations" turns it off. What runs without an end, such as
 * [Busy], is only on the screen while something is being done.
 */

/** Takes no taps while it is on its way out. A second tap on a button that has done its work would otherwise do it again. */
fun Modifier.touchable(on: Boolean) = if (on) this else pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
}

/** What leaves is nearly gone before the next thing shows, so two texts never lie over each other. */
private val GOING = fadeOut(tween(80))
private val COMING = fadeIn(tween(180, delayMillis = 60))

/** Shows [state], and moves over to the next one when its [key] changes. What leaves stays as it was. */
@Composable
fun <T> Swap(state: T, modifier: Modifier = Modifier, key: (T) -> Any? = { it }, align: Alignment = Alignment.TopStart, content: @Composable (T) -> Unit) {
    val motion = MaterialTheme.motionScheme
    val now = key(state)
    AnimatedContent(now, modifier, {
        (COMING + scaleIn(motion.defaultSpatialSpec(), .92f)) togetherWith GOING using
            SizeTransform(clip = false) { _, _ -> motion.defaultSpatialSpec() }
    }, align, "swap") { mine ->
        val held = remember { Held(state) }
        if (mine == now) held.state = state
        Box(Modifier.touchable(transition.targetState == EnterExitState.Visible), propagateMinConstraints = true) { content(held.state) }
    }
}
private class Held<T>(var state: T)

/** The pages. One that lies [deeper] comes in from the right, and going back it leaves the same way. */
@Composable
fun <T> Turning(page: T, deeper: (from: T, to: T) -> Boolean, modifier: Modifier = Modifier, content: @Composable BoxScope.(T) -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedContent(page, modifier, {
        val way = if (deeper(initialState, targetState)) 1 else -1
        (slideInHorizontally(motion.defaultSpatialSpec()) { way * it / 6 } + COMING) togetherWith
            (slideOutHorizontally(motion.defaultSpatialSpec()) { -way * it / 6 } + GOING) using null
    }, label = "page") { Box(Modifier.fillMaxSize().touchable(transition.targetState == EnterExitState.Visible)) { content(it) } }
}

/** How long a card of [Rising] takes to leave. */
const val LEAVE_MS = 220L

/** A card that rises over what is on the screen, and sinks when it is [leaving]. A tap beside it calls [onOutside]. */
@Composable
fun Rising(leaving: Boolean, onOutside: () -> Unit, dim: Boolean = true, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    val dimmed = remember { MutableTransitionState(false) }
    val up = remember { MutableTransitionState(false) }
    dimmed.targetState = !leaving
    up.targetState = !leaving
    Box(Modifier.fillMaxSize().touchable(!leaving)) {
        if (dim) AnimatedVisibility(dimmed, enter = fadeIn(motion.defaultEffectsSpec()), exit = fadeOut(tween(LEAVE_MS.toInt()))) { Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .32f))) }
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = onOutside))
        AnimatedVisibility(
            up, Modifier.align(Alignment.BottomCenter),
            slideInVertically(motion.defaultSpatialSpec()) { it / 2 } + scaleIn(motion.defaultSpatialSpec(), .86f) + fadeIn(motion.fastEffectsSpec()),
            slideOutVertically(tween(LEAVE_MS.toInt())) { it / 3 } + scaleOut(tween(LEAVE_MS.toInt()), .92f) + fadeOut(tween(LEAVE_MS.toInt())),
        ) { content() }
    }
}

/** Comes up into its place the first time, the [index]th of a list a little after the one before. */
@Composable
fun Modifier.appear(index: Int = 0): Modifier {
    val at = first(MaterialTheme.motionScheme.defaultSpatialSpec(), index.coerceAtMost(8) * 35L)
    return graphicsLayer { alpha = at.value.coerceIn(0f, 1f); translationY = (1 - at.value) * 28.dp.toPx() }
}

/** Grows into its place the first time, and never past it: a small window would cut it off. */
@Composable
fun Modifier.pop(): Modifier {
    val at = first(MaterialTheme.motionScheme.defaultEffectsSpec(), 0)
    return graphicsLayer { alpha = at.value.coerceIn(0f, 1f); scaleX = .7f + .3f * at.value; scaleY = scaleX }
}

@Composable
private fun first(spec: androidx.compose.animation.core.AnimationSpec<Float>, wait: Long): Animatable<Float, *> {
    var shown by rememberSaveable { mutableStateOf(false) }
    val at = remember { Animatable(if (shown) 1f else 0f) }
    LaunchedEffect(Unit) { if (!shown) { delay(wait); shown = true }; at.animateTo(1f, spec) }
    return at
}

/** Something is being thought about. */
@Composable
fun Busy(size: Dp = 32.dp, color: Color = LocalLook.current.main) = LoadingIndicator(Modifier.size(size), color)

/** The shape behind Agent's arrow. */
@Composable
fun cookie() = MaterialShapes.Cookie9Sided.toShape()

/** Goes from 0 to 1 in [ms], again and again. */
@Composable
fun round(ms: Int): State<Float> = rememberInfiniteTransition("round").animateFloat(0f, 1f, infiniteRepeatable(tween(ms, easing = LinearEasing)), "round")
