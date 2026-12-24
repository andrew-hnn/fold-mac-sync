package io.github.andrewhnn.agent.task

import org.json.JSONArray
import org.json.JSONObject

/** One element of an app's screen, with what is inside it. */
data class Node(
    val app: String = "", val text: String = "", val name: String = "",
    val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0,
    val tappable: Boolean = false, val field: Boolean = false, val on: Boolean = false, val secret: Boolean = false, val switch: Boolean = false,
    val children: List<Node> = emptyList(),
) {
    fun json(): JSONObject = JSONObject().put("a", app).put("t", if (secret) "" else text).put("n", name)
        .put("b", "$left $top $right $bottom")
        .put("f", (if (tappable) "t" else "") + (if (field) "f" else "") + (if (on) "o" else "") + (if (secret) "s" else "") + (if (switch) "w" else ""))
        .put("c", JSONArray().also { a -> children.forEach { a.put(it.json()) } })

    companion object {
        fun parse(o: JSONObject): Node {
            val (l, t, r, b) = o.getString("b").split(" ").map { it.toInt() }
            val f = o.getString("f")
            val c = o.getJSONArray("c")
            return Node(o.getString("a"), o.getString("t"), o.getString("n"), l, t, r, b, 't' in f, 'f' in f, 'o' in f, 's' in f, 'w' in f,
                (0 until c.length()).map { parse(c.getJSONObject(it)) })
        }
    }
}

/** One screen as a short numbered list that a small model can read. */
class Screen private constructor(val app: String, val width: Int, val height: Int) {
    data class Item(val id: Int, val label: String, val x: Int, val y: Int, val field: Boolean, val on: Boolean, val icon: Boolean, val switch: Boolean = false,
        /** The whole line, where [label] is cut. */
        val text: String = label,
        /** It reacts to a tap by itself. Plain text can still lie on something that does. */
        val tappable: Boolean = false)

    val items = mutableListOf<Item>()
    /** The app asks for a password. */
    var secret = false
        private set

    /** The page says itself that it isn't there yet. A full page can still have one part that loads. */
    val loading get() = items.size < 10 && items.any { LOADING.matches(it.label) }

    fun item(id: Int) = items.firstOrNull { it.id == id }
    fun shows(words: String) = items.any { it.label.contains(words, ignoreCase = true) }

    /** To see whether the screen changed. Countdowns and prices change by themselves, so numbers don't count. */
    fun outline() = text().replace(Regex("\\d+"), "#")

    /** Leaves out the labels in [without]. At most [limit] characters, so it fits the model. */
    fun text(without: Set<String> = emptySet(), limit: Int = 4_500): String {
        val out = StringBuilder()
        for (i in items) {
            if (i.label in without) continue
            val line = "[${i.id}] " + (if (i.field) "text field: ${i.label.ifEmpty { "empty" }}" else i.label) + if (i.on) " (selected)" else ""
            if (out.length + line.length > limit) { out.append("(there is more, scroll down)"); break }
            out.append(line).append('\n')
        }
        return out.toString().trim()
    }

    /** All text with an empty line where the page leaves a gap, and with what is a button, so that it says what belongs together. */
    fun grouped(): String {
        val gaps = items.zipWithNext { a, b -> b.y - a.y }.filter { it > 0 }.sorted()
        val wide = (gaps.getOrNull(gaps.size / 2) ?: 0) * 3 / 2
        return items.mapIndexed { i, item -> (if (i > 0 && item.y - items[i - 1].y > wide) "\n" else "") + item.text + if (item.tappable && !item.field) " [button]" else "" }.joinToString("\n")
    }

    /** One line of the page with all that stands on it. [heading]: plain text over a group of lines. [menu]: only things to tap, by their names. */
    data class Row(val text: String, val heading: Boolean, val menu: Boolean) {
        val markdown get() = if (heading) "## $text" else text
    }

