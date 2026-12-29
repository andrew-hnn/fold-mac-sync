package io.github.andrewhnn.agent.task

import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject

/** One element of an app's screen, with what is inside it. */
data class Node(
    val app: String = "", val text: String = "", val name: String = "",
    val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0,
    val tappable: Boolean = false, val field: Boolean = false, val on: Boolean = false, val secret: Boolean = false, val switch: Boolean = false,
    val children: List<Node> = emptyList(),
    /** [text] is made to be spoken and isn't on the screen. */
    val spoken: Boolean = false,
    val heading: Boolean = false,
    /** One entry of a list. */
    val entry: Boolean = false,
    /** It says that something is loading. */
    val spins: Boolean = false,
    /** A text field that has text in it already, not only a hint. */
    val filled: Boolean = false,
    /** What a tap does, in the words that the app gives a screen reader, such as "delete". Many apps give none. */
    val does: String = "",
    /** The app says that only accessibility tools may see it. */
    val guarded: Boolean = false,
    /** The app calls it a button, so it does something, where a row or a tab opens a page. */
    val button: Boolean = false,
    /** One choice of several, which counts as soon as it is tapped. */
    val choice: Boolean = false,
    /** A web page begins here. */
    val web: Boolean = false,
) {
    /** The same page without what says [words], for tests: the answer to a question about it is then that it isn't there. */
    fun without(words: String): Node = copy(children = children.filter { !it.text.contains(words, ignoreCase = true) }.map { it.without(words) })

    fun json(): JSONObject = JSONObject().put("a", app).put("t", if (secret) "" else text).put("n", name).apply { if (does.isNotEmpty()) put("d", does) }
        .put("b", "$left $top $right $bottom")
        .put("f", (if (tappable) "t" else "") + (if (field) "f" else "") + (if (on) "o" else "") + (if (secret) "s" else "") + (if (switch) "w" else "") + (if (spoken) "d" else "") + (if (heading) "h" else "") + (if (entry) "r" else "") + (if (spins) "l" else "") + (if (filled) "u" else "") + (if (guarded) "g" else "") + (if (button) "b" else "") + (if (choice) "c" else "") + (if (web) "p" else ""))
        .put("c", JSONArray().also { a -> children.forEach { a.put(it.json()) } })

    companion object {
        fun parse(o: JSONObject): Node {
            val (l, t, r, b) = o.getString("b").split(" ").map { it.toInt() }
            val f = o.getString("f")
            val c = o.getJSONArray("c")
            return Node(o.getString("a"), o.getString("t"), o.getString("n"), l, t, r, b, 't' in f, 'f' in f, 'o' in f, 's' in f, 'w' in f,
                (0 until c.length()).map { parse(c.getJSONObject(it)) }, 'd' in f, 'h' in f, 'r' in f, 'l' in f, 'u' in f, o.optString("d"), 'g' in f, 'b' in f, 'c' in f, 'p' in f)
        }
    }
}

/** One screen as a short numbered list that a small model can read. */
class Screen private constructor(val app: String, val width: Int, val height: Int) {
    data class Item(val id: Int, val label: String, val x: Int, val y: Int, val field: Boolean, val on: Boolean, val icon: Boolean, val switch: Boolean = false,
        /** The whole line, where [label] is cut. */
        val text: String = label,
        /** It reacts to a tap by itself. Plain text can still lie on something that does. */
        val tappable: Boolean = false,
        /** The line as the user sees it, for reading. [label] and [text] can hold words that are only spoken, so limits go by those. */
        val shown: String = text,
        /** The list entry that it belongs to, or 0. */
        val entry: Int = 0, val heading: Boolean = false,
        /** A text field with the user's own text in it, not a search. */
        val draft: Boolean = false,
        /** See [Node.does] and [Node.guarded]. */
        val does: String = "", val guarded: Boolean = false, val button: Boolean = false, val choice: Boolean = false,
        /** A field that the app itself calls a search. Its hint can be anything, such as "What are you looking for?". */
        val search: Boolean = false,
        /** There is a switch anywhere in it, also one that can be tapped by itself. Some of these rows open a page and some are switched by any tap, and only a few say which. */
        val sets: Boolean = switch) {
        val target get() = tappable || field
        private val type get() = if (field) "field" else if (switch) "switch" else if (icon) "icon" else if (tappable) "button" else if (heading) "heading" else "text"

        /** The line for a model that has to act, see [LEGEND]. Only what can be tapped has a number, unless [numbered]. */
        fun line(numbered: Boolean = target): String {
            val state = STATE.find(text)?.value.orEmpty()
            val more = (if (on && state.isEmpty()) " (selected)" else "") + (if (state.isNotEmpty() && !label.endsWith(state)) state else "") + if (field && label.isEmpty()) " (empty)" else ""
            return (if (numbered) "[$id]" else "") + "{$type} $label".trimEnd() + more
        }
    }

