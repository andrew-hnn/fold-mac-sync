package io.github.andrewhnn.agent.voice

import io.github.andrewhnn.agent.ui.Block
import io.github.andrewhnn.agent.ui.Markdown

/** What the voice says of one answer, sentence by sentence, while the answer still grows. */
class Script {
    private val said = mutableListOf<String>()

    /** The sentences of [text] that are new and complete. The last one may still grow until the answer is [done]. */
    fun more(text: String, done: Boolean): List<String> {
        val all = sentences(text).let { if (done) it else it.dropLast(1) }
        var same = 0
        while (same < all.size && same < said.size && all[same] == said[same]) same++
        // Gemini can replace what it wrote before a search. What of it was said already isn't said again.
        val heard = said.drop(same).toMutableList()
        val new = all.drop(same).filter { !heard.remove(it) }
        if (all.size > same) { said.clear(); said += all }
        return new
    }

    companion object {
        /** [text] as it is read aloud: without its Markdown, code, addresses and emoji. */
        fun sentences(text: String): List<String> = Markdown.blocks(text).filter { it.kind != Block.Kind.CODE }.flatMap { b ->
            // The number of a step is said, a bullet isn't.
            val whole = if (b.mark.firstOrNull()?.isDigit() == true) "${b.mark.dropLast(1)}, ${b.text.text}" else b.text.text
            whole.lines().flatMap(::split)
        }.map(::clean).filter { s -> s.any { it.isLetterOrDigit() } }

        private fun split(line: String): List<String> {
            val parts = mutableListOf<String>()
            var from = 0
            for (m in END.findAll(line)) {
                val before = line.substring(from, m.range.first).substringAfterLast(' ')
                // "TP. Hồ Chí Minh", "Mr. Tan" and "9 a.m. tomorrow" go on.
                if (m.value.startsWith('.') && SHORT.matches(before)) continue
                parts += line.substring(from, m.range.last + 1)
                from = m.range.last + 1
            }
            if (from < line.length) parts += line.substring(from)
            return parts.flatMap(::shorten)
        }

        /** A long sentence is cut at a comma, so that its first part is heard sooner. */
        private fun shorten(s: String): List<String> {
            if (s.length <= LONG) return listOf(s)
            val at = PAUSE.findAll(s.substring(0, LONG)).lastOrNull { it.range.first > LONG / 4 }?.range?.last ?: s.lastIndexOf(' ', LONG)
            return if (at <= 0) listOf(s) else listOf(s.substring(0, at + 1)) + shorten(s.substring(at + 1))
        }

        private fun clean(s: String) = s.replace("**", "").replace("`", "").replace(ADDRESS, " ").replace(" · ", ", ").replace(PICTURE, " ").replace(EMPTY, " ").replace(Regex("\\s+"), " ").trim()

        private const val LONG = 200
        private val END = Regex("[.!?…]+[\"”’)]*\\s+")
        private val SHORT = Regex("\\(?(?:\\p{Lu}\\p{L}?|Mrs|Prof|vs|(?:\\p{L}\\.)+\\p{L})")
        private val PAUSE = Regex("[,;:]\\s")
        private val ADDRESS = Regex("https?://\\S+")
        private val EMPTY = Regex("\\(\\s*\\)|\\[\\s*]")
        /** Emoji and arrows, but not the sign of a degree. */
        private val PICTURE = Regex("[\\p{So}\\p{Cs}\\uFE0F\\u200D←-⇿&&[^°]]")
    }
}
