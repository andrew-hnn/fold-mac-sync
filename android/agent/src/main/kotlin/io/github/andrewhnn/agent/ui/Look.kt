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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Agent's colours. A [card] on the [ground] means Agent has something to show. The solid [turn] card means that the user has to
 * act, and nothing else uses it.
 */
class Look(
    val ink: Color, val soft: Color, val card: Color, val ground: Color, val pane: Color, val line: Color,
    val main: Color, val onMain: Color, val tone: Color, val onTone: Color,
    val turn: Color, val onTurn: Color, val turnSoft: Color, val turnRow: Color, val bad: Color,
)

/** Android makes [c] from the user's wallpaper, so every colour here follows it, in light and in dark. */
fun look(c: ColorScheme) = Look(
    ink = c.onSurface, soft = c.onSurfaceVariant, card = c.surfaceBright, ground = c.surfaceContainer, pane = c.surfaceContainerHigh, line = c.outlineVariant,
    main = c.primary, onMain = c.onPrimary, tone = c.secondaryContainer, onTone = c.onSecondaryContainer,
    turn = c.tertiary, onTurn = c.onTertiary, turnSoft = c.onTertiary.copy(alpha = .6f), turnRow = c.onTertiary.copy(alpha = .14f).compositeOver(c.tertiary), bad = c.error,
)

val LocalLook = staticCompositionLocalOf { look(lightColorScheme()) }

/** Text sizes. The weight is part of each, so screens only choose a colour. */
object Type {
    val page = TextStyle(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp)
    /** What the user asked for. */
    val said = TextStyle(fontSize = 24.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    val heading = TextStyle(fontSize = 22.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp)
    val strong = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp)
    /** The lines the user writes about themselves. */
    val about = TextStyle(fontSize = 16.sp, lineHeight = 26.sp)
    val small = TextStyle(fontSize = 13.sp, lineHeight = 19.sp)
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
