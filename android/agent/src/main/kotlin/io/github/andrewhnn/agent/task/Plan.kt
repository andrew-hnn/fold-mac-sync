package io.github.andrewhnn.agent.task

import org.json.JSONObject
import java.text.Normalizer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One task, in the order a model works on it: it names the [kind] of task, fills in [form] from the goal, works by [rules], and
 * ends with [result]. It sees nothing about a kind before it has chosen one, because rules for other kinds leak into its choices.
 * Code compares the result with the form and the screen, see [problem].
 */
class Plan(val kind: Kind, val goal: String) {
    enum class Kind { ORDER, RIDE, LOOKUP, OTHER }

    /** What the goal asks for, as the model understood it. */
    var filled = JSONObject()

    /** The steps in short, one for each of [rules]' numbers, or the list that has to be true at the end, see [Wish]. The notification shows them. */
    val steps: List<String> get() = when (kind) {
        Kind.RIDE -> listOf("Set the destination", "Keep the pickup point", "Compare the rides", "Check price and wait", "Select the ride")
        Kind.ORDER -> listOf("Search", "Choose the item", "Choose the options", "Check the whole price", "Ready to add")
        Kind.LOOKUP, Kind.OTHER -> wish.steps
    }

    /** What has to be true at the end of a look-up or any other goal that has no steps of its own. */
    val wish: Wish get() = Wish.of(filled, goal, kind == Kind.LOOKUP)

    /** The step being worked on, from 1. It never goes back, so that the bar doesn't either. */
    var at = 0
        set(value) {
            val next = value.coerceIn(field, maxOf(field, steps.size))
            if (next != field) { field = next; onStep(this) }
        }
    var onStep: (Plan) -> Unit = {}

    val form = when (kind) {
        Kind.RIDE -> """- destination (text): where to, in the user's own words.
- vehicle (text): bike or car.
- tier (text): normal, premium or cheapest. For another kind of ride, the user's own words.
- max_price (number): the most it may cost, in whole đồng.
- max_minutes (number): the longest wait for the driver, in minutes."""
        Kind.ORDER -> """- item (text): what to buy, such as "cà phê sữa đá". The shop and the limits have fields of their own.
- options (list of texts): how it should be made, in words from the goal, such as "ít đường".
- quantity (number): 1 when the goal gives none.
- shop (text): the shop that makes it, when the user names one. Empty for the name of an app, such as Grab.
- max_price (number): the most it may cost, in whole đồng.
- max_minutes (number): the longest delivery time, in minutes."""
        Kind.LOOKUP, Kind.OTHER -> Wish.FORM
    }

    /** [form] as a schema. A ride and an order leave out what the user didn't say, so that nothing gets made up. */
    val shape = when (kind) {
        Kind.RIDE -> Shape.some("destination" to Shape.TEXT, "vehicle" to Shape.names(listOf("bike", "car")), "tier" to Shape.TEXT, "max_price" to Shape.NUMBER, "max_minutes" to Shape.NUMBER)
        Kind.ORDER -> Shape.some("item" to Shape.TEXT, "options" to Shape.TEXTS, "quantity" to Shape.NUMBER, "shop" to Shape.TEXT, "max_price" to Shape.NUMBER, "max_minutes" to Shape.NUMBER)
        Kind.LOOKUP, Kind.OTHER -> Wish.SHAPE
    }