    /** The page line by line, which Gemma reads better than one item after another. */
    fun rows(): List<Row> {
        val rows = mutableListOf<MutableList<Item>>()
        // A switch often repeats the words of its row, which says whether it is on already.
        val twice = items.filter { i -> i.switch && i.label.isNotEmpty() && items.any { it !== i && it.id < i.id && STATE.containsMatchIn(it.text) && plain(it.text).startsWith(plain(i.label)) } }
        for (i in (items - twice.toSet()).filter { it.text.any(Char::isLetterOrDigit) || it.field }.sortedBy { it.y }) {
            val row = rows.lastOrNull()
            if (row != null && i.y - row[0].y < height / 100) row += i else rows += mutableListOf(i)
        }
        fun gap(n: Int) = rows[n + 1][0].y - rows[n][0].y
        val gaps = (0 until rows.lastIndex).map(::gap).sorted()
        val wide = (gaps.getOrNull(gaps.size / 2) ?: 0) * 3 / 2
        return rows.mapIndexed { n, row ->
            val text = left(row.sortedBy { it.x }.joinToString(" | ") { if (it.field) "field: ${it.text}" else it.text + if (it.on && !it.text.endsWith(')')) " (selected)" else "" })
            // Not the first one: while scrolling, that can be any line.
            val heading = n in 1 until rows.lastIndex && gap(n - 1) > wide && gap(n) <= wide && row.size == 1 && !row[0].tappable && text.length < 60
            Row(text, heading, row.all { it.tappable && it.text.none(Char::isDigit) && it.text.split(' ').size < 6 })
        }
    }

    /** The hours of the row and of its switch can be written in two ways, see [words]. */
    private fun plain(s: String) = s.replace(Regex(":\\d{2}"), "").replace(Regex("[ ,]+"), " ")

    fun markdown() = rows().joinToString("\n") { if (it.heading) "\n## ${it.text}" else "- ${it.text}" }

    /** Says what is left of "162.3 GB / 256 GB", because a small model can't subtract. */
    private fun left(line: String) = USED.replace(line) { m ->
        val (used, unit, all, same) = m.destructured
        val rest = (all.replace(',', '.').toDoubleOrNull() ?: 0.0) - (used.replace(',', '.').toDoubleOrNull() ?: 0.0)
        if (rest < 0 || unit.isNotEmpty() && !unit.equals(same, true)) m.value else "${m.value} (${"%.1f".format(java.util.Locale.ROOT, rest).removeSuffix(".0")} $same left)"
    }

    /** [above] is the text of what holds [n]: web pages give a row once whole and once in parts. */
    private fun walk(n: Node, above: String = "") {
        if (n.secret) secret = true
        val x = (n.left + n.right) / 2
        val y = (n.top + n.bottom) / 2
        if (n.right <= n.left || n.bottom <= n.top || x !in 0 until width || y !in 0 until height) {
            // Its centre can't be tapped, but something inside may be.
            shown(n).forEach { walk(it, above) }
            return
        }
        // A tappable row is one item with all its words. A tappable page isn't.
        val row = n.field || n.tappable && n.bottom - n.top < height / 3
        val said = if (row) words(n).distinct().joinToString(", ") else clean(n.text).takeIf { it !in above }.orEmpty()
        val icon = row && !n.field && said.isEmpty()
        val label = if (icon) n.name.replace('_', ' ') else said
        val inside = if (row) buttons(n) else emptyList()
        // The middle of a row can lie on a button of its own, which the row's words don't name.
        val at = if (inside.none { x in it.left..it.right && y in it.top..it.bottom }) x
            else listOf(1, 7, 2, 6, 3, 5).map { n.left + (n.right - n.left) * it / 8 }.firstOrNull { p -> p in 0 until width && inside.none { p in it.left..it.right && y in it.top..it.bottom } }
        if (at != null && label.isNotEmpty() || n.field) items += Item(items.size + 1, label.take(LABEL), at ?: x, y, n.field, if (row) on(n) else n.on, icon, switch(n), label.take(TEXT) + if (row) state(n) else "", row)
        if (row) inside.forEach { walk(it) } else shown(n).forEach { walk(it, said.ifEmpty { above }) }
    }

