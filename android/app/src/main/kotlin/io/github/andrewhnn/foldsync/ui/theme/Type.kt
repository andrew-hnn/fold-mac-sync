package io.github.andrewhnn.foldsync.ui.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/**
 * Material 3's type scale in the phone's fonts: [headline] for the large roles, [body] for the rest, as Android itself does.
 * Titles are a little heavier than the defaults, so that card headers carry more weight.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun typography(body: FontFamily, headline: FontFamily): Typography {
    val base = Typography(body)
    return base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = headline),
        displayMedium = base.displayMedium.copy(fontFamily = headline),
        displaySmall = base.displaySmall.copy(fontFamily = headline),
        headlineLarge = base.headlineLarge.copy(fontFamily = headline),
        headlineMedium = base.headlineMedium.copy(fontFamily = headline),
        headlineSmall = base.headlineSmall.copy(fontFamily = headline, fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontFamily = headline, fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        headlineLargeEmphasized = base.headlineLargeEmphasized.copy(fontFamily = headline),
        headlineMediumEmphasized = base.headlineMediumEmphasized.copy(fontFamily = headline),
        headlineSmallEmphasized = base.headlineSmallEmphasized.copy(fontFamily = headline),
        titleLargeEmphasized = base.titleLargeEmphasized.copy(fontFamily = headline),
    )
}
