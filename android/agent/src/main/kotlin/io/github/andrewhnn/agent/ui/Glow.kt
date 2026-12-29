package io.github.andrewhnn.agent.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Where the gradients of a page lie. [at] is their middle and [tall] how far they reach, in parts of the page's height, and [rest] how strong they are while nothing happens. */
enum class Glow(internal val at: Float, internal val tall: Float, internal val rest: Float) {
    START(.74f, .53f, 1f), LIST(.94f, .42f, .8f), CHAT(.14f, .42f, .7f), PAGE(.06f, .40f, .65f), CARD(.85f, .42f, .9f)
}

/**
 * Soft gradients in the phone's colours behind a page. They sway while something is [moving], and otherwise nothing is drawn again. They are plain
 * gradients and not a blurred picture, which would cost more battery with every frame.
 */
@Composable
fun Modifier.glow(where: Glow, moving: Boolean = false): Modifier {
    val look = LocalLook.current
    val awake = animateFloatAsState(if (moving) 1f else 0f, tween(700))
    val sways by remember { derivedStateOf { awake.value > 0f } }
    val turn = if (moving || sways) round(5_200) else null
    return drawBehind {
        // A surface that grows with its text keeps its gradients in their place, at the bottom.
        val high = if (where == Glow.CARD) (if ('n' in TRY) minOf(800.dp.toPx(), size.height) else 800.dp.toPx()) else size.height
        val swing = awake.value * sin(2 * PI * (turn?.value ?: 0f)).toFloat()
        val strong = (where.rest + (1 - where.rest) * awake.value) * if (look.dark) .8f else 1f
        val grown = 1 + .1f * abs(swing)
        fun soft(color: Color, x: Float, y: Float, wide: Float, tall: Float) = soft(color, strong, Offset(size.width * (x + .06f * swing), size.height - high * (1 - y)), size.width * wide * grown, high * tall * grown)
        soft(look.glow[2], .5f, where.at - .02f, .77f, where.tall * 1.1f)
        soft(look.glow[1], .91f, where.at - .04f, .65f, where.tall)
        soft(look.glow[0], .12f, where.at, .68f, where.tall)
    }
}

/** An oval that fades out to its edge. */
private fun DrawScope.soft(color: Color, strong: Float, middle: Offset, wide: Float, tall: Float) = withTransform({ translate(middle.x, middle.y); scale(wide / UNIT, tall / UNIT, Offset.Zero) }) {
    fun part(alpha: Float) = color.copy(alpha = alpha * strong)
    drawCircle(Brush.radialGradient(0f to part(1f), .35f to part(.72f), .68f to part(.28f), 1f to part(0f), center = Offset.Zero, radius = UNIT), UNIT, Offset.Zero)
}
private const val UNIT = 100f

/** A page that scrolls, and fades out at its upper and lower edge instead of being cut off there. */
@Composable
fun Modifier.scrolls() = fading().verticalScroll(rememberScrollState())

/** Leave [EDGE] free above and below what is in it, so that nothing is pale while it can't scroll further. */
fun Modifier.fading() = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val edge = (EDGE.toPx() / size.height).coerceAtMost(.5f)
    drawRect(Brush.verticalGradient(0f to Color.Transparent, edge to Color.Black, 1 - edge to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
}
val EDGE = 16.dp

/** Android's wavy line, as in its media player. It flows on while it is on the screen, and its waves get higher with [level], from 0 to 1. */
@Composable
fun Squiggle(modifier: Modifier = Modifier, level: Float = 0f) {
    val high by animateFloatAsState(level.coerceIn(0f, 1f), MaterialTheme.motionScheme.fastEffectsSpec())
    val flow by round(1_100)
    val color = LocalLook.current.main
    val line = remember { Path() }
    Canvas(modifier.height(32.dp)) {
        val thick = 4.dp.toPx()
        val wave = WAVE.toPx()
        val up = 3.dp.toPx() + high.coerceIn(0f, 1f) * 9.dp.toPx()
        line.rewind()
        var x = thick / 2
        while (x <= size.width - thick / 2) {
            val y = center.y + up * sin(2 * PI * (x / wave - flow)).toFloat()
            if (line.isEmpty) line.moveTo(x, y) else line.lineTo(x, y)
            x += 2f
        }
        drawPath(line, color, style = Stroke(thick, cap = StrokeCap.Round))
    }
}
private val WAVE = 36.dp