    val items = mutableListOf<Item>()
    /** The app asks for a password. */
    var secret = false
        private set

    /** The page says itself that it isn't there yet. A full page can still have one part that loads. */
    val loading get() = items.size < 10 && items.any { LOADING.matches(it.label) }

    /** Something on the page is still loading. */
    var spins = false
        private set

    /**
     * A browser is in front, and there is nothing to read between its bars, not even an empty web page. Chrome hides its pages like that while no
     * accessibility service is on. A page that only begins to load can look the same for a moment, see [Hands.hides].
     */
    var hides = false
        private set

    fun item(id: Int) = items.firstOrNull { it.id == id }
    fun shows(words: String) = items.any { it.label.contains(words, ignoreCase = true) }

    /** To see whether the screen changed. Countdowns and prices change by themselves, so numbers don't count. */
    fun outline() = text().replace(Regex("\\d+"), "#")

    /** Leaves out the labels in [without]. At most [limit] characters, so it fits the model. [all] gives every line a number: some apps don't say what can be tapped. */
    fun text(without: Set<String> = emptySet(), limit: Int = 4_500, all: Boolean = false): String {
        val out = StringBuilder()
        for (i in items) {
            if (i.label in without) continue
            val line = i.line(all || i.target)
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

    /** One line of the page with all that stands on it. [menu]: only things to tap, by their names. [typed]: what is in a text field, where the line is nothing but that. */
    data class Row(val text: String, val heading: Boolean, val menu: Boolean, val typed: String = "") {
        val markdown get() = if (heading) "## $text" else text
    }

    /** The page line by line as the user sees it, which Gemma reads better than one item after another. An entry of a list is one line, however it is laid out. */
    fun rows(): List<Row> {
        val rows = mutableListOf<MutableList<Item>>()
        for (i in items.filter { it.shown.any(Char::isLetterOrDigit) || it.field }.sortedWith(compareBy({ entries[it.entry]?.top ?: it.y }, { it.entry }, { it.y }))) {
            val row = rows.lastOrNull()
            val same = row != null && (if (i.entry != 0 || row[0].entry != 0) i.entry == row[0].entry else i.y - row[0].y < height / 100)
            if (same) row!! += i else rows += mutableListOf(i)
        }
        fun gap(n: Int) = rows[n + 1][0].y - rows[n][0].y
        val gaps = (0 until rows.lastIndex).map(::gap).sorted()
        val wide = (gaps.getOrNull(gaps.size / 2) ?: 0) * 3 / 2
        // Many apps mark their headings. In the others it is plain text over a group of lines.
        val marked = items.any { it.heading }
        return rows.mapIndexed { n, row ->
            val text = row.sortedWith(compareBy({ it.y / (height / 100 + 1) }, { it.x })).joinToString(" | ") { if (it.field) "field: ${it.shown}" else it.shown + if (it.on && !it.shown.endsWith(')')) " (selected)" else "" }
            // Not the first one: while scrolling, that can be any line.
            val heading = if (marked) row.any { it.heading } else n in 1 until rows.lastIndex && gap(n - 1) > wide && gap(n) <= wide && row.size == 1 && !row[0].tappable && text.length < 60
            // A line that says on or off is more than the name of a page.
            Row(text, heading, row.none { STATE.containsMatchIn(it.shown) } && row.all { it.tappable && it.shown.none(Char::isDigit) && it.shown.split(' ').size < 6 },
                if (row.all { it.field || it.tappable || it.icon }) row.filter { it.field }.joinToString(" ") { it.shown } else "")
        }
    }

    fun markdown() = rows().joinToString("\n") { if (it.heading) "\n## ${it.text}" else "- ${it.text}" }

    /** Where each list entry is, by its number. */
    private val entries = mutableMapOf<Int, Node>()

    /**
     * What [n] shows, in reading order, up to anything that can be tapped by itself. Words made to be spoken only count where nothing is
     * shown, as on an icon or a chart, or in brackets when they say more than what is shown.
     */
    private fun seen(n: Node): List<String> {
        val own = clean(n.text).takeIf { !ICON_NAME.matches(it) }.orEmpty()
        val inside = n.children.filter { !it.tappable && !it.field }.sortedWith(compareBy({ (it.top + it.bottom) / 2 / (height / 60 + 1) }, { it.left })).flatMap(::seen)
        return when {
            own.isEmpty() -> inside
            !n.spoken -> listOf(own) + inside.filter { it !in own }
            inside.isEmpty() -> listOf(own)
            adds(own, inside) -> inside + "($own)"
            else -> inside
        }
    }

    /** [spoken] has at least two words that aren't [shown], not even shortened, as "Sat" is for "Saturday". */
    private fun adds(spoken: String, shown: List<String>): Boolean {
        val there = shown.flatMap { WORD.findAll(it.lowercase()).map { w -> w.value } }
        return WORD.findAll(spoken.lowercase()).map { it.value }.distinct().count { w -> there.none { w.startsWith(it) || it.startsWith(w) } } >= 2
    }

    /** [above] is the text of what holds [n]: web pages give a row once whole and once in parts. */
    private fun walk(n: Node, above: String = "", inEntry: Int = 0, quiet: Boolean = false) {
        if (n.secret) secret = true
        // A list inside an entry belongs to that entry.
        val entry = if (inEntry == 0 && n.entry && n.bottom - n.top < height / 3) (entries.size + 1).also { entries[it] = n } else inEntry
        val x = (n.left + n.right) / 2
        val y = (n.top + n.bottom) / 2
        if (n.right <= n.left || n.bottom <= n.top || x !in 0 until width || y !in 0 until height) {
            // Its centre can't be tapped, but something inside may be.
            shown(n).forEach { walk(it, above, entry) }
            return
        }
        // A tappable row is one item with all its words, and so is a big picture with its name. A tappable page isn't.
        val row = n.field || n.tappable && (n.bottom - n.top < height / 3 || n.bottom - n.top < height / 2 && labels(n) in 1..3)
        // What stands inside a row isn't walked through.
        if (n.spins || row && spinning(n)) spins = true
        val said = if (row) once(words(n)).joinToString(", ") else clean(n.text).takeIf { it !in above }.orEmpty()
        val icon = row && !n.field && said.isEmpty()
        // Samsung's "Off, Switch, Show on Apps screen": any tap on such a row switches it, though its switch can be tapped by itself too.
        val called = row && state(n).isNotEmpty() && said.split(", ").any(SWITCH::matches)
        val label = if (icon) Guard.split(n.name) else said
        val inside = if (row) buttons(n) else emptyList()
        // The middle of a row can lie on a button of its own, which the row's words don't name.
        val at = if (inside.none { x in it.left..it.right && y in it.top..it.bottom }) x
            else listOf(1, 7, 2, 6, 3, 5).map { n.left + (n.right - n.left) * it / 8 }.firstOrNull { p -> p in 0 until width && inside.none { p in it.left..it.right && y in it.top..it.bottom } }
        if (at != null && label.isNotEmpty() || n.field) items += Item(items.size + 1, label.take(LABEL), at ?: x, y, n.field, if (row) on(n) || called && state(n) == " (on)" else n.on, icon, called || switch(n), label.take(TEXT) + if (row) state(n) else "", row,
            shown = if (quiet) "" else (if (icon) label else if (row) once(seen(n)).joinToString(", ") else said(n, said)).take(TEXT) + if (row) state(n) else "", entry = entry, heading = n.heading, draft = n.field && n.filled && !TARGET.containsMatchIn(n.name), does = whole(n.does), guarded = n.guarded, button = n.button, choice = choice(n), search = n.field && SEARCH.containsMatchIn(n.name), sets = n.switch || row && holds(n))
        // The switch of a row that says its state already has nothing to add.
        if (row) inside.forEach { walk(it, inEntry = entry, quiet = it.switch && state(n).isNotEmpty() && seen(it.copy(spoken = false, text = if (it.spoken) "" else it.text)).isEmpty()) } else shown(n).forEach { walk(it, said.ifEmpty { above }, entry) }
    }

    private fun spinning(n: Node): Boolean = n.children.any { it.spins || spinning(it) }

    /** What to show for plain text [said]. Its parts are no items of their own when they repeat it, see [walk]. */
    private fun said(n: Node, said: String) = if (!n.spoken) said else {
        val parts = n.children.filter { !it.tappable && !it.field }.flatMap(::seen)
        if (parts.isEmpty() || parts.any { it !in said }) said else if (adds(said, parts)) parts.joinToString(", ") + " ($said)" else parts.joinToString(", ")
    }

    /** What is inside [n], without what a page drawn on top of it hides. */
    private fun shown(n: Node): List<Node> {
        // An app can use only a part of a wide screen, so a page is measured against what holds it.
        val wide = minOf(n.right - n.left, width)
        val top = n.children.indexOfLast {
            (it.right - it.left) >= maxOf(wide * 0.9, width * 0.5) && (it.bottom - it.top) >= height * 0.8 && labels(it) >= 5
        }
        if (top <= 0) return n.children
        // A bar above a long list isn't hidden by it.
        return n.children.filterIndexed { i, it -> i >= top || !covers(n.children[top], it) }
    }

    /** Whether more than half of [under] lies below [page]. */
    private fun covers(page: Node, under: Node): Boolean {
        fun area(left: Int, top: Int, right: Int, bottom: Int) = (right - left).coerceAtLeast(0).toLong() * (bottom - top).coerceAtLeast(0)
        val all = area(under.left, under.top, under.right, under.bottom)
        return all == 0L || area(maxOf(page.left, under.left), maxOf(page.top, under.top), minOf(page.right, under.right), minOf(page.bottom, under.bottom)) * 2 > all
    }

    private fun labels(n: Node): Int = (if (n.text.isBlank()) 0 else 1) + n.children.sumOf(::labels)

    /** Apps repeat a text in the parts of a row. One letter twice isn't a repeat: the days in "M, T, W, T". */
    private fun once(texts: List<String>) = mutableSetOf<String>().let { before -> texts.filter { it.length == 1 || before.add(it) } }

    /** The words in a row, stopping at anything that can be tapped by itself. */
    private fun words(n: Node): List<String> {
        val own = clean(n.text).takeIf { !ICON_NAME.matches(it) }.orEmpty()
        return listOf(own).filter { it.isNotEmpty() } + n.children.filter { !it.tappable && !it.field }.flatMap(::words).filter { it !in own }
    }

    /** A filter is often drawn as switched on by something inside it. */
    private fun on(n: Node): Boolean = n.on || n.children.any { !it.tappable && !it.field && on(it) }

    /** A row with a switch or a tick box in it: tapping it can change a setting. */
    private fun switch(n: Node): Boolean = n.switch || n.children.any { !it.tappable && !it.field && switch(it) }

    private fun holds(n: Node): Boolean = n.switch || n.children.any(::holds)

    private fun choice(n: Node): Boolean = n.choice || n.children.any { !it.tappable && !it.field && choice(it) }

    /** " (on)" or " (off)" for a row with one switch in it. Many apps only draw that. */
    private fun state(n: Node): String {
        fun all(m: Node): List<Node> = (if (m.switch) listOf(m) else emptyList()) + m.children.flatMap(::all)
        return all(n).singleOrNull()?.let { if (it.on) " (on)" else " (off)" }.orEmpty()
    }

    private fun buttons(n: Node): List<Node> = n.children.flatMap { if (it.tappable || it.field) listOf(it) else buttons(it) }

    /** Some apps write "á" as an "a" and an accent. It looks the same, but no word would be found in it. */
    private fun whole(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)

    /** Lines of a list stay apart. Two lines can be one name that didn't fit. */
    private fun clean(s: String) = whole(s).trim().let { if (it.count { c -> c == '\n' } > 1) it.replace(Regex("\\s*\\n\\s*"), ", ") else it }.replace(Regex("\\s+"), " ").replace(HINT, "")

    companion object {
        /** What the brackets in [Item.line] mean. */
        const val LEGEND = "[n] is the number of a line that can be tapped. {...} says what the line is. (...) is extra information, such as (selected) or (on)."
        private val SWITCH = Regex("switch|toggle|công tắc|nút (?:chuyển|gạt|bật[ /]?tắt)", RegexOption.IGNORE_CASE)
        private val STATE = Regex(" \\((?:on|off)\\)$")
        private const val LABEL = 90
        /** Names in the code for the field of a search or of a place, whose old text may go. */
        private val TARGET = Regex("search|query|dest|drop|address|location|place|poi", RegexOption.IGNORE_CASE)
        private val SEARCH = Regex("search|query", RegexOption.IGNORE_CASE)
        private const val TEXT = 400
        /** What a screen reader adds to a row. */
        private val HINT = Regex("(?:[ ,.]+|^)double[- ]tap to [^,.]*\\.?", RegexOption.IGNORE_CASE)
        private val WORD = Regex("\\p{L}+")
        private val LOADING = Regex("(?:loading|please wait|đang tải|vui lòng (?:đợi|chờ))[ .…]*", RegexOption.IGNORE_CASE)
        /** Some apps leave a picture's name from the code where its description belongs. It would come before the real name of a row. */
        private val ICON_NAME = Regex("[A-Za-z]*[a-z]Icon(?:Button)?|[a-z_]+_icon")

        /** The page that [root] shows, in a [browser] or in any other app. */
        fun of(root: Node, browser: Boolean = false) = Screen(root.app, root.right, root.bottom).apply {
            walk(root)
            // The browser's own pages, its questions and its suggestions have lines there.
            val middle = (root.bottom - root.top) / 4
            hides = browser && !web(root) && items.none { it.y in root.top + middle..root.bottom - middle }
        }
        private fun web(n: Node): Boolean = n.web || n.children.any(::web)
    }
}
