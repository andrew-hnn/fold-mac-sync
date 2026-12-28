package io.github.andrewhnn.agent

import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.Shape

/** The words of a recorded request, and the simple command in them, if there is one. */
class Heard(val text: String, val command: Command?)

/**
 * Gemma hears a request that the speech recogniser couldn't make a command of. Each recogniser knows one language, so half of "turn on
 * tiết kiệm pin" comes out garbled in both. Gemma writes down the words, and also names the setting, in case a word is a little off.
 */
object Ears {
    private const val NONE = "none"
    private const val ASK = "ask"

    val RULES = """You hear one spoken request to a phone. The speaker mixes Vietnamese and English, often in one sentence.
- heard (text): every word, in the order and the language in which it was said. Vietnamese words have their accents.
- setting (one of the names): the phone's own setting that the request switches or asks about. "$NONE" for every other request.
- state (one of the names): "on" or "off" is what the setting should become. "$ASK" is for a question about how it is now. "$NONE" goes with every other request.
The settings are: ${Switch.entries.joinToString { it.label }}."""
    val SHAPE = Shape.all("heard" to Shape.TEXT, "setting" to Shape.names(Switch.entries.map { it.label } + NONE), "state" to Shape.names(listOf("on", "off", ASK, NONE)))

    /** What Gemma's [answer] says. The fixed patterns come first, because they read the words more reliably. Null when nothing was heard. */
    fun read(answer: String, apps: Collection<String>): Heard? {
        val said = Plan.json(answer) ?: return null
        val text = said.optString("heard").trim().ifEmpty { return null }
        Commands.match(text, apps)?.let { return Heard(text, it) }
        val switch = Switch.entries.firstOrNull { it.label.equals(said.optString("setting").trim(), ignoreCase = true) }
        val state = said.optString("state").trim().lowercase()
        // A time, a condition or a second wish would be lost.
        if (switch == null || state !in listOf("on", "off", ASK) || MORE.containsMatchIn(text) || text.split(' ').size > WORDS) return Heard(text, null)
        return Heard(text, Command.Set(switch, when (state) { "on" -> true; "off" -> false; else -> null }))
    }

    private const val WORDS = 9
    private val MORE = Regex("(?i)\\d|[,;]|(?<![\\p{L}])(?:and|then|when|if|unless|until|after|before|at|in|for|every|because|why|how|và|rồi|khi|nếu|lúc|sau|trước|đến|tới|trong|mỗi|tại sao|vì|not|never|đừng(?! làm phiền)|settings|cài đặt|page|trang|app)(?![\\p{L}])")
}
