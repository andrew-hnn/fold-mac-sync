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

    /** The page as Markdown: what stands on one line stays together, a gap starts a section, and its first plain line is the heading. */
    fun markdown(): String {
        val rows = mutableListOf<MutableList<Item>>()
        for (i in items.sortedBy { it.y }) {
            val row = rows.lastOrNull()
            if (row != null && i.y - row[0].y < height / 100) row += i else rows += mutableListOf(i)
        }
        val gaps = rows.zipWithNext { a, b -> b[0].y - a[0].y }.sorted()
        val wide = (gaps.getOrNull(gaps.size / 2) ?: 0) * 3 / 2
        val out = StringBuilder()
        rows.forEachIndexed { n, row ->
            val first = n == 0 || row[0].y - rows[n - 1][0].y > wide
            val last = n == rows.lastIndex || rows[n + 1][0].y - row[0].y > wide
            val line = row.sortedBy { it.x }.joinToString(" | ") { i ->
                when {
                    i.field -> "`${i.text.ifEmpty { "empty field" }}`"
                    i.text.endsWith(" (on)") -> "[x] " + i.text.removeSuffix(" (on)")
                    i.text.endsWith(" (off)") -> "[ ] " + i.text.removeSuffix(" (off)")
                    i.on -> "**${i.text}** (selected)"
                    i.tappable && i.text.length < 30 -> "[${i.text}]"
                    else -> i.text
                }
            }
            if (first && n > 0) out.append('\n')
            out.append(if (first && !last && row.size == 1 && !row[0].tappable && line.length < 60) "## " else "- ").append(line).append('\n')
        }
        return out.toString().trim()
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
        return listOf(own).filter { it.isNotEmpty() } + n.children.filter { !it.tappable && !it.field }.flatMap(::words).filter { it !in own }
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

    private fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim()

    companion object {
        private const val LABEL = 90
        private const val TEXT = 400
        private val LOADING = Regex("(?:loading|please wait|đang tải|vui lòng (?:đợi|chờ))[ .…]*", RegexOption.IGNORE_CASE)
        /** Some apps leave a picture's name from the code where its description belongs. It would come before the real name of a row. */
        private val ICON_NAME = Regex("[A-Za-z]*[a-z]Icon(?:Button)?|[a-z_]+_icon")

        fun of(root: Node) = Screen(root.app, root.right, root.bottom).apply { walk(root) }
    }
}