    val rules = when (kind) {
        Kind.RIDE -> """1. Set the destination first. A place with a name of its own, such as a mall, goes into the search field. For a word such as home or school, use what the user told you about themselves, then a place saved in the app under that name, before you search. When the saved one is over 30 km away and a recent place fits too, take the recent one and say so in the note. Without a saved one, take a recent place only if it is the one that clearly fits. If several fit or none does, finish with a question.
2. Keep the pickup point the app proposes, for a ride now. Never write to the driver.
3. Know every ride before you choose: read_all shows the whole list, and some choices are hidden until you tap a ride that is selected already. Stay with the vehicle in the form. Normal is the standard kind. Premium is a better version of the same vehicle, often hidden inside the standard kind. Cheapest is the lowest price for that vehicle.
4. Check the price and the wait against the form. If nothing fits, finish with a question.
5. Select the ride. When the button that books it is on the screen, finish as ready with that button."""
        Kind.ORDER -> """1. Search for the item, and for the shop if the form has one.
2. Choose the item itself, not a set or something that only sounds like it. Check its price and delivery time against the form. If nothing fits, finish with a question.
3. Open the item and choose the options in the form. For a choice the app requires and the form leaves open, keep what is selected, or take the plainest, and say so in the note.
4. Set the quantity. The price of the whole must still fit the form.
5. When the button that adds it to the basket is on the screen, finish as ready with that button. Leave the baskets that are already there alone."""
        Kind.LOOKUP -> """1. Go to the page that shows what is wanted about the thing in the form, one page at a time.
2. Only look. Change nothing, switch nothing on or off, send nothing, and type only to search.
3. Check that the page is about the day and the things in the question. It is now ${now()}.
4. Read the whole page, then finish as done with the answer. When the app doesn't show it, finish with a question."""
        Kind.OTHER -> """1. Check the first screen before the first tap. When the thing in the form is as wanted already, finish as done.
2. Find the thing by its name. Then set each of the details, and keep everything else as the app has it.
3. The tap that installs, sends, posts, buys, books, deletes or changes a setting is the user's: finish as ready with that button.
4. When the screen shows that the thing is as wanted, finish as done."""
    }

    val result = """- status (text): ready when only the user's last tap is left, done when nothing is left, ask when the user must decide something, failed when it can't be done.
- button (number): for ready, the id of the button for that last tap.
""" + when (kind) {
        Kind.RIDE -> """- destination (text): as the app shows it.
- place_from (text): request, profile, saved or recent.
- found (list of texts): every ride for that vehicle that you compared, each as "name, price".
- choice (text): the kind of ride, as the app shows it.
- price (number): in whole đồng, as shown now.
- minutes (number): the wait, as shown now.
"""
        Kind.ORDER -> """- choice (text): the item, as the app shows it.
- found (list of texts): the items you compared, each as "name, price".
- shop (text): as the app shows it.
- options (list of texts): what is selected.
- price (number): for the whole, in whole đồng, as shown now.
- minutes (number): the delivery time, as shown.
"""
        Kind.LOOKUP -> "- answer (text): everything the question asks for, in the language of the goal. Only what the app shows.\n"
        Kind.OTHER -> "- choice (text): what you chose, as the app shows it.\n"
    } + """- question (text): for ask, one question with the choices you found. For failed, the reason.
- note (text): what you assumed, in a few words."""

    /** Lines of "About you" that the form may use besides the goal. */
    var told = emptyList<String>()
        private set

    /** The goal with the lines that fit this kind of task. What code fills in by itself isn't shown. */
    private fun with(about: List<About>): String {
        told = about.filter { kind in it.type.kinds && kind != Kind.RIDE && (kind == Kind.ORDER || About.needed(it.line, goal)) }.map { it.line }
        return Pick.without(goal).let { said -> if (told.isEmpty()) said else "$said\n\nWhat the user told you about themselves, for what the goal leaves open:\n${told.joinToString("\n")}" }
    }

    /** Has the model fill in [form]. */
    fun fill(ask: Ask, about: List<About> = emptyList()) {
        json(ask("Turn a request into a form. $HOW_TO_FILL\n$form\nShape: one object with these fields", with(about), shape))?.let { filled = it }
    }

    private val limit = limit(goal)
    fun maxPrice(): Int? = limit ?: said("max_price")

