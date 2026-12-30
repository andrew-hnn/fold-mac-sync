package io.github.andrewhnn.agent.page

/** Keep the successful encodings. Never return just the top of the screen. */
fun strips(height: Int, encode: (top: Int, rows: Int, quality: Int) -> ByteArray): List<ByteArray>? {
    require(height > 0)
    val parts = mutableListOf<ByteArray>()
    var top = 0
    var rows = (height + 7) / 8
    while (top < height) {
        if (parts.size == 16) return null
        rows = minOf(rows, height - top)
        val part = (80 downTo 32 step 16).firstNotNullOfOrNull { quality ->
            encode(top, rows, quality).takeIf { it.size in 1..9000 }
        }
        if (part == null) {
            if (rows == 1) return null
            rows = (rows + 1) / 2
        } else {
            parts += part
            top += rows
            rows = minOf(rows * 2, (height + 7) / 8)
        }
    }
    return parts
}