    /** What is inside [n], without what a page drawn on top of it hides. */
    private fun shown(n: Node): List<Node> {
        val top = n.children.indexOfLast {
            (it.right - it.left) >= width * 0.9 && (it.bottom - it.top) >= height * 0.8 && labels(it) >= 5
        }
        return if (top > 0) n.children.drop(top) else n.children
    }

    private fun labels(n: Node): Int = (if (n.text.isBlank()) 0 else 1) + n.children.sumOf(::labels)

    /** The words in a row, stopping at anything that can be tapped by itself. */
    private fun words(n: Node): List<String> {
        val own = clean(n.text).takeIf { !ICON_NAME.matches(it) }.orEmpty()
        // Days drawn as single letters, which the description spells out.
        val inside = n.children.filter { !it.tappable && !it.field }.flatMap(::words).filter { own.isEmpty() || it.length > 1 || !it[0].isLetter() }
        // A description made to be spoken says "06 ," for what the row shows as 06:00.
        val whole = inside.filter { TIME.matches(it) && it !in own }.fold(own) { said, time -> said.replaceFirst(Regex("(?<![\\d:])${time.substringBefore(':')} ?,"), "$time,") }
        return listOf(whole.replace(Regex("(?: ?,)+(?= |$)"), ",").trim(' ', ',')).filter { it.isNotEmpty() } + inside.filter { it !in whole }
    }

    /** A filter is often drawn as switched on by something inside it. */
    private fun on(n: Node): Boolean = n.on || n.children.any { !it.tappable && !it.field && on(it) }

    /** A row with a switch or a tick box in it: tapping it can change a setting. */
    private fun switch(n: Node): Boolean = n.switch || n.children.any { !it.tappable && !it.field && switch(it) }

    /** " (on)" or " (off)" for a row with one switch in it. Many apps only draw that. */
    private fun state(n: Node): String {
        fun all(m: Node): List<Node> = (if (m.switch) listOf(m) else emptyList()) + m.children.flatMap(::all)
        return all(n).singleOrNull()?.let { if (it.on) " (on)" else " (off)" }.orEmpty()
    }

    private fun buttons(n: Node): List<Node> = n.children.flatMap { if (it.tappable || it.field) listOf(it) else buttons(it) }

    /** Lines of a list stay apart. Two lines can be one name that didn't fit. */
    private fun clean(s: String) = s.trim().let { if (it.count { c -> c == '\n' } > 1) it.replace(Regex("\\s*\\n\\s*"), ", ") else it }.replace(Regex("\\s+"), " ").replace(HINT, "")

    companion object {
        private const val LABEL = 90
        private const val TEXT = 400
        /** What a screen reader adds to a row. */
        private val HINT = Regex("(?:[ ,.]+|^)double[- ]tap to [^,.]*\\.?", RegexOption.IGNORE_CASE)
        private val STATE = Regex(" \\((?:on|off)\\)$")
        private val TIME = Regex("\\d{1,2}:\\d{2}")
        private val USED = Regex("(\\d+(?:[.,]\\d+)?) ?(GB|TB|)(?: used)? ?(?:/|of) ?(\\d+(?:[.,]\\d+)?) ?(GB|TB)", RegexOption.IGNORE_CASE)
        private val LOADING = Regex("(?:loading|please wait|đang tải|vui lòng (?:đợi|chờ))[ .…]*", RegexOption.IGNORE_CASE)
        /** Some apps leave a picture's name from the code where its description belongs. It would come before the real name of a row. */
        private val ICON_NAME = Regex("[A-Za-z]*[a-z]Icon(?:Button)?|[a-z_]+_icon")

        fun of(root: Node) = Screen(root.app, root.right, root.bottom).apply { walk(root) }
    }
}
