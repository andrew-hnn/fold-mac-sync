package io.github.andrewhnn.recap.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color

/** Material You colours (minSdk 31, so dynamic colour is always there). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RecapTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val dark = isSystemInDarkTheme()
    val dynamic = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    // Keep the system's surfaces while giving Recap's expressive controls and
    // cards accents that remain visible with muted wallpaper palettes.
    val colors = if (dark) dynamic.copy(
        primary = Color(0xFFC8BFFF), onPrimary = Color(0xFF24136D),
        primaryContainer = Color(0xFF443692), onPrimaryContainer = Color(0xFFF2EDFF),
        secondary = Color(0xFFFFB1D0), onSecondary = Color(0xFF641039),
        secondaryContainer = Color(0xFF70234B), onSecondaryContainer = Color(0xFFFFE5F0),
        tertiary = Color(0xFF8FE8D7), onTertiary = Color(0xFF004E43),
        tertiaryContainer = Color(0xFF125C51), onTertiaryContainer = Color(0xFFD6FFF5),
    ) else dynamic.copy(
        primary = Color(0xFF5541C7), onPrimary = Color.White,
        primaryContainer = Color(0xFFDAD3FF), onPrimaryContainer = Color(0xFF251168),
        secondary = Color(0xFFA91D61), onSecondary = Color.White,
        secondaryContainer = Color(0xFFFFD6E8), onSecondaryContainer = Color(0xFF5B0C34),
        tertiary = Color(0xFF006E60), onTertiary = Color.White,
        tertiaryContainer = Color(0xFFA8EFE0), onTertiaryContainer = Color(0xFF004A3E),
    )
    MaterialExpressiveTheme(
        motionScheme = MotionScheme.expressive(),
        colorScheme = colors,
        content = content,
    )
}
