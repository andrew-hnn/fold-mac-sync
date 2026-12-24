package io.github.andrewhnn.agent.task

import io.github.andrewhnn.agent.IPhoneService
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/**
 * Walks a small model through a task. Code knows what comes next and what is still missing. The model only says where it is
 * and which line fits one question, each time without memory of earlier screens. An order and a ride have the steps that any
 * app for them has. For every other goal the model wrote the steps itself, into the plan's form. Nothing here names an app. [ask] is the model: rules and situation in, JSON out.
 */
class Walk(private val plan: Plan, private val ask: (rules: String, situation: String) -> String, private val say: (String) -> Unit) {
    sealed interface Move {
        data class Tap(val item: Screen.Item) : Move
        data class Type(val item: Screen.Item, val text: String) : Move
        data object Scroll : Move
        data object Back : Move
        data class End(val message: String) : Move
    }

    /** Lines that did nothing on this screen, or were tapped twice in this task. Offering them again only leads to circles. */
    private val dead = mutableSetOf<String>()
    private val taps = mutableMapOf<String, Int>()
    private var scrolls = 0
    private var backs = 0
    private var note = ""

    suspend fun run(app: String, phone: IPhoneService): String {
        var before = ""
        var last: Move? = null
        var same = 0
        for (step in 1..MAX_STEPS) {
            val screen = phone.look(app, say) ?: return if (phone.alive()) "I couldn't read the screen." else LOST
            if (screen.app != app) return "Stopped, because another app came to the front."
            Guard.stop(screen)?.let { return it }
            val now = screen.outline()
            if (now == before) {
                (last as? Move.Tap)?.let { dead += it.item.label }
                if (++same == 3) return stuck("nothing changes any more")
            } else { same = 0; dead.clear() }
            before = now
            val t0 = System.currentTimeMillis()
            val move = choose(screen)
            say("Step $step: ${name(move)}, chosen in ${System.currentTimeMillis() - t0} ms")
            when (move) {
                is Move.Tap -> phone.tap(move.item.x, move.item.y)
                is Move.Type -> if (!phone.type(move.item.x, move.item.y, move.text)) phone.tap(move.item.x, move.item.y)
                Move.Scroll -> phone.scroll(screen, 0.7, 0.3)
                Move.Back -> phone.key(KEY_BACK)
                is Move.End -> return move.message
            }
            last = move
            delay(SETTLE_MS)
        }
        return stuck("this takes too many steps")
    }

    /** What to do on [screen]. Changes only what this walk remembers, so saved screens can be tried without an app. */
    fun choose(screen: Screen): Move {
        val move = when (plan.kind) {
            Plan.Kind.RIDE -> ride(screen)
            Plan.Kind.ORDER -> order(screen)
            Plan.Kind.OTHER -> other(screen)
        }
        if (move is Move.Tap) taps.merge(move.item.label, 1, Int::plus)
        return move
    }

    fun name(move: Move) = when (move) {
        is Move.Tap -> "tap \"${move.item.label}\""
        is Move.Type -> "type \"${move.text}\""
        is Move.End -> "end"
        else -> move.toString()
    }

    // A ride

    private val vehicle = if (want("vehicle").contains("car")) "car" else "motorbike"
    private val tier = want("tier")
    private var saved = false
    private var recent = false
    private var typed = false
    private var from = "request"
    private var chosen: String? = null
    private var better: String? = null

    private fun ride(s: Screen): Move {
        if (s.items.any { Guard.last(it, s) }) return rides(s)
        return when (page(s, RIDE_PAGES)) {
            "popup" -> tap(s, CLOSE)
            "home" -> tap(s, "Which line opens the service for $vehicle rides?")
            "start" -> tap(s, "Which line is where the user enters the place to go to?")
            "places" -> place(s)
            "pickup" -> tap(s, "Which line keeps the pickup point shown here and goes on?")
            else -> null
        } ?: lost(s)
    }

