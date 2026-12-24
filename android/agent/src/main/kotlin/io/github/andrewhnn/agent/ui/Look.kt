package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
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
    val main: Color, val onMain: Color, val mint: Color, val onMint: Color,
    val turn: Color, val onTurn: Color, val turnSoft: Color, val turnRow: Color, val bad: Color,
)

val LightLook = Look(
    ink = Color(0xFF10201B), soft = Color(0xFF43544E), card = Color(0xFFFFFFFF), ground = Color(0xFFE9EFEC), pane = Color(0xFFF4F8F6), line = Color(0xFFCBD7D2),
    main = Color(0xFF087A63), onMain = Color(0xFFFFFFFF), mint = Color(0xFFCDEBE1), onMint = Color(0xFF074438),
    turn = Color(0xFF063B31), onTurn = Color(0xFFFFFFFF), turnSoft = Color(0xFFB9DDD2), turnRow = Color(0xFF0E5042), bad = Color(0xFFA3341F),
)

val DarkLook = Look(
    ink = Color(0xFFE3EDE9), soft = Color(0xFFAFC0B9), card = Color(0xFF1C2622), ground = Color(0xFF0B110F), pane = Color(0xFF141C19), line = Color(0xFF3A4843),
    main = Color(0xFF7FD8C0), onMain = Color(0xFF00382C), mint = Color(0xFF14483B), onMint = Color(0xFFC8F2E5),
    turn = Color(0xFFA9E8D6), onTurn = Color(0xFF06231C), turnSoft = Color(0xFF1F4F42), turnRow = Color(0xFF8FD6C2), bad = Color(0xFFFFB4A3),
)

val LocalLook = staticCompositionLocalOf { LightLook }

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

/** [font] comes from the caller, because it is an Android resource and these screens are also drawn off the phone. */
@Composable
fun AgentTheme(font: FontFamily = FontFamily.Default, dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val look = if (dark) DarkLook else LightLook
    MaterialTheme(colorScheme = look.scheme(dark)) {
        CompositionLocalProvider(
            LocalLook provides look,
            LocalContentColor provides look.ink,
            LocalTextStyle provides Type.body.copy(fontFamily = font),
            content = content,
        )
    }
}

/** For Material's own parts, such as switches and text fields. */
private fun Look.scheme(dark: Boolean): ColorScheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = main, onPrimary = onMain, primaryContainer = mint, onPrimaryContainer = onMint,
    secondaryContainer = mint, onSecondaryContainer = onMint,
    background = ground, onBackground = ink, surface = ground, onSurface = ink, surfaceVariant = pane, onSurfaceVariant = soft,
    outline = soft, outlineVariant = line, error = bad,
)
