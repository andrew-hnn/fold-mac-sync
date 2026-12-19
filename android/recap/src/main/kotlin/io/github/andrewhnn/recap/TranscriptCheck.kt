package io.github.andrewhnn.recap

import io.github.andrewhnn.models.speech.Segment
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream

internal object TranscriptCheck {
    private const val MAX_RATIO = 2.4
    private val silence = Regex(
        """(?:(?:thanks|thank you) for watching|cảm ơn các bạn đã theo dõi|subtitles by [^.!?\n]+|hãy subscribe cho kênh[^.!?\n]*)[\p{P}\s]*""",
        RegexOption.IGNORE_CASE
    )

    fun verdict(text: String, segments: List<Segment> = emptyList()): String? {
        if (text.isBlank()) return "empty"
        if (segments.count { it.lang == "suspect" } * 2 > segments.size) return "suspect majority"
        if (text.trim().lines().all { it.isBlank() || silence.matches(it.trim()) }) return "silence phrase"
        val bytes = text.toByteArray()
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { it.write(bytes) }
        return if (bytes.size.toDouble() / compressed.size() > MAX_RATIO) "compression" else null
    }
}