    private fun place(s: Screen): Move? {
        val to = want("destination").ifEmpty { return Move.End("I need you: Where do you want to go?") }
        s.items.firstOrNull { !it.field && plain(it.label.substringBefore(',')) == plain(to) && fresh(it) }?.let { from = if (saved) "saved" else "request"; return Move.Tap(it) }
        if (plain(to) !in PERSONAL) {
            val field = s.items.firstOrNull { it.field }
            if (!typed && field != null) { typed = true; return Move.Type(field, to) }
            return pick(s.items.filter { !it.field }, "Which line is the place \"$to\"? Take the one whose name matches best.", s)?.let { Move.Tap(it) }
        }
        // Only the user knows which place this is, so a search would find someone else's school.
        if (!saved) { saved = true; tap(s, "Which line opens the user's saved places?")?.let { return it } }
        if (!recent) { recent = true; tap(s, "Which line opens the places the user went to recently?")?.let { return it } }
        val guess = pick(s.items, "The user calls a place \"$to\". Which line is clearly that place? Use 0 when several lines could be it.", s)
            ?: return Move.End("I need you: Which place is \"$to\"? Save it in the app under that name, or write it in About you.")
        from = "recent"
        note = "took a recent place for \"$to\""
        return Move.Tap(guess)
    }

    /** The list of rides, with the button that books one. */
    private fun rides(s: Screen): Move {
        val name = chosen
        if (name == null) {
            val offers = s.items.filter { !it.field && !Guard.last(it, s) && Plan.prices(it.label).isNotEmpty() }
            val fit = pickAll(offers, "Which lines are $vehicle rides? Leave out rides in any other vehicle.")
            val row = when {
                fit.isEmpty() -> null
                tier == "cheapest" -> fit.minBy { Plan.prices(it.label).first() }
                tier == "premium" -> pick(fit, "Which line is a better version than the standard $vehicle ride, such as premium or plus?")?.also { better = "" } ?: standard(fit)
                else -> standard(fit)
            } ?: return if (scrolls++ < 2) Move.Scroll else Move.End("I need you: I can't find a fitting $vehicle ride. Which one do you want?")
            chosen = head(row)
            // Tapping a ride that is selected already can open its details.
            if (!row.on) return Move.Tap(row)
            return rides(s)
        }
        val row = s.items.firstOrNull { head(it) == name && Plan.prices(it.label).isNotEmpty() }
        // Some apps show which ride is selected. Then it has to be this one, or the last tap would book another.
        if (row != null && !row.on && better.isNullOrEmpty() && s.items.any { it.on && it != row && Plan.prices(it.label).isNotEmpty() }) return if (fresh(row)) Move.Tap(row) else stuckAt("the list of rides")
        if (tier == "premium" && better == null) {
            // The better version can be a choice inside the standard ride.
            val option = pick(s.items.filter { it != row && !it.field && (Plan.prices(it.label).isEmpty() || plain(it.label).contains("plus")) && !Guard.last(it, s) },
                "Which line switches the chosen $vehicle ride to a better version, such as premium or plus?", s)
                ?: return Move.End("I need you: There is no premium $vehicle ride here. Take \"${row?.label ?: name}\"?")
            better = head(option)
            return Move.Tap(option)
        }
        if (row == null) return if (scrolls++ < 2) Move.Scroll else stuckAt("the list of rides")
        return hand(s, JSONObject().put("destination", want("destination")).put("place_from", from)
            .put("choice", listOf(first(row), better.orEmpty()).filter { it.isNotEmpty() }.joinToString(" "))
            .put("price", Plan.prices(row.label).first()).put("minutes", minutes(row.label) ?: 0))
    }

    private fun standard(rows: List<Screen.Item>) = rows.singleOrNull() ?: pick(rows, "Which line is the standard, ordinary $vehicle ride? Not a saver, a premium or a shared one.")

    // An order

    private val options = list("options").toMutableList()
    private var found: Screen.Item? = null

    private fun order(s: Screen): Move {
        val item = want("item").ifEmpty { return Move.End("I need you: What do you want to order?") }
        if (s.items.any { Guard.last(it, s) }) return ordering(s)
        val field = s.items.firstOrNull { it.field }
        return when (page(s, ORDER_PAGES)) {
            "popup" -> tap(s, CLOSE)
            "home" -> tap(s, "Which line opens ordering food and drinks?")
            "search" ->
                if (!typed && field != null) { typed = true; Move.Type(field, listOf(item, want("shop")).filter { it.isNotEmpty() }.joinToString(" ")) }
                else tap(s, "Which line starts a search for food?")
            "list" -> {
                val most = plan.maxPrice()
                val rows = s.items.filter { i -> !i.field && (most == null || Plan.prices(i.label).firstOrNull().let { it == null || it <= most }) }
                val shop = want("shop").let { if (it.isEmpty()) "" else " from $it" }
                pick(rows, "Which line is \"$item\"$shop, or the shop that sells it? The item itself, not a set, and not a filter or a heading.", s)
                    ?.let { found = it; Move.Tap(it) } ?: if (scrolls++ < 3) Move.Scroll else null
            }
            else -> null
        } ?: lost(s)
    }

