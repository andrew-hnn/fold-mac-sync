package io.github.andrewhnn.agent.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/** One paragraph, heading, list line or piece of code of an answer. [mark] stands in front of a list line, [level] deep. */
data class Block(val text: AnnotatedString, val kind: Kind = Kind.TEXT, val mark: String = "", val level: Int = 0) {
    enum class Kind { TEXT, HEADING, ITEM, CODE }
}

/** The Markdown that Gemini writes, as far as an answer in a chat needs it. What isn't known stays as it was written. */
object Markdown {
    /** An address in the answer, with the words it stands behind. */
    data class Link(val name: String, val address: String)

    fun blocks(text: String): List<Block> = buildList {
        val lines = text.lines()
        val open = mutableListOf<String>()
        fun close() { if (open.isNotEmpty()) add(Block(inline(open.joinToString("\n")))); open.clear() }
        var i = 0
        while (i < lines.size) {
            val line = lines[i++]
            if (line.trimStart().startsWith("```")) {
                close()
                val code = mutableListOf<String>()
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) code += lines[i++]
                i++
                if (code.isNotEmpty()) add(Block(AnnotatedString(code.joinToString("\n")), Block.Kind.CODE))
                continue
            }
            val item = ITEM.matchEntire(line)
            val heading = HEADING.matchEntire(line)
            when {
                line.isBlank() || RULE.matches(line) -> close()
                heading != null -> { close(); add(Block(inline(heading.groupValues[1].trim()), Block.Kind.HEADING)) }
                item != null -> {
                    close()
                    val (space, mark, said) = item.destructured
                    add(Block(inline(said), Block.Kind.ITEM, if (mark[0].isDigit()) mark else "•", (space.replace("\t", "    ").length / 2).coerceAtMost(3)))
                }
                // A table is too wide for a phone, so each row becomes a line of its own.
                line.trim().let { it.startsWith("|") && it.endsWith("|") && it.length > 1 } -> {
                    close()
                    if (!BAR.matches(line)) add(Block(inline(line.trim().trim('|').split('|').joinToString(" · ") { it.trim() })))
                }
                else -> open += line.trim()
            }
        }
        close()
    }

    /** The same without any style, for a list or a notification. */
    fun plain(text: String): String = blocks(text).joinToString("\n") { if (it.mark.isEmpty()) it.text.text else "${it.mark} ${it.text.text}" }

    /** The web pages an answer names, each once. */
    fun links(text: String): List<Link> {
        val named = LINK.findAll(text).map { Link(it.groupValues[1], it.groupValues[2]) }
        val bare = BARE.findAll(LINK.replace(text, " ")).map { Link("", it.value) }
        return (named + bare).distinctBy { it.address }.toList()
    }

    private fun inline(text: String): AnnotatedString = buildAnnotatedString {
        var at = 0
        for (m in INLINE.findAll(text)) {
            append(text.substring(at, m.range.first))
            at = m.range.last + 1
            val (bold, code, link, italic) = m.destructured
            val (said, style) = when {
                bold.isNotEmpty() -> bold to SpanStyle(fontWeight = FontWeight.Bold)
                code.isNotEmpty() -> code to SpanStyle(fontFamily = FontFamily.Monospace)
                link.isNotEmpty() -> link to SpanStyle()
                else -> italic to SpanStyle(fontStyle = FontStyle.Italic)
            }
            pushStyle(style)
            // A link can stand inside bold words.
            if (bold.isNotEmpty() || italic.isNotEmpty()) append(inline(said)) else append(said)
            pop()
        }
        append(text.substring(at))
    }

    private val ITEM = Regex("(\\s*)([-*•+]|\\d{1,3}[.)])\\s+(.*)")
    private val HEADING = Regex("\\s{0,3}#{1,6}\\s+(.*?)#*\\s*")
    private val RULE = Regex("\\s*([-*_])(?:\\s*\\1){2,}\\s*")
    private val BAR = Regex("[\\s|:-]+")
    private const val ADDRESS = "https?://[^\\s)\\]>\"]+"
    private val LINK = Regex("\\[([^\\]]+)]\\(($ADDRESS)[^)]*\\)")
    private val BARE = Regex("$ADDRESS(?<![.,;:!?*])")
    // A link to a file of agy's own leads nowhere for the user, so only its name stays.
    private val INLINE = Regex("\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*|`([^`]+)`|\\[([^\\]]+)]\\([^)\\s]+[^)]*\\)|(?<![\\p{L}\\p{N}*])\\*(?=[^\\s*])([^*]+?)(?<=\\S)\\*(?![\\p{L}\\p{N}*])", RegexOption.DOT_MATCHES_ALL)
}
