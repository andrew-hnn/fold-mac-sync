package io.github.andrewhnn.agent.task.watch

import io.github.andrewhnn.agent.task.Ask
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.Screen
import io.github.andrewhnn.agent.task.Shape
import java.text.Normalizer

/**
 * One thing to look out for in [app], such as "tell me when a Saver bike drops under 45k". It takes every reading of the
 * screen and says when that has happened. Code reads prices and waiting times itself. [ask] is the model, and it only gets
 * text that changed and could matter. [clock] is in milliseconds.
 */
class Watch(
    val goal: String,
    val app: String,
    val endsAt: Long,
    private val ask: Ask,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private enum class Unit { PRICE, MINUTES }
    private class Limit(val unit: Unit, val value: Int, val op: String) {
        fun holds(n: Int) = when (op) { "<" -> n < value; "<=" -> n <= value; ">" -> n > value; else -> n >= value }
    }

    private val said = plain(goal)
    private val found = CONDITION.find(said)
    private val limit = found?.let(::limit)
    /** The words that name what the watch is about, such as "saver" and "bike". */
    private val words = WORD.findAll(if (limit == null) said else about(said.removeRange(found!!.range))).map { it.value }
        // The app's own name is on many of its lines.
        .filter { it.length > 1 && it !in FILLER && !(it.length > 3 && it in app) }
        .map { if (it.length > 3) it.removeSuffix("s") else it }.distinct().toList()
    /** "Xe máy" is no word of a ride's row, so it only counts when nothing else names the ride. */
    private val vehicle = VEHICLES.firstOrNull { words.isEmpty() && limit?.unit == Unit.PRICE && it.containsMatchIn(said) }
    private val prices = limit?.unit == Unit.PRICE || PRICE_ASKED.containsMatchIn(said)
    private val times = limit?.unit == Unit.MINUTES || TIME_ASKED.containsMatchIn(said)
    private val numbers = NUMBERS_ASKED.containsMatchIn(said)
    private val clocks = CLOCK_ASKED.containsMatchIn(said)

    /** What the model was last asked about. Null before the first question. */
    private var asked: Map<String, String>? = null
    private var askedAt = 0L

    fun over() = clock() >= endsAt

    /** What was found, in the app's words, or null when it hasn't happened yet. */
    fun see(screen: Screen): String? {
        val lines = screen.items.filter { !it.field }.map { it.label }.filter { !ADVERT.containsMatchIn(it) || matches(it) > 0 }
        if (lines.isEmpty()) return null
        if (limit != null) {
            // A voucher's amount is not the price.
            val values = lines.filter { matches(it) == words.size && vehicle?.containsMatchIn(plain(it)) != false && !DISCOUNT.containsMatchIn(it) }.mapNotNull { line -> value(line, limit.unit)?.let { line to it } }
            // The line was found, so no model is needed either way.
            if (values.isNotEmpty()) return values.firstOrNull { limit.holds(it.second) }?.first
        }
        val now = keys(lines)
        val before = asked
        if (before != null) {
            if (now.keys == before.keys || clock() - askedAt < ASK_EVERY_MS) return null
        }
        asked = now
        askedAt = clock()
        val gone = before.orEmpty().filterKeys { it !in now }.values
        val new = now.filterKeys { before == null || it !in before }.values
        val answer = ask(RULES, "The user asked: $goal\n\nBefore:\n${block(gone)}\n\nNow:\n${block(new)}\n\nHas what the user asked for happened?", Shape.YES)
        if (Plan.json(answer)?.optString("yes")?.trim()?.lowercase() != "true") return null
        return new.ifEmpty { now.values }.joinToString("; ").take(FOUND)
    }

    /**
     * Each line as it is compared, with the line as shown. Order doesn't count. Clocks don't, and neither do numbers on
     * lines the watch isn't about, so counters and countdowns change nothing.
     */
    private fun keys(lines: List<String>): Map<String, String> {
        val most = lines.maxOf(::matches)
        val out = linkedMapOf<String, String>()
        for (line in lines) {
            val about = if (most > 0) matches(line) == most
                else prices && value(line, Unit.PRICE) != null || times && value(line, Unit.MINUTES) != null
            var key = plain(line)
            if (!clocks) key = key.replace(CLOCK, "")
            if (!about && !numbers) key = key.replace(NUMBER, "#")
            if (key.any(Char::isLetter) || (about || numbers) && key.any(Char::isDigit)) out.putIfAbsent(key.trim(), line)
        }
        return out
    }

    /** Where a ride goes is not on the rows of the rides. */
    private fun about(goal: String) = if (limit?.unit == Unit.PRICE && RIDE.containsMatchIn(goal)) goal.replace(DESTINATION, " ") else goal

    private fun matches(line: String): Int {
        val text = plain(line)
        // A short word must stand alone. A longer one can be inside a name, such as "bike" in "GrabBike".
        return words.count { if (it.length > 3) it in text else Regex("(?<![\\p{L}])${Regex.escape(it)}(?![\\p{L}])").containsMatchIn(text) }
    }

    private fun value(line: String, unit: Unit): Int? = if (unit == Unit.MINUTES) {
        // The later end of "25-35 mins".
        MINUTES.find(plain(line))?.groupValues?.get(1)?.toIntOrNull()
    } else {
        val all = MONEY.findAll(plain(line)).mapNotNull { amount(it.groupValues[1], it.groupValues[2]) }.toList()
        // As in Plan.price: an old price is higher, and a small discount is no price.
        all.filter { it * 2 >= all.max() }.minOrNull()
    }

    private fun amount(number: String, mark: String): Int? {
        val n = number.filter { it.isDigit() }.toIntOrNull() ?: return null
        val grouped = number.any { !it.isDigit() }
        return when {
            mark in THOUSAND && !grouped -> n * 1_000
            grouped || mark.isNotEmpty() -> n
            else -> null
        }
    }

    private fun limit(m: MatchResult): Limit? {
        val (words, number, mark) = m.destructured
        val op = when {
            STRICT.containsMatchIn(words) -> "<"
            words.startsWith("at least") || words.startsWith("ít nhất") -> ">="
            MORE.containsMatchIn(words) -> ">"
            else -> "<="
        }
        if (MINUTE.matches(mark)) return Limit(Unit.MINUTES, number.toIntOrNull() ?: return null, op)
        // A bare small number can be anything, so the model reads that.
        val value = amount(number, mark) ?: number.filter { it.isDigit() }.toIntOrNull()?.takeIf { it >= 1_000 } ?: return null
        return Limit(Unit.PRICE, value, op)
    }

    private fun block(lines: Collection<String>) = lines.joinToString("\n").take(BLOCK).ifEmpty { "(nothing)" }
    private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().trim()

    companion object {
        private val ASKED = Regex("(?:tell|notify|alert) me (?:when|if|once|as soon as)|let me know (?:when|if|once)|keep an eye|(?<![\\p{L}])watch (?:for|when|if|until)" +
            "|(?:báo|nhắn|nhắc|cho)(?: cho)?(?: tôi| mình| anh| chị| em)?(?: biết)? (?:khi|nếu|lúc)|theo dõi|canh (?:giúp|cho|khi|giá)", RegexOption.IGNORE_CASE)

        /** The user wants to hear when something happens. */
        fun asked(goal: String) = ASKED.containsMatchIn(Normalizer.normalize(goal, Normalizer.Form.NFC))

        private const val ASK_EVERY_MS = 30_000L
        private const val BLOCK = 1_500
        private const val FOUND = 200
        private const val RULES = "Say whether something has happened in a phone app. You see the lines that left its screen and the lines that are new.\n" +
            "- `yes` is true when the lines show that what the user asked for has happened.\n- `yes` is false while it is still to come.\nShape: {\"yes\": true or false}"

        private val CONDITION = Regex("(under|below|less than|dưới|at most|no more than|within|không quá|tối đa|trong vòng|drops? to|down to" +
            "|xuống(?: còn| dưới)?|over|above|more than|trên|hơn|at least|ít nhất)\\s*[₫đ]?\\s*(\\d{1,3}(?:[.,]\\d{3})+|\\d+)\\s*" +
            "(k(?![\\p{L}])|nghìn|ngàn|₫|đ(?![\\p{L}])|vnd|mins?(?![\\p{L}])|minutes?|phút)?")
        private val VEHICLES = listOf(Regex("bike|motorbike|xe máy|xe ôm"), Regex("(?<![\\p{L}])(?:grab)?car(?![\\p{L}])|taxi|ô tô|xe hơi"))
        private val RIDE = Regex("bike|(?<![\\p{L}])(?:grab)?car(?![\\p{L}])|taxi|(?<![\\p{L}])rides?(?![\\p{L}])|(?<![\\p{L}])xe(?![\\p{L}])|cuốc|chuyến(?! bay)")
        private val DESTINATION = Regex("(?<![\\p{L}])(?:to|home|đến|tới|về|ra)(?![\\p{L}])" +
            "(?: (?!(?:on|in|with|via|when|if|is|for|trên|bằng|khi|nếu|với|qua|saver|bike|car|taxi|xe|tiết)(?![\\p{L}]))[\\p{L}\\d]+)*")
        private val STRICT = Regex("under|below|less than|dưới")
        private val MORE = Regex("over|above|more than|trên|hơn")
        private val MINUTE = Regex("mins?|minutes?|phút")
        private val MINUTES = Regex("(\\d+) ?(?:mins?(?![\\p{L}])|minutes?|phút)")
        private val MONEY = Regex("(?<![\\d.,])(\\d{1,3}(?:[.,]\\d{3})+|\\d+) ?(k(?![\\p{L}])|nghìn|ngàn|₫|đ(?![\\p{L}])|vnd)?")
        private val THOUSAND = setOf("k", "nghìn", "ngàn")
        private val NUMBER = Regex("\\d+(?:[.,]\\d+)*")
        private val CLOCK = Regex("(?<!\\d)\\d{1,2}:\\d{2}(?::\\d{2})?(?: ?[ap]\\.?m\\.?(?![\\p{L}]))?")
        private val WORD = Regex("\\p{L}+")
        private val ADVERT = Regex("^(?:ad|ads)(?![\\p{L}])|(?<![\\p{L}])(?:sponsored|advertisement|quảng cáo|được tài trợ|voucher|promo|khuyến mãi|ưu đãi)(?![\\p{L}])|\\d ?% ?off|giảm \\d+ ?%",
            RegexOption.IGNORE_CASE)
        private val DISCOUNT = Regex("(?:up to|save|giảm|voucher)\\s*[₫đ]?\\s*\\d|\\d ?(?:k|đ|₫)? off(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val PRICE_ASKED = Regex("price|cost|fare|cheap|giá|tiền|rẻ")
        private val TIME_ASKED = Regex("minute|\\bwait|\\beta\\b|phút")
        private val NUMBERS_ASKED = Regex("score|queue|position|number|stock|\\bleft\\b|seats|tỉ số|tỷ số|(?<![\\p{L}])số(?![\\p{L}])")
        private val CLOCK_ASKED = Regex("\\d:\\d\\d|depart|schedule|giờ")

        /** Words of a request that don't name anything on a screen. */
        private val FILLER = ("a an the car me my i you tell notify alert let know when if once as soon is are be been get gets has have drop drops go goes fall falls " +
            "come comes become becomes change changes to for of on in at it its there this that any some one ride rides price prices cost costs fare fee " +
            "time wait watch watching check keep eye app ready arrive arrives arriving cheaper cheap driver order food delivery please new show shows " +
            "appear appears available and or with from minute minutes away " +
            "báo cho tôi mình anh chị em bạn biết khi nào nếu có giá tiền xe máy chuyến cuốc phí tài xế đơn hàng món còn xuống là thì sẽ được một cái " +
            "nhé nha giúp theo dõi xem trên phút đến tới rẻ hơn đổi thay").split(' ').toSet()
    }
}