    /** The page of one item, with the button that adds it to the basket. */
    private fun ordering(s: Screen): Move {
        while (options.isNotEmpty()) {
            val option = options.removeAt(0)
            pick(s.items.filter { !it.field && !it.on && !Guard.last(it, s) }, "Which line selects \"$option\"? Use 0 when the page doesn't offer it.", s)?.let { return Move.Tap(it) }
            note += (if (note.isEmpty()) "" else ", ") + "check \"$option\""
        }
        plan.filled.optString("quantity").toIntOrNull()?.takeIf { it > 1 }?.let { note += (if (note.isEmpty()) "" else ", ") + "set the quantity to $it" }
        val button = button(s)
        return hand(s, JSONObject().put("choice", found?.let(::first) ?: want("item")).put("shop", want("shop"))
            .put("price", Plan.prices(button.label).firstOrNull() ?: found?.let { Plan.prices(it.label).firstOrNull() } ?: 0)
            .put("minutes", found?.let { minutes(it.label) } ?: 0))
    }

    // Anything else

    private val steps = list("steps")
    private var at = 0
    private var lastTap = ""

    private fun other(s: Screen): Move {
        if (steps.isEmpty()) return Move.End(stuck("I couldn't work out the steps"))
        // Steps that are done aren't offered again, so it can only stay or go on.
        val left = steps.drop(at).mapIndexed { i, step -> "${at + i + 1}: $step" }.joinToString("\n")
        val answer = Plan.json(ask("""You follow a list of steps in a phone app and say which one comes next. You see the lines on its screen.
Reply with one JSON object and nothing else: {"next": <the number of the next step, "popup" or "done">}
popup: an advert, an offer or a notice on top has to be closed first.
done: the screen already shows this: ${want("outcome")}""",
            "Steps:\n$left\n\nLast tap: ${lastTap.ifEmpty { "none yet" }}\n\nLines:\n${s.text(dead, 2_500)}\n\nWhat comes next?"))?.optString("next").orEmpty().trim().lowercase()
        say("Next: $answer")
        if (answer == "popup") tap(s, CLOSE)?.let { return it }
        if (answer == "done") return Move.End("Done: ${want("outcome")}")
        // One step further at most: a small model likes to skip ahead.
        answer.toIntOrNull()?.let { at = (it - 1).coerceIn(at, minOf(at + 1, steps.lastIndex)) }
        val step = steps[at]
        val line = pick(s.items.filter { !Guard.never(it, s) }, "Which line is the one for this step: $step?")
            ?: return if (scrolls++ < 3) Move.Scroll else lost(s)
        if (Guard.last(line, s)) return Move.End("Ready: ${s.items.firstOrNull { !it.field && it != line }?.let(::first).orEmpty()}. Tap \"${line.label}\" yourself.")
        lastTap = line.label
        if (!line.field) return Move.Tap(line)
        val text = Plan.json(ask("You fill in a text field in a phone app. Reply with one JSON object and nothing else: {\"text\": <what to type>}",
            "Goal: ${want("outcome")}\nStep: $step\nField: ${line.label}"))?.optString("text").orEmpty().trim()
        return if (text.isEmpty()) Move.Tap(line) else Move.Type(line, text)
    }

    // Questions

    private fun page(s: Screen, pages: String): String {
        val answer = ask("""You say which kind of page a phone app is showing. You see the lines on its screen.
Reply with one JSON object and nothing else: {"page": <one of the names below>}
$pages""", "Lines:\n${s.text(dead, 2_500)}\n\nWhich page is it?")
        return Plan.json(answer)?.optString("page").orEmpty().trim().lowercase().also { say("Page: $it") }
    }

    private fun tap(s: Screen, question: String): Move? = pick(s, question)?.let { Move.Tap(it) }
    private fun pick(s: Screen, question: String) = pick(s.items, question, s)