    /** A limit from the form counts only if its number is in the goal, because a small model makes limits up. */
    private fun said(name: String) = number(filled, name)?.takeIf { n -> Regex("\\d+(?:[.,]\\d{3})*").findAll(goal).any { m -> m.value.filter { it.isDigit() }.toIntOrNull().let { it == n || it?.times(1_000) == n } } }

    /** normal, premium or cheapest, or the user's own words. Read from the goal first, because a model keeps the language of the goal. */
    val tier: String get() = listOf(goal, text(filled, "tier")).firstNotNullOfOrNull { said ->
        val words = Normalizer.normalize(said, Normalizer.Form.NFC)
        TIERS.entries.firstOrNull { it.value.containsMatchIn(words) }?.key
    } ?: text(filled, "tier")

    /** Why [r] can't stand, or null. A price limit in the goal is read by code, because a model can overlook it. */
    fun problem(r: JSONObject, screen: Screen): String? {
        if (r.optString("status") !in listOf("ready", "done", "ask", "failed")) return "The status must be ready, done, ask or failed."
        if (r.optString("status") == "ask" && r.optString("question").isBlank()) return "Put your question in the result."
        if (kind == Kind.LOOKUP) return when (r.optString("status")) {
            "ready" -> "Nothing is tapped for this goal. Finish as done with the answer."
            "done" -> "Give the answer.".takeIf { text(r, "answer").isEmpty() }
            else -> null
        }
        if (r.optString("status") == "done" && (kind == Kind.RIDE || kind == Kind.ORDER)) return "The last tap is the user's, so finish as ready with that button."
        if (r.optString("status") == "done" && kind == Kind.OTHER) {
            wish.switch(screen)?.takeIf { wish.on != null && it.on != wish.on }?.let { return "\"${it.label}\" isn't as wanted yet. That switch is the user's tap, so finish as ready with it." }
            if (wish.on != null && wish.switch(screen) != null || wish.shown(screen) != null || Walk.opens(goal) && screen.items.any { !it.target && Wish.same(it.label, wish.thing) }) return null
            return "The screen doesn't show that the goal is reached. When one tap of the user is left, finish as ready with it. Otherwise finish as ask, and say what to check."
        }
        if (r.optString("status") != "ready") return null
        val button = number(r, "button")?.let(screen::item) ?: return "Give the id of the button for the last tap, from the newest screen."
        if (!Guard.last(button, screen, kind)) return "\"${button.label}\" isn't the last tap. Go on until that button is on the screen."
        if (kind == Kind.OTHER) return null
        val price = number(r, "price") ?: return "Give the price that the screen shows."
        val shown = screen.items.flatMap { prices(it.label) }
        if (price !in shown) return "The screen doesn't show the price $price."
        // The price on the button counts the options and the quantity.
        val real = price(button.label) ?: price
        maxPrice()?.let { if (real > it) return "This costs $real, and the goal allows at most $it. Choose something else, or finish with a question." }
        val most = said("max_minutes")
        val minutes = number(r, "minutes")
        if (most != null && minutes == null) return "The goal has a time limit. Give the minutes that the screen shows."
        if (most != null && minutes!! > most) return "This takes $minutes minutes, and the goal allows at most $most. Choose something else, or finish with a question."
        return null
    }

    /** What the user reads at the end. */
    fun summary(r: JSONObject, screen: Screen): String {
        val note = text(r, "note").trimEnd('.').let { if (it.isEmpty()) "" else " ($it)" }
        return when (r.optString("status")) {
            "ask" -> "I need you: ${text(r, "question")}$note"
            "failed" -> "That didn't work: ${text(r, "question")}$note"
            "done" -> if (kind == Kind.LOOKUP) "Answer: ${text(r, "answer")}$note" else "Done.$note"
            else -> {
                val found = listOf(text(r, "choice"), text(r, "destination").let { if (it.isEmpty()) "" else "to $it" }, text(r, "shop"), text(r, "options").trim('[', ']').replace("\"", ""),
                    number(r, "price")?.let { "%,d₫".format(java.util.Locale.ROOT, it) }.orEmpty(), number(r, "minutes")?.let { "$it min" }.orEmpty())
                "Ready: ${found.filter { it.isNotEmpty() }.joinToString(", ")}$note. Tap \"${number(r, "button")?.let(screen::item)?.label}\" yourself."
            }
        }
    }

