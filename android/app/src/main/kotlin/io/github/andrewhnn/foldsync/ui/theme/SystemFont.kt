package io.github.andrewhnn.foldsync.ui.theme

import android.annotation.SuppressLint
import android.content.res.Resources
import android.graphics.Typeface
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/**
 * The phone's own fonts. Compose's default is the font called "sans-serif", and that is plain Roboto also where the
 * phone's maker uses another one, as Google Sans on a Pixel. Android's settings and dialogs take theirs from these two
 * names, which a font chosen in the phone's settings changes as well.
 */
object SystemFont {
    fun body(): FontFamily = named("config_bodyFontFamily") ?: FontFamily.Default
    fun headline(): FontFamily = named("config_headlineFontFamily") ?: body()

    @SuppressLint("DiscouragedApi") // the names have no public id
    private fun named(config: String): FontFamily? {
        val system = Resources.getSystem()
        val id = system.getIdentifier(config, "string", "android")
        val name = if (id == 0) "" else system.getString(id)
        // Android gives its default for a name that it doesn't know.
        if (name.isBlank() || Typeface.create(name, Typeface.NORMAL) == Typeface.DEFAULT) return null
        // One entry for each weight, so each is the font's own and not a thickened regular one.
        return FontFamily((100..900 step 100).map { Font(DeviceFontFamilyName(name), FontWeight(it)) })
    }
}
