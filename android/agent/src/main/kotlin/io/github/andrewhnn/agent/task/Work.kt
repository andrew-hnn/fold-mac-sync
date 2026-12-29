package io.github.andrewhnn.agent.task

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where a task runs. [FUNCTION] needs no screen, [HIDDEN] is a second screen the user doesn't see, [REAL] is the one in front of them. */
enum class Route { FUNCTION, HIDDEN, REAL }

/** One thing Agent found that the user could choose, such as a ride. [detail] is its price and time. [pick] is the answer that choosing it gives, or empty. */
data class Option(val name: String, val detail: String = "", val chosen: Boolean = false, val pick: String = "")

/** What the user chose from a list that Agent showed. It stands at the end of the request, so that asking again finds the same thing. */
data class Pick(val name: String, val shop: String, val price: Int?) {
    override fun toString() = "Take \"${plain(name)}\"" + (if (shop.isEmpty()) "" else " from \"${plain(shop)}\"") + price?.let { " at $it" }.orEmpty()

    companion object {
        private val WAY = Regex("\\.? ?Take \"([^\"]+)\"(?: from \"([^\"]+)\")?(?: at (\\d+))?$")
        private fun plain(s: String) = s.replace('"', '\'')
        fun of(goal: String): Pick? = WAY.find(goal)?.groupValues?.let { (_, name, shop, price) -> Pick(name, shop, price.toIntOrNull()) }
        /** The [goal] as it was before the choice. */
        fun without(goal: String) = goal.replace(WAY, "")
    }
}

/** How a task ended, and what the user gets back. */
sealed interface Outcome {
    val text: String

    /** Nothing is left to do. */
    data class Answer(override val text: String) : Outcome
    /** The app itself is the result, or the last tap in it is the user's: [button] is that tap, empty when there is none. */
    data class HandOff(override val text: String, val button: String = "") : Outcome
    data class Question(override val text: String) : Outcome {
        /** The user's own word for a place that Agent doesn't know, such as "school". The answer to it is worth remembering. */
        val place: String? get() = PLACE.find(text)?.groupValues?.get(1)

        /** The [goal] with the [answer] in it. */
        fun answered(goal: String, answer: String): String {
            val word = place?.let { Regex("(?<![\\p{L}\\p{N}])${Regex.escape(it)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).findAll(goal).lastOrNull() }
            return if (word == null) "$goal. $answer" else goal.replaceRange(word.range, answer)
        }

        /** What "About you" gets when the user wants it remembered. */
        fun remembered(answer: String) = place?.let { "$it: $answer" } ?: "${text.removePrefix(NEEDS)} → $answer"
    }
    data class Failed(override val text: String) : Outcome

    companion object {
        /** The user stopped it, so nothing went wrong. */
        val STOPPED = Failed("Stopped.")
        private const val NEEDS = "I need you: "
        private val PLACE = Regex("^${NEEDS}Which place is \"(.+?)\"\\?")
        private val BUTTON = Regex("Tap \"(.+)\" yourself\\.$", RegexOption.MULTILINE)

        /** From the sentence that a task ends with, see [Plan.summary]. */
        fun of(text: String): Outcome = when {
            text.startsWith("Ready: ") -> HandOff(text, BUTTON.find(text)?.groupValues?.get(1).orEmpty())
            text.startsWith("Done") -> HandOff(text)
            text.startsWith(NEEDS) -> Question(text)
            text.startsWith("Answer: ") -> Answer(text.removePrefix("Answer: "))
            text.startsWith("Watching ") -> Answer(text)
            else -> Failed(text)
        }
    }
}

/** Everything the notification and Agent's own screen show about the running or last task. */
data class Work(
    val goal: String = "",
    /** The app's name as the user knows it. */
    val app: String = "",
    val route: Route = Route.REAL,
    /** Short and without private details such as addresses: the notification shows them. The last one is running until [outcome] is set. */
    val steps: List<String> = emptyList(),
    /** The steps the model works by, and the one it is at, from 1. Empty until it has a plan. */
    val plan: List<String> = emptyList(),
    val at: Int = 0,
    val options: List<Option> = emptyList(),
    val outcome: Outcome? = null,
    /** An app function that waits for the user's yes, with the arguments it would run with. */
    val ask: String? = null,
    /** The finished app still waits on the hidden display, until the user opens it. */
    val parked: Boolean = false,
    /** The outcome is in Gemini's own words, which come with Markdown. Text from an app or from Agent itself keeps its signs. */
    val markdown: Boolean = false,
    /** Under what [Trails] remembers the way that Agent took, or empty. */
    val trail: String = "",
    /** The [goal] holds something that was only on this phone, such as a name from the calendar, so Gemini never works on it. */
    val local: Boolean = false,
    /** Tells one run from another with the same [goal]. 0 for one that is only read back from a file. */
    val began: Long = 0,
) {
    /** Whether the signs in the [outcome] are Markdown. What Agent leaves for the user to do is always its own sentence. */
    val formatted get() = markdown && (outcome is Outcome.Answer || outcome is Outcome.Failed)

    companion object {
        private val mutable = MutableStateFlow(Work())
        /** Only `TaskService` changes it. */
        val now: StateFlow<Work> = mutable.asStateFlow()
        fun update(change: (Work) -> Work) { mutable.value = change(mutable.value) }
    }
}

/** One thing Agent did in an app, by the words on the screen, so it can be repeated on another screen. */
sealed interface Act {
    data class Tap(val label: String) : Act
    data class Type(val field: String, val text: String) : Act
    data object Down : Act
    data object Up : Act
    data object Back : Act
}
