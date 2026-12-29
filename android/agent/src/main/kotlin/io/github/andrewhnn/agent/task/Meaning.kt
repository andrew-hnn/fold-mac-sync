package io.github.andrewhnn.agent.task

import java.text.Normalizer

/** Turns a line in the user's language into English, on the phone. Null while that can't be done. */
fun interface English {
    fun of(text: String): String?
    companion object { val NONE = English { null } }
}

/**
 * What a line means, whatever words an app chose for it. Known wordings come first. Any other line is translated into English, and then
 * its words are looked up by meaning, so "select", "choose" and "set" are one. A translation can be wrong, so it only ever leads to a
 * step that code checks again, or stops one.
 */
class Meaning(private val english: English = English.NONE) {
    enum class Does(internal val parts: List<Set<String>>) {
        /** Opens the page to enter where a ride goes. */
        WHERE(listOf(setOf("where", "destination", "dropoff"), setOf("to", "go", "going", "heading", "want", "enter", "set", "choose", "select", "search", "add", "input"))),
        /** Confirms where the driver picks the user up. */
        PICKUP(listOf(setOf("choose", "select", "confirm", "set", "use", "pick", "keep", "continue"), setOf("pickup", "boarding", "meeting"))),
        SEARCH(listOf(setOf("search", "find", "lookup"))),
    }

    /** [label] in English, or as it is when it has no letter that English lacks. */
    fun read(label: String): String = if (label.length > LONGEST || !FOREIGN.containsMatchIn(label)) label else english.of(label) ?: label

    /** Whether a button called [label] does [what]. Only a short line is a button: the rest is a name or a text. */
    fun has(label: String, what: Does): Boolean {
        if (label.any(Char::isDigit) || Wish.words(label).size > 7) return false
        val words = words(read(label))
        return words.size <= 7 && what.parts.all { part -> words.any { it in part } } && (what == Does.WHERE || words.firstOrNull() in what.parts[0])
    }

    /** Whether [label], once translated, says that it orders, pays or changes something. It only adds to what [Guard] stops. */
    fun commits(label: String): Boolean {
        val read = read(label)
        return read != label && words(read).let { it.size in 1..6 && (it.first() in COMMITS || it.any { w -> w in ALWAYS }) }
    }

    /** Whether [label] is a kind of [item], when both are in English: every word of the item is in it. */
    fun alike(label: String, item: String): Boolean {
        val (there, asked) = kinds(read(label)) to kinds(read(item))
        return asked.isNotEmpty() && there.containsAll(asked)
    }

    /** Whether both are one thing, when they are in English: each has every word of the other. */
    fun same(a: String, b: String) = alike(a, b) && alike(b, a)

    private fun kinds(s: String) = words(s).filter { it !in SMALL }.map { w -> SAME[w] ?: w.removeSuffix("s").let { SAME[it] ?: it } }.toSet()

    private companion object {
        const val LONGEST = 80
        /** Letters with marks: Vietnamese can hardly be written without them, and English has none. */
        val FOREIGN = Regex("[\\p{L}&&[^\\p{ASCII}]]")
        /** "pick-up", "pick up" and "stir-fried" are one word each. */
        fun words(s: String) = Wish.words(Normalizer.normalize(s, Normalizer.Form.NFC).replace(JOIN) { it.value.filter(Char::isLetter) }.replace(APOSTROPHE, ""))
        val JOIN = Regex("(?:pick|drop|look)[- ](?:up|off)|stir[- ]fr(?:ied|y)|check[- ]out", RegexOption.IGNORE_CASE)
        val APOSTROPHE = Regex("['’]s\\b")
        val COMMITS = setOf("order", "book", "pay", "buy", "purchase", "place", "reserve", "send", "delete", "remove", "cancel", "transfer", "subscribe", "register", "agree", "accept", "allow", "confirm", "submit", "checkout", "call", "request", "withdraw", "complete", "finish")
        val ALWAYS = setOf("pay", "payment", "purchase", "delete", "checkout", "basket", "cart")
        val SMALL = setOf("a", "an", "the", "with", "and", "of", "in", "dish", "style")
        /** Different words that menus use for one thing. */
        val SAME = mapOf("stirfried" to "fried", "stirfry" to "fried", "sauteed" to "fried", "saute" to "fried", "fry" to "fried", "fries" to "fried", "noodle" to "noodle", "pasta" to "noodle", "vermicelli" to "noodle",
            "shrimp" to "prawn", "coffe" to "coffee", "cafe" to "coffee", "grilled" to "grilled", "roasted" to "grilled", "roast" to "grilled", "iced" to "ice", "icy" to "ice", "cold" to "ice", "veggie" to "vegetable", "pho" to "pho")
    }
}