    companion object {
        const val KINDS = "- ride: a person is taken somewhere.\n- order: food, drinks or goods are bought.\n- lookup: the user wants to know something that an app shows, such as a schedule, a balance or the weather.\n- other: everything else, such as changing a setting, and unclear requests."
        private val NOUN = Regex("^(?:my |the )?(?:latest|last|newest|most recent|recent|current|upcoming|today['’]s|tomorrow['’]s)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        /** Whether [goal] is a question, by its words. "Can you ..." is a polite request. */
        fun asks(goal: String) = QUESTION.containsMatchIn(goal.trim())
        private val QUESTION = Regex("^(?:is|are|am|was|were|does|did|has|what|which|who|whose|why|where|how|(?:do|have|when|will) (?:i|we|you|they|my|the|is|are|was|were|does|do|did|will))(?:['’]s|['’]re)?(?![\\p{L}])|(?<![\\p{L}])(?<!được )(?:không|chưa|gì|nào|mấy|bao nhiêu|bao lâu|ở đâu|khi nào)\\s*\\??$", RegexOption.IGNORE_CASE)
        const val HOW_TO_FILL = "Take every value from the goal, or from what the user told you about themselves. Include the fields that they mention."

        /** What a small model does before it sees the screen, in two calls, where code can't read the goal. A goal it can't classify is treated with the most care. */
        fun make(goal: String, app: String, about: List<About>, ask: Ask): Plan {
            Said.read(goal, app)?.let { (kind, form) ->
                val plan = Plan(kind, goal)
                // How the user likes their food is for the model to put into words. A ride takes what it needs from there by itself.
                if (kind == Kind.ORDER && about.any { it.type == About.Type.FOOD }) plan.fill(ask, about) else plan.filled = form
                about.forEach { it.fill(plan) }
                return plan
            }
            val answer = json(ask("Decide what a request is about.\n$KINDS\nShape: {\"kind\": \"ride\", \"order\", \"lookup\" or \"other\"}", "Request: ${Pick.without(goal)}",
                Shape.all("kind" to Shape.names(Kind.entries.map { it.name.lowercase() }))))
            // "Latest conversation in ..." and "is Do not disturb on" ask for nothing to be done, so nothing may be changed.
            val plan = Plan((kind(answer?.optString("kind").orEmpty()) ?: Kind.OTHER).let { if (it == Kind.OTHER && (NOUN.containsMatchIn(goal) || asks(goal))) Kind.LOOKUP else it }, goal)
            // A line about the user can explain a word in the request, which only the model can put together.
            val simple = if (plan.kind != Kind.LOOKUP && plan.kind != Kind.OTHER || about.any { plan.kind in it.type.kinds && About.needed(it.line, goal) }) null else Wish.state(goal)?.takeIf { plan.kind == Kind.LOOKUP }?.let { JSONObject().put("thing", it) } ?: Wish.read(goal, app, plan.kind == Kind.LOOKUP)
            if (simple != null) plan.filled = simple else plan.fill(ask, about)
            about.forEach { it.fill(plan) }
            // A small model takes the app for the shop.
            if (plan.filled.optString("shop").trim().equals(app, ignoreCase = true)) plan.filled.put("shop", "")
            // Or for the thing: "storage used, in Settings". The phone itself is no name to look for either, and neither is "this".
            val wanted = text(plan.filled, "wanted")
            if (wanted.isNotEmpty() && text(plan.filled, "thing").let { Wish.same(it, app) || PHONE.matches(it) }) plan.filled.put("thing", wanted).put("wanted", "")
            if ((plan.kind == Kind.LOOKUP || plan.kind == Kind.OTHER) && !Wish.has(goal, text(plan.filled, "thing"))) plan.filled.put("thing", Wish.about(goal, app))
            return plan
        }

        private val PHONE = Regex("(?i)this|that|it|here|đây|này|(?:(?:my|this|the|your) )?(?:(?:smart|cell|mobile )?phone|device)|(?:chiếc |cái )?(?:điện thoại|máy)(?: (?:này|của .+))?")

        /** A model doesn't know the date. */
        fun now(at: LocalDateTime = LocalDateTime.now()): String = at.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH)) +
            at.plusDays(1).format(DateTimeFormatter.ofPattern("' (tomorrow is 'EEEE, d MMMM')'", Locale.ENGLISH))

