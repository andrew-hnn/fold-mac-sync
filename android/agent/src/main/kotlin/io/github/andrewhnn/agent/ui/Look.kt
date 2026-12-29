package io.github.andrewhnn.agent.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Agent's colours. A [card] on the [ground] means Agent has something to show. The solid [turn] card means that the user has to
 * act, and nothing else uses it. The [glow] behind the pages is soft gradients in the same colours.
 */
class Look(
    val ink: Color, val soft: Color, val card: Color, val ground: Color, val pane: Color, val line: Color,
    val main: Color, val onMain: Color, val tone: Color, val onTone: Color,
    val turn: Color, val onTurn: Color, val turnSoft: Color, val turnRow: Color, val bad: Color,
    /** The three colours that every gradient is made of, and the text on them. */
    val glow: List<Color>, val onGlow: Color,
    /** A [card] that lets the [glow] behind it through. */
    val glass: Color,
    val dark: Boolean,
) {
    val send get() = Brush.linearGradient(listOf(main, turn))
    val said get() = Brush.linearGradient(listOf(glow[2], glow[1].copy(alpha = .6f).compositeOver(glow[2])))
    val panel get() = Brush.linearGradient(listOf(glow[0], glow[2], glow[1]))
}

/** Android makes [c] from the user's wallpaper, so every colour here follows it, in light and in dark. */
fun look(c: ColorScheme): Look {
    val dark = c.surface.luminance() < .5f
    return Look(
        ink = c.onSurface, soft = c.onSurfaceVariant, card = c.surfaceBright, ground = c.surfaceContainer, pane = c.surfaceContainerHigh, line = c.outlineVariant,
        main = c.primary, onMain = c.onPrimary, tone = c.secondaryContainer, onTone = c.onSecondaryContainer,
        turn = c.tertiary, onTurn = c.onTertiary, turnSoft = c.onTertiary.copy(alpha = .6f), turnRow = c.onTertiary.copy(alpha = .14f).compositeOver(c.tertiary), bad = c.error,
        // In light the paler tones and in dark the deeper ones, so that text stays easy to read on them.
        glow = listOf(c.inversePrimary, if (dark) lerp(c.tertiaryContainer, c.tertiary, .15f) else lerp(c.tertiaryContainer, c.tertiary, .12f), c.primaryContainer), onGlow = c.onPrimaryContainer,
        glass = c.surfaceBright.copy(alpha = if (dark) .82f else .74f), dark = dark,
    )
}

val LocalLook = staticCompositionLocalOf { look(lightColorScheme()) }

/** Text sizes. The weight is part of each, so screens only choose a colour. */
object Type {
    /** The name of a page, between its buttons. */
    val page = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val greeting = TextStyle(fontSize = 28.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.3).sp)
    /** What the user asked for. */
    val said = TextStyle(fontSize = 20.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium)
    val heading = TextStyle(fontSize = 17.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold)
    /** A short answer, or how a longer one begins. */
    val lead = TextStyle(fontSize = 16.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium)
    val strong = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 14.sp, lineHeight = 22.sp)
    /** The lines the user writes about themselves. */
    val about = TextStyle(fontSize = 14.sp, lineHeight = 25.sp)
    val small = TextStyle(fontSize = 12.sp, lineHeight = 18.sp)
}

/** Material 3 Expressive. [font] and [scheme] come from the caller, because they are Android's and these screens are also drawn off the phone. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AgentTheme(font: FontFamily, scheme: ColorScheme, content: @Composable () -> Unit) {
    val look = remember(scheme) { look(scheme) }
    MaterialExpressiveTheme(scheme, MotionScheme.expressive(), typography = remember(font) { Typography(font) }) {
        CompositionLocalProvider(
            LocalLook provides look,
            LocalContentColor provides look.ink,
            LocalTextStyle provides Type.body.copy(fontFamily = font),
            content = content,
        )
    }
}