    private fun pick(items: List<Screen.Item>, question: String, s: Screen? = null): Screen.Item? {
        val lines = items.filter { fresh(it) && (s == null || !Guard.never(it, s) && !Guard.last(it, s)) }
        if (lines.isEmpty()) return null
        val answer = ask("""You help with one step in a phone app. You see lines from its screen, each with a number in brackets.
Answer the question with one JSON object and nothing else: {"id": <the number of the line>}
Use 0 when no line fits. A wrong line is worse than 0.""", "Lines:\n${text(lines)}\n\n$question")
        val id = Regex("\\d+").find(Plan.json(answer)?.optString("id") ?: answer)?.value?.toIntOrNull()
        return lines.firstOrNull { it.id == id }
    }

    private fun pickAll(items: List<Screen.Item>, question: String): List<Screen.Item> {
        if (items.isEmpty()) return items
        val answer = ask("""You sort lines from a phone app's screen. Each has a number in brackets.
Answer the question with one JSON object and nothing else: {"ids": [<the numbers of all lines that fit>]}""", "Lines:\n${text(items)}\n\n$question")
        val ids = Regex("\\d+").findAll(answer).mapNotNull { it.value.toIntOrNull() }.toSet()
        return items.filter { it.id in ids }
    }

    private fun text(items: List<Screen.Item>) = items.joinToString("\n") { "[${it.id}] " + (if (it.field) "text field: " else "") + it.label + if (it.on) " (selected)" else "" }.take(4_000)
    private fun fresh(i: Screen.Item) = i.label !in dead && taps.getOrDefault(i.label, 0) < 2

    // The end

    private fun hand(s: Screen, r: JSONObject): Move {
        r.put("status", "ready").put("button", button(s).id).put("note", note)
        return Move.End(plan.problem(r, s)?.let { "I need you: $it" } ?: plan.summary(r, s))
    }

    /** The button for the last tap. Others beside it can be other ways to book. */
    private fun button(s: Screen) = s.items.filter { Guard.last(it, s) }.let { all -> all.firstOrNull { Regex("(?i)^(?:book|đặt|add|thêm)(?![\\p{L}])").containsMatchIn(it.label) } ?: all.first() }

    private fun lost(s: Screen): Move = when {
        s.items.size < 3 -> Move.Scroll
        backs++ < 2 -> Move.Back
        else -> stuckAt("this page")
    }

    private fun stuckAt(where: String) = Move.End(stuck("I don't know how to go on from $where"))
    private fun stuck(why: String) = "I got stuck: $why. Gemini may manage it."

    private fun list(name: String): List<String> = plan.filled.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.optString(it).trim() } }.orEmpty().filter { it.isNotEmpty() }
    private fun want(name: String) = plan.filled.optString(name).trim().let { if (it == "null") "" else it }
    private fun first(i: Screen.Item) = i.label.substringBefore(',').trim()
    private fun head(i: Screen.Item) = plain(first(i))
    private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().trim()
    /** The later end of "25-35 mins". */
    private fun minutes(label: String) = Regex("(\\d+) ?(?:mins?|minutes?|phút)", RegexOption.IGNORE_CASE).find(label)?.groupValues?.get(1)?.toIntOrNull()

    companion object {
        private const val MAX_STEPS = 18
        private const val SETTLE_MS = 1_500L
        private const val KEY_BACK = 4
        private const val CLOSE = "Which line closes this without accepting or opening anything?"
        private val PERSONAL = setOf("trường", "trường học", "trường tôi", "trường mình", "nhà", "nhà tôi", "nhà mình", "công ty", "cơ quan", "chỗ làm", "văn phòng",
            "school", "my school", "home", "my home", "work", "my work", "office", "my office")

        private const val POPUP = "- popup: an advert, an offer or a notice on top that has to be closed first."
        private const val RIDE_PAGES = """$POPUP
- home: the start page of the whole app, with many different services.
- start: the page for rides, before a place to go to was entered.
- places: places to choose from, or a text field to search for a place.
- pickup: asks to confirm where the driver picks the user up.
- other: none of these."""
        private const val ORDER_PAGES = """$POPUP
- home: the start page of the whole app, with many different services.
- search: the start page for food or a page to search it, before any results.
- list: dishes, drinks or shops to choose from, or the menu of one shop.
- other: none of these."""
    }
}
