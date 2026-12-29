@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.andrewhnn.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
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

/** How far the user has pulled something away with the back gesture, see `backGesture`. */
class Pull {
    /** 0 where it belongs, 1 when the finger is as far as it goes. */
    var at by mutableFloatStateOf(0f)
    /** From when the finger comes down until it has let go, or everything is back in its place. */
    var held by mutableStateOf(false)
        private set
    var fromLeft by mutableStateOf(true)
        private set
    /** Whether the page that leaves now does so because of a gesture. */
    internal var turning by mutableStateOf(false)

    fun follow(at: Float, fromLeft: Boolean) { this.at = at; this.fromLeft = fromLeft; held = true }
    fun let() { held = false }
}

/**
 * The pages. One that lies [deeper] comes in from the right, and going back it leaves the same way. While the user [pull]s the page away,
 * it shrinks and [under] shows behind it, which is the page that going back leads to.
 */
@Composable
fun <T> Turning(page: T, deeper: (from: T, to: T) -> Boolean, modifier: Modifier = Modifier, pull: Pull = remember { Pull() }, under: T = page, content: @Composable BoxScope.(T) -> Unit) {
    val motion = MaterialTheme.motionScheme
    val state = remember { SeekableTransitionState(page) }
    LaunchedEffect(page, pull.held) {
        when {
            pull.held -> if (under != page) {
                pull.turning = true
                snapshotFlow { pull.at }.collect { state.seekTo(it.coerceIn(0f, 1f) * PULLED, under) }
            }
            // The finger let go without going back, and the page is in its place again.
            pull.turning && state.targetState != page && state.currentState == page -> { state.snapTo(page); pull.turning = false }
            else -> {
                if (state.targetState != page) pull.turning = false
                state.animateTo(page)
                pull.turning = false
            }
        }
    }
    rememberTransition(state, "page").AnimatedContent(modifier, {
        val way = if (deeper(initialState, targetState)) 1 else -1
        if (pull.turning) ContentTransform(EnterTransition.None, ExitTransition.KeepUntilTransitionsFinished, targetContentZIndex = -1f, sizeTransform = null)
        else (slideInHorizontally(motion.defaultSpatialSpec()) { way * it / 6 } + COMING) togetherWith
            (slideOutHorizontally(motion.defaultSpatialSpec()) { -way * it / 6 } + GOING) using null
    }) {
        val stays = transition.targetState == EnterExitState.Visible
        // How far a page is away, for the one on top. The finger leads the first part, and the rest runs by itself.
        val away = if (pull.turning) transition.animateFloat({ tween(350, easing = LinearEasing) }, "pull") { if (it == EnterExitState.PostExit) 1f else 0f } else NOWHERE
        val look = LocalLook.current
        Box(Modifier.fillMaxSize().then(if (pull.turning && !stays) Modifier.pulled(away, pull.fromLeft).border(1.dp, look.line, PAGE).background(look.ground) else Modifier).touchable(stays)) { content(it) }
    }
}
private val NOWHERE = mutableFloatStateOf(0f)
private val PAGE = RoundedCornerShape(32.dp)
/** The part of the way that the finger can pull a page. */
private const val PULLED = .5f

/** The page that the user pulls away: it shrinks beside the finger, and once let go it slides on and fades. */
private fun Modifier.pulled(away: State<Float>, fromLeft: Boolean) = graphicsLayer {
    val hand = 1 - (1 - (away.value / PULLED).coerceAtMost(1f)).let { it * it }
    val alone = ((away.value - PULLED) / (1 - PULLED)).coerceIn(0f, 1f)
    scaleX = 1 - .1f * hand - .05f * alone
    scaleY = scaleX
    translationX = (if (fromLeft) 1 else -1) * (hand * (size.width * .05f - 8.dp.toPx()) + alone * size.width * .12f)
    // Gone in the first half, so that two texts lie over each other only for a moment.
    alpha = (1 - 2 * alone).coerceAtLeast(0f)
    shape = PAGE
    clip = true
}

/** How long a card of [Rising] takes to leave. */
const val LEAVE_MS = 220L

/** Whether what lies behind a [Melting] surface is blurred. Android's battery saver turns that off, and the rest gets a little darker instead. */
val LocalBlurred = staticCompositionLocalOf { true }

/** Something that rises over what is on the screen, and sinks when it is [leaving]. A tap beside it calls [onOutside]. A [pull] shrinks it. */
@Composable
fun Rising(leaving: Boolean, onOutside: () -> Unit, pull: Pull? = null, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    val dimmed = remember { MutableTransitionState(false) }
    val up = remember { MutableTransitionState(false) }
    dimmed.targetState = !leaving
    up.targetState = !leaving
    Box(Modifier.fillMaxSize().touchable(!leaving)) {
        if (!LocalBlurred.current) AnimatedVisibility(dimmed, enter = fadeIn(motion.defaultEffectsSpec()), exit = fadeOut(tween(LEAVE_MS.toInt()))) { Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = .24f - .08f * (pull?.at ?: 0f)) }) }
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = onOutside))
        AnimatedVisibility(
            up, Modifier.align(Alignment.BottomCenter),
            slideInVertically(motion.defaultSpatialSpec()) { it / 2 } + fadeIn(motion.defaultEffectsSpec()),
            slideOutVertically(tween(LEAVE_MS.toInt())) { it / 3 } + fadeOut(tween(LEAVE_MS.toInt())),
        ) {
            Box(if (pull == null) Modifier else Modifier.graphicsLayer {
                translationY = .12f * size.height * pull.at
                alpha = 1 - .3f * pull.at
            }) { content() }
        }
    }
}

/**
 * The surface behind what Agent says over another app. It has no edges: it is solid at the bottom of the screen and fades to nothing [fade] above
 * [content], which so always stands where it is solid enough to read. With little room, as over the keyboard, only the part that fades gets smaller.
 * Its gradients sway while something is [moving].
 */
@Composable
fun Melting(moving: Boolean, fade: Dp = 150.dp, content: @Composable () -> Unit) {
    val look = LocalLook.current
    var above by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxWidth(), Alignment.BottomCenter) {
        val ground = Modifier.matchParentSize()
        fun Modifier.masked() = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            val solid = above + 24.dp.toPx()
            val brush = if ('4' in TRY) Brush.verticalGradient(0f to Color.Transparent, .3f to Color.Black.copy(alpha = .34f), .6f to Color.Black.copy(alpha = .85f), 1f to Color.Black, endY = solid)
                else Brush.verticalGradient(0f to Color.Transparent, .1f to Color.Black.copy(alpha = .06f), .3f to Color.Black.copy(alpha = .34f), .5f to Color.Black.copy(alpha = .7f), .68f to Color.Black.copy(alpha = .92f), 1f to Color.Black, endY = solid)
            drawRect(brush, blendMode = BlendMode.DstIn)
        }
        if ('n' in TRY) Box(ground.drawBehind {
            fun part(alpha: Float) = look.ground.copy(alpha = alpha)
            drawRect(Brush.verticalGradient(0f to part(0f), .3f to part(.34f), .6f to part(.85f), 1f to part(1f), endY = above + 24.dp.toPx()))
        }.glow(Glow.CARD, moving))
        else {
            val back = (if ('m' in TRY) ground else ground.masked()).background(look.ground)
            Box(if ('g' in TRY) back else back.glow(Glow.CARD, moving))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(1f, fill = false).height(fade).onSizeChanged { above = it.height })
            content()
        }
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

var TRY = ""
