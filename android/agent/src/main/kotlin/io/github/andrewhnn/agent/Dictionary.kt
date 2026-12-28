package io.github.andrewhnn.agent

import java.text.Normalizer

/**
 * The words for the phone's settings, in every language that the user speaks. The files in `resources/words` hold one language each. A
 * request is looked up as a whole: the names of settings become "_", words that say nothing go, and what is left has to be in the
 * dictionary. So "turn on tiết kiệm pin" is "turn on _", and of "turn off Wi-Fi at 10 pm" too much is left. [mine] are the user's own names.
 */
class Dictionary(languages: Collection<String>, mine: Map<Switch, List<String>> = emptyMap()) {
    /** What a request wants from a setting. [ASK] is how it is now. */
    private enum class Wish { ON, OFF, ASK }

    private val names = mutableMapOf<String, Pair<Switch, Boolean>>()
    private val phrases = mutableMapOf<String, Wish>()
    private val states = mutableMapOf<String, Wish>()
    private val skip = mutableListOf<String>()
    private val more = mutableListOf<String>()
    /** The names as they are written. */
    private val said = linkedSetOf<String>()

    init {
        for (language in languages) read(language)
        for ((switch, own) in mine) for (name in own) Commands.normalize(name).takeIf { it.isNotEmpty() }?.let { said += name; add(names, it, switch to true) }
    }

    private fun read(language: String) {
        var part = ""
        for (line in Dictionary::class.java.getResourceAsStream("/words/$language.txt")!!.bufferedReader().readLines().map { it.trim() }) when {
            line.isEmpty() || line.startsWith("#") -> {}
            line.startsWith("[") && line.endsWith("]") && line.count { it == '[' } == 1 && ' ' !in line.removePrefix("[not ").removePrefix("[state ") -> part = line.trim('[', ']')
            else -> for (text in spread(line)) when (part) {
                "on" -> add(phrases, text, Wish.ON)
                "off" -> add(phrases, text, Wish.OFF)
                "ask" -> add(phrases, text, Wish.ASK)
                "state on" -> add(states, text, Wish.ON)
                "state off" -> add(states, text, Wish.OFF)
                "skip" -> skip += listOf(text, Commands.plain(text)).distinct()
                "more" -> more += listOf(text, Commands.plain(text)).distinct()
                else -> { said += text; add(names, text, Switch.valueOf(part.removePrefix("not ")) to !part.startsWith("not ")) }
            }
        }
    }

    /** Also without the accents, as many people type. */
    private fun <T> add(to: MutableMap<String, T>, text: String, value: T) { to.putIfAbsent(text, value); to.putIfAbsent(Commands.plain(text), value) }

    private val nameWords = anyOf(names.keys)
    private val skipWords = anyOf(skip)
    private val moreWords = anyOf(more)
    private val verbs = phrases.mapKeys { (text, _) -> clean(text.replace("_", " ")) }
    private val wishes = phrases.filterValues { it != Wish.ASK }.map { (text, wish) -> gap(text) to wish }
    private val questions = phrases.filterValues { it == Wish.ASK }.keys.filter { !it.startsWith("_ is ") }.map(::gap)

    /** The setting in [text] and the rest of it around "_". Null without one, or with two. */
    private fun named(text: String): Pair<Pair<Switch, Boolean>, String>? {
        val found = nameWords.findAll(text).map { names.getValue(it.value) }.toList()
        return found.singleOrNull()?.let { it to clean(nameWords.replace(text, "_")) }
    }

    /** What people say, for the speech recognisers. Each one knows a single language, so mixed requests need the help most. */
    val hints: List<String> = verbs.filter { (text, wish) -> wish != Wish.ASK && text in SPOKEN }.keys.flatMap { verb -> said.map { "$verb $it" } }

    private fun clean(text: String) = skipWords.replace(text, " ").replace(SPACES, " ").trim()
    private fun set(name: Pair<Switch, Boolean>, wish: Wish) = Command.Set(name.first, if (wish == Wish.ASK) null else (wish == Wish.ON) == name.second)

    /** The command in [text], when all of it is in the dictionary. */
    fun command(text: String): Command.Set? = named(text)?.let { (name, rest) -> (phrases[rest] ?: states[rest])?.let { set(name, it) } }

    /** Whether [text] is only a name and a state, such as "bluetooth off". */
    fun bare(text: String) = named(text)?.let { (_, rest) -> rest !in phrases && rest in states } ?: false

    /** The command from two halves of a sentence, heard by a recogniser each: [first] with the verb or the question, [second] with the name and perhaps the state. */
    fun halves(first: String, second: String): Command.Set? {
        val (name, rest) = named(second) ?: return null
        val state = if (rest == "_") "" else states[rest]?.let { if (it == Wish.ON) " on" else " off" } ?: return null
        val said = clean(first)
        return (verbs[said + state] ?: verbs[said])?.let { set(name, it) }
    }

    /** Whether [text] has a time, a condition or a second wish next to the name of a setting. */
    fun more(text: String) = nameWords.replace(text, " ").let { rest -> rest.any { it.isDigit() } || moreWords.containsMatchIn(rest) }

    fun asks(text: String) = clean(text).let { said -> questions.any { it.containsMatchIn(said) } }
    /** Whether [text] has a verb that turns something on or one that turns it off. Null for neither or both. */
    fun wish(text: String): Boolean? = if (asks(text)) null else clean(text).let { said -> wishes.filter { it.first.containsMatchIn(said) }.map { it.second }.distinct().singleOrNull()?.let { it == Wish.ON } }

    private companion object {
        val SPOKEN = listOf("turn on", "turn off", "bật", "tắt")
        val SPACES = Regex("\\s+")
        // The longest first, so that "chế độ tối" is a name and not a word to skip in front of one.
        fun anyOf(words: Collection<String>) = if (words.isEmpty()) Regex("(?!)") else Regex("(?<![\\p{L}\\p{N}_])(?:${words.distinct().sortedByDescending { it.length }.joinToString("|", transform = Regex::escape)})(?![\\p{L}\\p{N}_])")
        /** A phrase with something else in the place of the name. */
        fun gap(phrase: String) = Regex("(?<![\\p{L}])" + phrase.split("_").map { it.trim() }.filter { it.isNotEmpty() }.joinToString("(?: [\\p{L}]+){1,4} ", transform = Regex::escape) + "(?![\\p{L}])")

        /** Every way to say a [line] of a file. */
        fun spread(line: String): List<String> = PART.findAll(line).fold(listOf("")) { said, part ->
            val ways = part.value.trim('[', ']').split('|').flatMap { alternative -> listOf(alternative.trim()) } + if (part.value.startsWith("[")) listOf("") else emptyList()
            said.flatMap { before -> ways.map { "$before $it".trim() } }
        }.distinct()
        val PART = Regex("\\[[^\\]]*\\]|\\S+")
    }
}

/** The dictionary in use. Every language until the user chose, see [Speaking]. */
object Words {
    val LANGUAGES = listOf("vi", "en")
    @Volatile var now = Dictionary(LANGUAGES)
}
