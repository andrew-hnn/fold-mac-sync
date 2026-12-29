package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import io.github.andrewhnn.agent.R

/** Round and wide, with every Vietnamese letter, so stacked accents stay clear in small text. SIL Open Font License 1.1. */
val Lexend = FontFamily(
    Font(R.font.lexend_regular, FontWeight.Normal),
    Font(R.font.lexend_medium, FontWeight.Medium),
    Font(R.font.lexend_semibold, FontWeight.SemiBold),
    Font(R.font.lexend_bold, FontWeight.Bold),
)

/** Agent's theme in the phone's own colours, which Android makes from the wallpaper or the palette that the user chose. */
@Composable
fun PhoneTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val dark = isSystemInDarkTheme()
    // Other colours come with a new configuration.
    val scheme = remember(ctx, dark, LocalConfiguration.current) { if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx) }
    AgentTheme(Lexend, scheme, content)
}
