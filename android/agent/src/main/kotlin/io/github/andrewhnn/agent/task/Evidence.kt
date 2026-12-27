package io.github.andrewhnn.agent.task

import java.time.LocalDateTime

/** Lets the model answer a request from lines of data, and checks the answer against the lines that it names. */
object Evidence {
    /** Leaves room in Gemma's 4,096 tokens for the rules, the request and the answer. */
    private const val ROOM = 5_000
    /** How many lines the user gets when the answer is a list. */
    private const val MOST = 10
    private val NUMBER = Regex("\\d+")
    private val COUNT = Regex("how many|bao nhiêu|(?<!\\p{L})mấy(?! giờ)", RegexOption.IGNORE_CASE)

    fun fitting(lines: List<String>): List<String> { var room = ROOM; return lines.takeWhile { room -= it.length + 6; room > 0 } }

    /** The answer to [goal] from [lines], each with the words in which the user would get it. Null when they don't have it. [proven] gets the lines that it stands in. */
    fun answer(goal: String, lines: List<Pair<String, String>>, now: LocalDateTime, ask: Ask, say: (String) -> Unit = {}, proven: (List<Int>) -> Unit = {}): String? {
        if (lines.isEmpty()) return null
        val reply = Plan.json(ask("""Answer a request from the data of a service. Each line starts with its number, such as L3.
- `ids`: the numbers of all lines that the request asks for. Empty when the data is about something else.
- `answer`: one or two sentences with the values from those lines. Name days and times the way the data does.
Shape: {"ids": [<numbers>], "answer": <text>}""", "It is now ${Plan.now(now)}.\nRequest: ${Plan.dated(goal, now)}\n\nData:\n${lines.mapIndexed { i, l -> "L${i + 1}: ${l.first}" }.joinToString("\n")}",
            Shape.needs(listOf("ids"), "ids" to Shape.list(lines.indices.map { it + 1 }), "answer" to Shape.TEXT))) ?: return null
        val at = NUMBER.findAll(reply.optString("ids")).mapNotNull { it.value.toIntOrNull()?.minus(1) }.filter { it in lines.indices }.distinctBy { lines[it] }.toList()
        if (at.isEmpty()) return null
        proven(at)
        val proof = at.map { lines[it] }
        // A list is copied from the data, so nothing in it can be made up or left out.
        if (proof.size > 1) return (if (COUNT.containsMatchIn(goal)) "${if (proof.size == Shape.MOST && lines.size > proof.size) "At least ${proof.size}" else "${proof.size} in all"}:\n" else "") + proof.take(MOST).joinToString("\n") { it.second } + if (proof.size > MOST) "\nand ${proof.size - MOST} more" else ""
        val text = reply.optString("answer").trim()
        if (invented(text, proof[0].first + "\n$goal")) { say("The answer had numbers that its lines lack"); return proof[0].second }
        return if (text.isEmpty() || text == "null") proof[0].second else text
    }

    /** A date or an amount that the [data] lacks was made up, or belongs to another line. */
    fun invented(text: String, data: String): Boolean {
        val known = numbers(data).toSet()
        return numbers(text).any { it !in known && !(it < 12 && it + 12 in known) }
    }
    private fun numbers(text: String) = Regex("\\d{2,}").findAll(text).map { it.value.take(18).toLong() }
}
