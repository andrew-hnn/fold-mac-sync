package io.github.andrewhnn.agent.task

import kotlinx.coroutines.delay
import java.text.Normalizer
import java.util.Locale

/**
 * Repeats what Agent did in [app] on another screen, for when the app lost its place while moving there. It finds each line by
 * its words and ignores the numbers, because prices and waits change. It never does the last tap, and stops when unsure,
 * because a wrong tap is worse than leaving the rest to the user.
 */
class Replay(
    private val acts: List<Act>,
    private val app: String,
    private val hands: Hands,
    private val say: (String) -> Unit,
    /** The kind of task that did it, which has the same limits here. */
    private val kind: Plan.Kind = Plan.Kind.OTHER,
    private val settleMs: Long = SETTLE_MS,
) {
    private class Stop(message: String) : Exception(message)

    /** Null when every step worked, else a sentence for the user. */
    suspend fun run(): String? = try {
        if (acts.isEmpty()) throw Stop("I don't have the steps to repeat, so please check the app.")
        for (act in acts) perform(act)
        settle()
        null
    } catch (e: Stop) {
        e.message
    }

    private suspend fun perform(act: Act) {
        when (act) {
            is Act.Tap -> {
                val lines = { s: Screen -> match(act.label, s.items.filter { !it.field }.ifEmpty { s.items }) }
                // An advert that was closed the first time may not come back.
                if (Guard.closes(act.label) && lines(look()).isEmpty()) return
                val (screen, item) = find("\"${act.label}\"", lines)
                if (!Guard.taps(item, screen, kind)) throw Stop("I stopped at \"${item.label}\". That tap is yours.")
                say("Tapping \"${item.label}\" again")
                hands.tap(item.x, item.y)
            }
            is Act.Type -> {
                val (_, field) = find("the field \"${act.field}\"") { s ->
                    val fields = s.items.filter { it.field }
                    // An empty field and a filled one read differently, so a lone field is taken for the one, unless it says that it is for something else.
                    match(act.field, fields).ifEmpty { fields.takeIf { it.size == 1 && (it[0].label.isBlank() || act.text in it[0].label || act.field.isBlank() || Guard.searches(it[0])) }.orEmpty() }
                }
                if (!Guard.types(field, kind)) throw Stop("I stopped at \"${field.label}\". Only you write there.")
                say("Typing again")
                if (!hands.type(field.x, field.y, act.text, Guard.enters(field, kind))) {
                    hands.tap(field.x, field.y)
                    delay(settleMs)
                    if (!hands.type(field.x, field.y, act.text, Guard.enters(field, kind))) throw Stop("The app didn't take the text. Please type it yourself.")
                }
            }
            Act.Down -> look().let { hands.scroll(it, 0.7, 0.3) }
            Act.Up -> look().let { hands.scroll(it, 0.3, 0.7) }
            Act.Back -> { look(); hands.key(KEY_BACK) }
        }
        delay(settleMs)
    }

    /** The screen of [app], checked by [Guard] before anything is done on it. */
    private suspend fun look(): Screen {
        repeat(TRIES) {
            val screen = hands.look(app, say) ?: throw Stop(if (hands.alive()) "I couldn't read the screen." else LOST)
            if (screen.app == app) {
                Guard.stop(screen)?.let { throw Stop(it) }
                return screen
            }
            delay(settleMs)
        }
        throw Stop("Another app came to the front, so I stopped.")
    }

    /** Waits for the screen that has the line, because a screen fills in bit by bit. */
    private suspend fun find(what: String, lines: (Screen) -> List<Screen.Item>): Pair<Screen, Screen.Item> {
        var found = emptyList<Screen.Item>()
        for (attempt in 1..TRIES) {
            val screen = look()
            found = lines(screen)
            if (found.size == 1) return screen to found[0]
            if (attempt < TRIES) delay(settleMs)
        }
        throw Stop(if (found.isEmpty()) "I can't find $what any more, so I stopped there." else "There is more than one $what now, so I stopped there.")
    }

    /** The caller reads the last screen for its price, and the button for the last tap can come later than the rest of it. */
    private suspend fun settle() {
        for (attempt in 1..TRIES) {
            val screen = look()
            if (screen.items.any { Guard.last(it, screen) } || attempt == TRIES) return
            delay(settleMs)
        }
    }

    companion object {
        private const val TRIES = 5
        private const val SETTLE_MS = 1_500L
        private const val KEY_BACK = 4

        /** How [chosen]'s price on [screen] differs from the one the user was told. Null when it doesn't or can't be compared. */
        fun priceChange(chosen: Option?, screen: Screen): String? {
            val old = Plan.price(chosen?.detail.orEmpty()) ?: return null
            val row = screen.items.singleOrNull { name(it.label) == name(chosen!!.name) && Plan.price(it.label) != null }
            // An order's page has the whole price on its button.
            val now = row?.let { Plan.price(it.label) }
                ?: screen.items.filter { Guard.last(it, screen) }.firstNotNullOfOrNull { Plan.price(it.label) }
                ?: return null
            if (now == old) return null
            return "The price changed from ${money(old)} to ${money(now)}, ${money(kotlin.math.abs(now - old))} ${if (now > old) "more" else "less"}."
        }

        /** The lines that are [label], by the closest way that finds any: as written, without numbers, then by name alone. */
        fun match(label: String, items: List<Screen.Item>): List<Screen.Item> =
            items.filter { it.label == label }
                .ifEmpty { items.filter { words(it.label) == words(label) } }
                // A row with a price can gain or lose an old price or a badge. Its name stays.
                .ifEmpty { if (label.any(Char::isDigit)) items.filter { it.label.any(Char::isDigit) && name(it.label) == name(label) } else emptyList() }

        private fun words(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().replace(NUMBER, "#").trim()

        /** The first part of a row that has a letter. A price or a rank can stand before the name. */
        private fun name(label: String) = label.split(", ").let { parts -> parts.firstOrNull { p -> p.any(Char::isLetter) } ?: parts.first() }.let(::words)

        private fun money(n: Int) = "%,d₫".format(Locale.ROOT, n)

        private val NUMBER = Regex("\\d+(?:[.,:]\\d+)*")
    }
}
