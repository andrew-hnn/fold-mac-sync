package io.github.andrewhnn.agent.page

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

const val TOO_LARGE = "The picture is too large, so Gemini didn’t see it."
const val UNREADABLE = "I couldn’t prepare the picture, so Gemini didn’t see it."

/** Null for a picture that shows nothing. */
fun Bitmap.useful(): Bitmap? {
    val source = if (config == Bitmap.Config.HARDWARE) copy(Bitmap.Config.ARGB_8888, false) ?: return null else this
    return takeUnless { blank(width, height) { y, line -> source.getPixels(line, 0, width, 0, y, width, 1) } }
}

/** A detailed photo can need more than sixteen parts. Try the whole picture a little smaller. */
fun Bitmap.parts(): List<ByteArray> = runCatching { cut() }.getOrElse { error(UNREADABLE) } ?: error(TOO_LARGE)

private fun Bitmap.cut(): List<ByteArray>? {
    val source = if (config == Bitmap.Config.HARDWARE) checkNotNull(copy(Bitmap.Config.ARGB_8888, false)) else this
    var scale = minOf(1.0, 1024.0 / minOf(width, height), 2400.0 / maxOf(width, height))
    repeat(6) {
        val image = Bitmap.createScaledBitmap(source, (width * scale).roundToInt().coerceAtLeast(1),
            (height * scale).roundToInt().coerceAtLeast(1), true)
        var last = -1
        var crop = image
        strips(image.height) { top, rows, quality ->
            if (last != top || crop.height != rows) {
                crop = Bitmap.createBitmap(image, 0, top, image.width, rows)
                last = top
            }
            val out = ByteArrayOutputStream()
            check(crop.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out))
            out.toByteArray()
        }?.let { return it }
        scale *= 0.75
    }
    return null
}
