package io.github.andrewhnn.agent

import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.Shape

/** The words of a recorded request, and the simple command in them, if there is one. [whole] is true when nobody needs to listen again. */
class Heard(val text: String, val command: Command?, val whole: Boolean = command != null)

/**
 * Puts together what several listeners heard of one recording. Each speech recogniser knows one language. Of "turn on tiết kiệm pin" one hears
 * "turn on" and the other "tiết kiệm pin", and of "turn off Wi-Fi at ten pm" one of them can lose the time without a trace. So a
 * setting is only switched when no listener heard more than that. Gemma listens last, when the recognisers' words don't make a command.
 */
object Ears {
    /** The setting that was meant, from the texts of each listener, the likeliest first. Null when it is none, or nobody can tell. */
    fun together(heard: List<List<String>>): Heard? {
        val best = heard.mapNotNull { it.firstOrNull() }
        val full = heard.flatten().firstNotNullOfOrNull { t -> Commands.setting(t)?.takeUnless { bare(t) }?.let { Heard(t, it) } }
        if (full != null) {
            val meant = full.command as Command.Set
            val more = best.filter { more(it) || Commands.setting(it).let { other -> other != null && !bare(it) && other != meant } }
            // The one who heard more is right, and then it isn't a simple command.
            return if (meant.on == null || more.isEmpty()) full else Heard(more.maxBy { it.length }, null, whole = true)
        }
        if (best.any(::more)) return null
        for (a in best) for (b in best) if (a !== b) Words.now.halves(Commands.normalize(a), Commands.normalize(b))?.let { return Heard("$a $b", it) }
        return null
    }

    /**
     * What to do with music that one recogniser [found], after all of them [heard] it. When one caught a time or a second wish, its words count, and they
     * are no simple command. When two would play different things, one of them wrote a name in the wrong language, so nothing plays until Gemma or the user has said which.
     */
    fun music(found: Heard, heard: List<List<String>>, apps: Collection<String>): Heard {
        heard.mapNotNull { it.firstOrNull() }.firstOrNull(Music::later)?.let { return Heard(it, null, whole = true) }
        val names = heard.mapNotNull { texts -> texts.firstNotNullOfOrNull { Commands.match(it, apps) as? Command.Play } }.distinctBy { Commands.plain(it.what) to it.on }
        fun vague(command: Command?) = command == Command.Control(Media.RESUME) || command is Command.Play && command.what.isEmpty() && command.on == null
        // The recogniser of the other language drops a name that it doesn't know, and "play" is left.
        val named = names.filterNot(::vague)
        val unsure = Heard(found.text, null)
        if (named.size > 1) return unsure
        if (vague(found.command)) {
            named.singleOrNull()?.let { name -> return Heard(heard.firstNotNullOf { texts -> texts.firstOrNull { Commands.match(it, apps) == name } }, name) }
            return if (heard.any { t -> (t.firstOrNull() ?: "").split(' ').size > found.text.split(' ').size + 1 && t.none { vague(Commands.match(it, apps)) } }) unsure else found
        }
        return if (found.command !is Command.Play && named.isNotEmpty()) unsure else found
    }

    /** Whether [text] has a time, a condition or a second wish next to the name of a setting. */
    fun more(text: String) = Words.now.more(Commands.normalize(text))
    /** "Bluetooth off" typed is a wish. Spoken, it can be all that is left of a question. */
    private fun bare(text: String) = Words.now.bare(Commands.normalize(text))

    private const val NONE = "none"
    private const val ASK = "ask"

    val RULES = """You write down one spoken request to a phone. The speaker mixes Vietnamese and English in one sentence.
- heard (text): the request as it was spoken, from its first word to its last.
- setting (one of the names): the phone's own setting that the request switches or asks about, or "$NONE" for every other request. The names are ${Switch.entries.joinToString { "\"${it.label}\"" }}.
- state (one of the names): "on" or "off" is what the setting should become. "$ASK" is for a question about how it is now. "$NONE" goes with every other request.
Reply with one JSON object that has these three fields."""

    /** What the recognisers heard helps Gemma with the words that it can't make out. */
    fun situation(heard: List<String>) = "The request is in the recording." +
        if (heard.isEmpty()) "" else "\nTwo listeners who each know one language caught parts of it: ${heard.joinToString(" / ") { "\"$it\"" }}."

    /** What Gemma's [answer] says, next to what the recognisers [heard]. Null when it holds no words. */
    fun read(answer: String, apps: Collection<String>, heard: List<List<String>> = emptyList()): Heard? {
        val said = Plan.json(answer) ?: return null
        // It sometimes copies its instructions instead of listening.
        val text = said.optString("heard").trim().takeUnless { it.isEmpty() || RULES.contains(it, ignoreCase = true) && it.split(' ').size > 3 } ?: return null
        together(listOf(listOf(text)) + heard)?.let { return Heard(text, it.command) }
        Commands.match(text, apps)?.takeIf { it !is Command.Set }?.let { return Heard(text, it) }
        // A name that is a little off still counts, but the wish itself has to be there. Gemma guesses "on" when it missed the verb.
        val switch = Switch.entries.firstOrNull { it.label.equals(said.optString("setting").trim(), ignoreCase = true) }
        val state = said.optString("state").trim().lowercase()
        val fits = switch != null && (heard.mapNotNull { it.firstOrNull() } + text).none(::more) && text.split(' ').size <= WORDS && when (state) {
            "on" -> Words.now.wish(Commands.normalize(text)) == true
            "off" -> Words.now.wish(Commands.normalize(text)) == false
            ASK -> Words.now.asks(Commands.normalize(text))
            else -> false
        }
        return Heard(text, if (fits) Command.Set(switch!!, when (state) { "on" -> true; "off" -> false; else -> null }) else null)
    }
    private const val WORDS = 9
}
