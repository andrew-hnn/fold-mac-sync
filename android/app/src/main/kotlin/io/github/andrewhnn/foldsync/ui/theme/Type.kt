package io.github.andrewhnn.foldsync.ui.theme

import android.annotation.SuppressLint
import android.content.res.Resources
import android.graphics.Typeface
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

/**
 * Material 3's type scale in the phone's own fonts and weights. Compose's default is the font called "sans-serif", and
 * that is Roboto also where the phone uses another one, as Google Sans on a Pixel.
 *
 * Android has a name for each Material text style, such as "variable-title-medium". Where the phone doesn't know it, the
 * style takes the font of Android's settings and dialogs, and after that Compose's default.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun phoneTypography(): Typography {
    val body = setting("config_bodyFontFamily")
    val headline = setting("config_headlineFontFamily") ?: body
    fun TextStyle.of(name: String, weight: Int, fallback: String?): TextStyle {
        val known = "variable-$name".takeIf(::isKnown) ?: fallback
        return copy(fontFamily = known?.let { family(it, weight) } ?: FontFamily.Default, fontWeight = FontWeight(weight))
    }
    fun TextStyle.large(name: String) = of(name, 400, headline)
    fun TextStyle.largeEmphasized(name: String) = of("$name-emphasized", 500, headline)
    fun TextStyle.body(name: String) = of(name, 400, body)
    fun TextStyle.bodyEmphasized(name: String) = of("$name-emphasized", 500, body)
    fun TextStyle.small(name: String) = of(name, 500, body)
    fun TextStyle.smallEmphasized(name: String) = of("$name-emphasized", 600, body)
    val base = Typography()
    return base.copy(
        displayLarge = base.displayLarge.large("display-large"),
        displayMedium = base.displayMedium.large("display-medium"),
        displaySmall = base.displaySmall.large("display-small"),
        headlineLarge = base.headlineLarge.large("headline-large"),
        headlineMedium = base.headlineMedium.large("headline-medium"),
        headlineSmall = base.headlineSmall.large("headline-small"),
        titleLarge = base.titleLarge.large("title-large"),
        titleMedium = base.titleMedium.small("title-medium"),
        titleSmall = base.titleSmall.small("title-small"),
        bodyLarge = base.bodyLarge.body("body-large"),
        bodyMedium = base.bodyMedium.body("body-medium"),
        bodySmall = base.bodySmall.body("body-small"),
        labelLarge = base.labelLarge.small("label-large"),
        labelMedium = base.labelMedium.small("label-medium"),
        labelSmall = base.labelSmall.small("label-small"),
        displayLargeEmphasized = base.displayLargeEmphasized.largeEmphasized("display-large"),
        displayMediumEmphasized = base.displayMediumEmphasized.largeEmphasized("display-medium"),
        displaySmallEmphasized = base.displaySmallEmphasized.largeEmphasized("display-small"),
        headlineLargeEmphasized = base.headlineLargeEmphasized.largeEmphasized("headline-large"),
        headlineMediumEmphasized = base.headlineMediumEmphasized.largeEmphasized("headline-medium"),
        headlineSmallEmphasized = base.headlineSmallEmphasized.largeEmphasized("headline-small"),
        titleLargeEmphasized = base.titleLargeEmphasized.largeEmphasized("title-large"),
        titleMediumEmphasized = base.titleMediumEmphasized.smallEmphasized("title-medium"),
        titleSmallEmphasized = base.titleSmallEmphasized.smallEmphasized("title-small"),
        bodyLargeEmphasized = base.bodyLargeEmphasized.bodyEmphasized("body-large"),
        bodyMediumEmphasized = base.bodyMediumEmphasized.bodyEmphasized("body-medium"),
        bodySmallEmphasized = base.bodySmallEmphasized.bodyEmphasized("body-small"),
        labelLargeEmphasized = base.labelLargeEmphasized.smallEmphasized("label-large"),
        labelMediumEmphasized = base.labelMediumEmphasized.smallEmphasized("label-medium"),
        labelSmallEmphasized = base.labelSmallEmphasized.smallEmphasized("label-small"),
    )
}

/**
 * The phone's font [name] in [weight] and the two bolder ones that Android's bold text setting asks for (it adds 300).
 * Without variation settings of our own, which could undo those of the font, such as its rounder letters.
 */
private fun family(name: String, weight: Int) = FontFamily(
    listOf(weight, weight + 300, 1000).map { Font(DeviceFontFamilyName(name), FontWeight(it), variationSettings = FontVariation.Settings()) },
)

/** The font that Android's [config] names. */
@SuppressLint("DiscouragedApi") // these have no public id
private fun setting(config: String): String? {
    val system = Resources.getSystem()
    val id = system.getIdentifier(config, "string", "android")
    return if (id == 0) null else system.getString(id).takeIf { it.isNotBlank() && isKnown(it) }
}

/** Android gives its default for a name that it doesn't know. */
private fun isKnown(name: String) = Typeface.create(name, Typeface.NORMAL) != Typeface.DEFAULT