        /** [text] with the date behind words such as "tomorrow", because a small model looks at the wrong day otherwise. */
        fun dated(text: String, at: LocalDateTime = LocalDateTime.now()): String {
            val date = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
            return DAYS.entries.fold(text) { said, (days, words) -> words.replace(said) { "${it.value} (${at.plusDays(days).format(date)})" } }
        }
        /** The words for a day in [goal]. */
        fun days(goal: String) = (DAYS.values + WEEKDAYS).asSequence().flatMap { it.findAll(goal) }
        /** Whether [text] names days, and none of them is the one in [goal]. A text without a day can be about any. */
        fun otherDay(goal: String, text: String, at: LocalDateTime = LocalDateTime.now()): Boolean {
            fun dates(s: String) = DAYS.flatMap { (n, words) -> words.findAll(s).map { at.toLocalDate().plusDays(n).dayOfWeek } } +
                NAMES.flatMapIndexed { i, names -> names.findAll(s).map { java.time.DayOfWeek.of(i + 1) } }
            val (wanted, there) = dates(goal).toSet() to dates(text).toSet()
            return wanted.isNotEmpty() && there.isNotEmpty() && wanted.none { it in there }
        }
        private val NAMES = listOf("mon(?:day)?|thứ hai", "tue(?:s(?:day)?)?|thứ ba", "wed(?:nesday)?|thứ tư", "thu(?=,| ?\\d)|thurs(?:day)?|thứ năm", "fri(?:day)?|thứ sáu", "sat(?:urday)?|thứ bảy", "sun(?:day)?|chủ nhật").map(::day)
        private val WEEKDAYS = day("(?:(?:next|this) )?(?:mon|tues|wednes|thurs|fri|satur|sun)day|(?:thứ (?:hai|ba|tư|năm|sáu|bảy)|chủ nhật)(?: tuần sau| này)?|next week|tuần sau|cuối tuần")
        private fun day(words: String) = Regex("(?<![\\p{L}])(?:$words)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val DAYS = mapOf(-1L to day("yesterday|hôm qua"), 0L to day("today|tonight|hôm nay|tối nay"), 1L to day("(?<!day after )tomorrow|ngày mai|sáng mai|chiều mai|tối mai"), 2L to day("day after tomorrow|ngày kia"))

        fun kind(name: String) = Kind.entries.firstOrNull { it.name.equals(name.trim().takeWhile { c -> c.isLetter() }, ignoreCase = true) }

        fun json(answer: String): JSONObject? = runCatching { JSONObject(answer.substring(answer.indexOf('{'), answer.lastIndexOf('}') + 1)) }.getOrNull()

        private fun text(o: JSONObject, name: String) = o.optString(name).trim().let { if (it == "null") "" else it }

        /** A model writes 40000, "40.000₫" or "3 mins" for a number. Zero means that there is none. */
        private fun number(o: JSONObject, name: String): Int? = Regex("\\d{1,3}(?:[.,]\\d{3})+|\\d+").find(text(o, name))?.value?.filter { it.isDigit() }?.toIntOrNull()?.takeIf { it > 0 }

        /** What a row costs now. An old, crossed-out price can stand before or after it, and a small discount is no price. */
        fun price(label: String): Int? = prices(label).let { all -> all.filter { it * 2 >= all.max() }.minOrNull() }

        fun prices(label: String) = PRICE.findAll(label).mapNotNull { m -> m.value.filter { it.isDigit() }.toIntOrNull() }.toList()

        /** "dưới 40k", "at most 40.000", "không quá 40 nghìn". A number without a sign of money can be minutes, so it doesn't count. */
        private fun limit(goal: String): Int? {
            val m = LIMIT.find(Normalizer.normalize(goal, Normalizer.Form.NFC).lowercase()) ?: return null
            val number = m.groupValues[1].filter { it.isDigit() }.toIntOrNull() ?: return null
            return if (m.groupValues[2].isNotEmpty()) number * 1_000 else number.takeIf { it >= 1_000 }
        }

        /** "đặt xe tới ...", "a bike to ...". Read by code, because the user sees which model does a task before any model is loaded. */
        fun saysRide(goal: String) = Normalizer.normalize(goal, Normalizer.Form.NFC).let { said -> !NO_RIDE.containsMatchIn(said) && RIDES.any { it.containsMatchIn(said) } }
        private const val VEHICLE = "(?:bike|(?<![\\p{L}])(?:car|ride|taxi|xe máy|xe ôm|ô tô|xe hơi|moto))(?![\\p{L}])"
        private const val TO = "(?<![\\p{L}])(?:to|tới|đến|đi|về|ra)(?![\\p{L}])"
        private const val GET = "(?<![\\p{L}])(?:đặt|gọi|bắt|đưa|chở|book|call|get|take|order|need|grab\\p{L}*)(?![\\p{L}])"
        private val RIDES = listOf("$GET.*$VEHICLE.*$TO", "$GET.*$TO.*$VEHICLE", "$GET.*(?<![\\p{L}])ride home(?![\\p{L}])", "(?<![\\p{L}])grab(?:bike|car) $TO",
            "(?<![\\p{L}])(?:đặt|gọi|bắt) (?:(?:một |1 )?(?:chiếc |con )?xe|taxi|grab(?:bike|car))(?![\\p{L}])", "(?<![\\p{L}])(?:đặt|gọi|bắt|book|call|take|get)(?: a)? grab $TO")
            .map { Regex(it, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) }
        /** Things for a vehicle, tickets, and searches. */
        private val NO_RIDE = Regex("(?<![\\p{L}])(?:vé|tickets?|xe (?:đẩy|đạp|khách|tải)|sửa xe|chargers?|sạc|videos?|buy|mua|giỏ|cart|basket|route|how long|bao lâu|find|tìm)(?![\\p{L}])", RegexOption.IGNORE_CASE)

        fun saysTier(goal: String) = Normalizer.normalize(goal, Normalizer.Form.NFC).let { said -> TIERS.values.any { it.containsMatchIn(said) } }
        private val TIERS = mapOf(
            "cheapest" to Regex("(?<![\\p{L}])(?:cheapest|saver|rẻ nhất|tiết kiệm)(?![\\p{L}])", RegexOption.IGNORE_CASE),
            "premium" to Regex("(?<![\\p{L}])(?:premium|plus|vip|cao cấp|hạng sang|xịn)(?![\\p{L}])", RegexOption.IGNORE_CASE),
            "normal" to Regex("(?<![\\p{L}])(?:normal|standard|regular|loại thường|xe thường|(?:grab)?bike thường|bình thường|tiêu chuẩn)(?![\\p{L}])", RegexOption.IGNORE_CASE))
        private val LIMIT = Regex("(?:dưới|không quá|tối đa|under|below|at most|no more than|less than|max)\\s*(\\d{1,3}(?:[.,]\\d{3})+|\\d+)\\s*(k(?![\\p{L}])|nghìn|ngàn)?")
        private val PRICE = Regex("(?<!\\d)\\d{1,3}(?:[.,]\\d{3})+")
    }
}
