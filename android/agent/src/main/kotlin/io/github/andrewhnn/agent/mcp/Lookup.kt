package io.github.andrewhnn.agent.mcp

import io.github.andrewhnn.agent.task.Agenda
import io.github.andrewhnn.agent.task.Ask
import io.github.andrewhnn.agent.task.Event
import io.github.andrewhnn.agent.task.Evidence
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.Shape
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One call that is ready to run. A name can stand where the service wants a key. */
data class Wanted(val tool: String, val arguments: JSONObject)

/**
 * Answers a question from a service. Gemma says which of the [requests] fits and which words of the question belong in it. Code does the
 * rest: days, keys, checking that it only looks, the call, and making the result small enough. Then Gemma reads that.
 */
class Lookup(
    private val service: String,
    private val tools: List<Tool>,
    private val requests: List<Request>,
    /** What the service calls the field with a thing's own key. Empty when that isn't known, see [Data.own]. */
    private val own: String,
    private val call: (String, JSONObject) -> Reply,
    private val ask: Ask,
    private val say: (String) -> Unit = {},
    private val now: LocalDateTime = LocalDateTime.now(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** The user's own key as the sign-in gives it, or empty. */
    private val me: () -> String = { "" },
) {
    /** The answer to [goal], or null when none of the requests fits. */
    fun answer(goal: String): String? {
        val request = choose(goal) ?: return null
        say("Request: ${request.title}")
        // Its list of things is small enough to read whole, and its names can be in another language than the question.
        if (request.tool == Thing.lister(tools)?.name) return run(goal, Wanted(request.tool, JSONObject()))
        val arguments = JSONObject(request.arguments.toString())
        val values = fill(goal, request)
        val query = if (request.operation.isEmpty()) arguments else arguments.optJSONObject("query") ?: JSONObject()
        // The examples' own values are only examples.
        for (name in query.keys().asSequence().toList()) if (name in request.fields) query.remove(name)
        request.times?.let { (first, last) ->
            val days = days(goal)
            query.put(first, time(days.first.atStartOfDay())).put(last, time(days.last.atTime(LocalTime.of(23, 59, 59))))
        }
        val holes = JSONObject()
        for ((name, value) in values) (if (name in request.holes) holes else query).put(name, value)
        if (request.operation.isNotEmpty()) { if (query.length() > 0) arguments.put("query", query); if (holes.length() > 0) arguments.put("path_params", holes) else arguments.remove("path_params") }
        request.holes.firstOrNull { !holes.has(it) }?.let { return "I need you: Which ${word(it)} do you mean?" }
        return run(goal, Wanted(request.tool, arguments))
    }

    /** Runs [wanted] and answers [goal] from what comes back. */
    fun run(goal: String, wanted: Wanted): String {
        val tool = tools.firstOrNull { it.name == wanted.tool }
        if (tool == null || !Looks.only(tool, wanted.arguments)) return "Agent only looks things up in $service, and this would do more."
        for (part in listOf("path_params", "query")) {
            val fields = wanted.arguments.optJSONObject(part) ?: continue
            for (name in fields.keys().asSequence().toList()) {
                if (!KEY.containsMatchIn(name) || fields.optString(name).let { ID.matches(it) }) continue
                when (val found = key(name, fields.optString(name))) {
                    is Found.One -> fields.put(name, found.key)
                    is Found.Many -> return "I need you: Which ${word(name)} do you mean? ${found.names.joinToString(", ")}"
                    Found.None -> return if (fields.optString(name) == ME) "Answer: $service doesn't tell Agent which ${word(name)} you are, so I can't look up what is yours." else "Answer: I found no ${word(name)} called \"${fields.optString(name)}\" in $service."
                }
            }
        }
        var reply = call(wanted.tool, wanted.arguments)
        // A page can be short or empty while there is more, because some services only leave out what the user may not see afterwards.
        val pages = mutableListOf<Row>()
        val field = tool.arguments("cursor", wanted.arguments)
        for (i in 1..PAGES) {
            val page = Data.json(reply.text) as? JSONObject ?: break
            val next = Data.cursor(page)?.takeIf { field != null && !reply.failed } ?: break
            val rows = Data.rows(page, zone)
            if (pages.size + rows.size >= ENOUGH) break
            val more = call(wanted.tool, field!!(next))
            if (more.failed) break
            pages += rows
            reply = more
        }
        // What the service says can name people, so only the user gets it.
        if (reply.failed) return "Answer: $service couldn't look that up. ${reply.text.lineSequence().first().take(200)}"
        val json = Data.json(reply.text)
        val things = if (Thing.lister(tools) == tool) Thing.sorted(Thing.read(reply.text), goal) else emptyList()
        val found = if (things.isNotEmpty()) things.map { it.row() } else if (json == null) reply.text.lines().filter { it.isNotBlank() }.map { Row(it.take(Data.LINE), it.take(120)) } else pages + Data.rows(json, zone)
        val next = if (soon(goal)) found.filter { it.at != null && it.at > now }.sortedBy { it.at }.ifEmpty { null } else null
        // What is over isn't the next one.
        if (next == null && soon(goal) && found.isNotEmpty() && found.all { it.at != null }) return "Answer: Nothing is coming up in $service${wanted.arguments.optJSONObject("query")?.let(::range).orEmpty()}."
        // A service lists things in its own order, and a schedule goes by time.
        val rows = next ?: if (found.all { it.at != null }) found.sortedBy { it.at } else found
        if (rows.isEmpty() && json is JSONObject && Data.more(json)) return "Answer: I found nothing for that in the part of $service that I read${wanted.arguments.optJSONObject("query")?.let(::range).orEmpty()}. There is more, so ask for a class or a person by name."
        if (rows.isEmpty()) return "Answer: $service has nothing for that${wanted.arguments.optJSONObject("query")?.let(::range).orEmpty()}."
        val more = json is JSONObject && Data.more(json)
        val shown = Evidence.fitting(rows.map { it.full })
        say("${rows.size} rows, ${shown.size} of them read")
        // The next one is a matter of time, not of words. With nothing else in the question, it needs no model.
        if (next != null && !names(goal)) return "Answer: ${next.first().short}"
        val answer = Evidence.answer(goal, rows.take(shown.size).map { it.full to it.short }, now, ask, say) ?: return "Answer: I found nothing about that in what $service gave me."
        return "Answer: $answer" + if (more || shown.size < rows.size) "\n$service has more than I read, so this can be incomplete." else ""
    }

    /** Puts the mark of the next page where this tool takes it, or null when nothing says that it takes one. */
    private fun Tool.arguments(name: String, sent: JSONObject): ((String) -> JSONObject)? = when {
        sent.has("operation") -> { mark -> JSONObject(sent.toString()).apply { put("query", (optJSONObject("query") ?: JSONObject()).put(name, mark)) } }
        schema.optJSONObject("properties")?.has(name) == true -> { mark -> JSONObject(sent.toString()).put(name, mark) }
        else -> null
    }

    private fun choose(goal: String): Request? {
        if (requests.isEmpty()) return null
        // Only a look-up that takes days can keep to "today" or "next". A list of all classes would look like an answer too.
        val timed = if (soon(goal) || Agenda.days(goal, now.toLocalDate()).named) requests.filter { it.times != null } else emptyList()
        // "A class's sessions" needs a class, and this question names none.
        val open = if (names(goal)) timed else timed.filter { it.holes.isEmpty() }
        return open.ifEmpty { timed }.ifEmpty { null }?.let { among(it, goal) } ?: among(requests, goal)
    }

    private fun among(requests: List<Request>, goal: String): Request? {
        val shown = requests.take(MOST)
        val lines = shown.mapIndexed { i, r -> "[${i + 1}] ${r.title}" + (r.about.ifEmpty { null }?.let { ": ${it.take(130)}" }.orEmpty()) }
        val said = Plan.json(ask("""Choose the look-up that answers a user's question. The look-ups are those of the service $service.
- A look-up fits when its result has the answer. A schedule, a lesson or teaching on some day is about sessions.
- "Who is signed in" is only about the user's own account.
- The number is 0 when no look-up has the answer, and when the user wants something changed or sent.
Shape: {"id": <the number of the look-up that fits, or 0>}""", "Look-ups:\n${lines.joinToString("\n")}\n\nQuestion: $goal", Shape.all("id" to Shape.numbers(0..shown.size))))
        return said?.optString("id")?.let { NUMBER.find(it)?.value?.toIntOrNull() }?.let { shown.getOrNull(it - 1) }
    }

    /** What [goal] says for the fields of [request]. */
    private fun fill(goal: String, request: Request): Map<String, String> {
        val values = mutableMapOf<String, String>()
        val said = plain(goal)
        // "My sessions" are those of the user, and the service has a field for that.
        request.fields.firstOrNull { OWN.matches(it) }?.takeIf { MINE.containsMatchIn(said) }?.let { values[it] = ME }
        val open = request.fields.filter { it !in values }
        if (open.isEmpty()) return values
        val lines = open.map { f -> f + (request.options[f]?.let { " (${it.joinToString(", ")})" } ?: if (KEY.containsMatchIn(f)) " (the name of the ${word(f)})" else if (SEARCH.matches(f)) " (a name to search for)" else "") }
        val answer = Plan.json(ask("""Take the details of a look-up from a user's question.
- Each field gets the words of the question that name it. Where a field lists its values, it gets the one that the question means.
- Days and times are already taken care of.
- A field that the question says nothing about is left out. An empty object is a good answer.
Shape: {<field>: <words from the question>}""", "Look-up: ${request.title}\nFields:\n${lines.joinToString("\n")}\n\nQuestion: $goal", Shape.some(*open.map { it to Shape.TEXT }.toTypedArray()))) ?: return values
        for (name in open) {
            val value = answer.optString(name).trim()
            if (value.isEmpty() || answer.isNull(name) || value.equals("null", ignoreCase = true)) continue
            val option = request.options[name]?.firstOrNull { it.equals(value, ignoreCase = true) }
            // Anything else was made up, or is about no one in particular.
            if (option != null) values[name] = option
            else if (request.options[name] == null && plain(value) in said && names(value)) values[name] = value
        }
        return values
    }

    /** Whether [said] has a word that can name something. The service's own name doesn't. */
    private fun names(said: String) = plain(said).split(' ').any { it.isNotEmpty() && it !in EMPTY && it !in plain(service).split(' ') }

    private sealed interface Found { data class One(val key: String) : Found; data class Many(val names: List<String>) : Found; data object None : Found }

    /** The key of the thing called [name], for the field [field], such as "class_key". The service's own list of such things has it. */
    private fun key(field: String, name: String): Found {
        val stem = field.replace(KEY, "").lowercase()
        if (name == ME) {
            // Not every service lets an app read the account, and then the sign-in itself still says who it is.
            val account = requests.firstOrNull { it.path.endsWith("/me") }?.let { call(it.tool, it.arguments) }?.takeIf { !it.failed }
            return (account?.let { Data.things(Data.json(it.text)).firstOrNull() }?.let { keyOf(it, field) } ?: me().takeIf(ID::matches))?.let(Found::One) ?: Found.None
        }
        val list = lists(requests)
            .firstOrNull { r -> r.path.substringAfterLast('/').let { it.startsWith(stem) || it.startsWith(stem.dropLast(1)) && stem.endsWith('y') } } ?: return Found.None
        val search = list.query.keys().asSequence().first(SEARCH::matches)
        val arguments = JSONObject().put("operation", list.operation).put("query", JSONObject().put(search, name))
        val reply = call(list.tool, arguments)
        val things = if (reply.failed) emptyList() else Data.things(Data.json(reply.text)).mapNotNull { o -> keyOf(o, field)?.let { it to Data.name(o, stem) } }
        val exact = things.filter { plain(it.second) == plain(name) }
        return when {
            things.isEmpty() -> Found.None
            things.size == 1 -> Found.One(things[0].first)
            exact.size == 1 -> Found.One(exact[0].first)
            else -> Found.Many(things.map { it.second }.filter { it.isNotEmpty() }.distinct().take(6))
        }
    }

    private fun keyOf(o: JSONObject, field: String) = listOf(own, field, "key", "id").filter { it.isNotEmpty() }.firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.isNotEmpty() && !o.isNull(k) } }

    private fun days(goal: String): Agenda.Days = Agenda.days(goal, now.toLocalDate()).let { if (it.named) it else it.copy(last = it.first.plusDays(AHEAD)) }
    private fun time(at: LocalDateTime) = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at.atZone(zone).toOffsetDateTime())
    private fun range(query: JSONObject): String {
        val days = query.keys().asSequence().mapNotNull { runCatching { OffsetDateTime.parse(query.optString(it)).atZoneSameInstant(zone).toLocalDate() }.getOrNull() }.sorted().toList()
        fun day(d: LocalDate) = Event.DAY.format(d)
        return if (days.size != 2) "" else if (days[0] == days[1]) ", ${day(days[0])}" else ", ${day(days[0])} to ${day(days[1])}"
    }

    companion object {
        /** Stands for the signed-in user where the service wants a key. */
        const val ME = "me"
        /** How far ahead a question without a day looks. */
        private const val AHEAD = 13L
        /** How many more pages a question reads, and how many things are enough for one answer. */
        private const val PAGES = 5
        private const val ENOUGH = 20
        /** More look-ups than this would fill Gemma's context. */
        private const val MOST = 30
        val KEY = Regex("_(?:key|id)$")
        private val ID = Regex("[0-9a-fA-F-]{16,}|\\d+")
        private val OWN = Regex("user(?:_key|_id)?")
        private val SEARCH = Regex("q|query|search|name|text", RegexOption.IGNORE_CASE)
        private val NUMBER = Regex("\\d+")
        private val MINE = Regex("(?<![\\p{L}])(?:i|i'm|i’m|my|me|mine|tôi|tui|mình|của em|em)(?![\\p{L}])")
        private val SOON = Regex("(?<![\\p{L}])(?:next|upcoming|sắp tới|sắp|tiếp theo|kế tiếp)(?![\\p{L}])(?! (?:week|month|year|(?:mon|tues|wednes|thurs|fri|satur|sun)day))")
        private fun soon(goal: String) = SOON.containsMatchIn(plain(goal))
        /** Words that name nothing by themselves. */
        private val EMPTY = ("my the a an all any some me i we you he she it they this that these those there is are am was were be do does did have has had will can could would should what what's which who who's whose when when's where how many much " +
            "in on at of for to from with and or not no show tell give find list check see get look up please next upcoming last latest first today tonight tomorrow yesterday now week month day days time morning afternoon evening schedule past " +
            "monday tuesday wednesday thursday friday saturday sunday " +
            "class classes session sessions lesson lessons student students test tests " +
            "lớp học sinh viên buổi bài tiết lịch của tôi tui mình em anh chị các những một có không nào gì ai đâu mấy bao nhiêu khi lúc giờ là được trên trong ở vào và hay cho với hôm nay mai qua ngày tuần tháng sáng trưa chiều tối tiếp theo sắp tới kế sau trước xem kiểm tra").split(' ').toSet()

        /** The requests that search for a thing by its name. */
        fun lists(requests: List<Request>) = requests.filter { it.holes.isEmpty() && it.query.keys().asSequence().any(SEARCH::matches) }

        fun word(field: String) = field.replace(KEY, "").replace('_', ' ')
        fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().replace(Regex("[^\\p{L}\\p{N}'’.]+"), " ").trim()
    }
}

/** One thing from a service: [full] for Gemma, [short] for the user. */
data class Row(val full: String, val short: String, /** When it starts. */ val at: LocalDateTime? = null)

/** Makes the JSON of a service small and readable, without knowing the service. Keys, addresses and empty fields go. */
object Data {
    const val LINE = 420
    private val SKIP = Regex("(?:.*_)?(?:key|keys|id|ids|uuid|url|link|avatar|token|cursor|hash|color|colour)|(?:created|updated|edited|deleted|modified)(?:_.*)?|info|metadata", RegexOption.IGNORE_CASE)
    private val NAMES = listOf("title", "name", "full_name", "display_name", "label", "subject", "username", "code")
    private val KEYLIKE = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F-]{27}|https?://\\S+")
    /** Somebody's mail address helps nobody in a list. Gemma still gets it, for a question about it. */
    private val MAIL = Regex("\\S+@\\S+\\.\\S+")
    private val AT = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", java.util.Locale.ENGLISH)

    /** The largest piece of JSON in [text]. A tool can write a line of its own before and after it. */
    fun json(text: String): Any? {
        var best: Any? = null
        var size = 0
        var at = 0
        while (at < text.length) {
            val start = text.indexOfAny(charArrayOf('{', '['), at)
            if (start < 0) break
            // JSON that belongs to a sentence is part of the request, not of the answer.
            val end = close(text, start)
            val piece = if (end < 0) null else runCatching { JSONTokener(text.substring(start, end)).nextValue() }.getOrNull()?.takeIf { it is JSONObject || it is JSONArray }
            if (piece != null && end - start > size) { best = piece; size = end - start }
            at = if (piece != null) end else start + 1
        }
        return best
    }

    /** The place after the bracket that closes the one at [start], or -1. */
    private fun close(text: String, start: Int): Int {
        var depth = 0
        var quoted = false
        var i = start
        while (i < text.length) {
            when (text[i]) {
                '\\' -> if (quoted) i++
                '"' -> quoted = !quoted
                '{', '[' -> if (!quoted) depth++
                '}', ']' -> if (!quoted && --depth == 0) return i + 1
            }
            i++
        }
        return -1
    }

    /** The things an answer lists, or the one thing that it is. */
    fun things(json: Any?): List<JSONObject> = when (json) {
        is JSONArray -> json.objects()
        is JSONObject -> list(json)?.objects() ?: listOf(json)
        else -> emptyList()
    }

    /** The longest list right inside an answer that is made of a list and little else. One thing can have lists too, but then it has a name. */
    private fun list(o: JSONObject): JSONArray? {
        if (name(o).isNotEmpty()) return null
        return o.keys().asSequence().mapNotNull { k -> o.optJSONArray(k)?.takeIf { a -> a.length() == 0 || a.optJSONObject(0) != null } }.maxByOrNull { it.length() }
    }

    /** The mark of the next page, wherever [o] has it. */
    fun cursor(o: JSONObject): String? = o.keys().asSequence().firstOrNull { it.replace("_", "").equals("nextcursor", ignoreCase = true) && !o.isNull(it) }?.let { o.optString(it).ifEmpty { null } } ?: o.optJSONObject("attributes")?.let(::cursor)

    fun more(o: JSONObject): Boolean = o.keys().asSequence().any { k ->
        k.replace("_", "").equals("nextcursor", ignoreCase = true) && !o.isNull(k) && o.optString(k).isNotEmpty() || k.equals("has_more", ignoreCase = true) && o.optBoolean(k)
    } || o.optJSONObject("attributes")?.let(::more) == true

    /** What [o] is called. [stem] is what kind of thing it is, because some services write "class_name". */
    fun name(o: JSONObject, stem: String = ""): String = (NAMES + listOf("${stem}_name") + if (stem.isEmpty()) o.keys().asSequence().filter { it.endsWith("_name") }.sorted().toList() else emptyList())
        .firstNotNullOfOrNull { k -> o.optString(k).trim().takeIf { it.isNotEmpty() && !o.isNull(k) && o.optJSONObject(k) == null } }.orEmpty()

    /** The field with a thing's own key: the only one that things of different [kinds] share. Empty when there is no such field, or more than one. */
    fun own(kinds: List<JSONObject>): String = if (kinds.size < 2) "" else kinds.map { o -> o.keys().asSequence().filter { Lookup.KEY.containsMatchIn(it) && KEYLIKE.matches(o.optString(it)) }.toSet() }
        .reduce { a, b -> a intersect b }.singleOrNull().orEmpty()

    fun rows(json: Any, zone: ZoneId): List<Row> {
        val (starts, all) = things(json).map { start(it, zone) to parts(it, zone, 0) }.filter { it.second.isNotEmpty() }.unzip()
        // What is the same everywhere, such as the class whose students these are, tells the user nothing.
        val same = if (all.size < 2) emptySet() else all[0].filter { p -> !p.third && all.all { p in it } }.toSet()
        return all.mapIndexed { i, parts ->
            val times = parts.filter { it.third }.map { it.second }.distinct().take(2)
            // The end only needs its time when it is on the day of the start.
            val time = if (times.size == 2 && times[0].dropLast(5) == times[1].dropLast(5)) "${times[0]} to ${times[1].takeLast(5)}" else times.joinToString(" to ")
            val told = parts.filter { !it.third && it !in same && it.second.length <= 60 && !MAIL.containsMatchIn(it.second) }.sortedBy { if (named(it.first)) 0 else 1 }
            val name = told.firstOrNull { named(it.first) }
            val rest = told.filter { it != name }.take(2).joinToString(", ") { "${it.first}: ${it.second}" }
            Row(parts.joinToString("; ") { "${it.first}: ${it.second}" }.take(LINE), listOf(time, name?.second.orEmpty(), rest).filter { it.isNotEmpty() }.joinToString(", "), starts[i])
        }
    }

    private fun named(label: String) = label.replace(' ', '_') in NAMES || label.endsWith(" name")

    /** The fields of [o] that say something: name, value, and whether it is a time. */
    private fun parts(o: JSONObject, zone: ZoneId, depth: Int): List<Triple<String, String, Boolean>> {
        // JSON objects have no order here, and what a thing is called has to come before the cut.
        val keys = o.keys().asSequence().filter { !SKIP.matches(it) && !o.isNull(it) }.sorted().sortedBy { k -> NAMES.indexOf(k).let { if (it >= 0) it else if (k.endsWith("_name")) NAMES.size else NAMES.size + 1 } }.toList()
        val all = keys.flatMap { k ->
            val label = k.replace('_', ' ')
            when (val v = o.get(k)) {
                is JSONObject -> name(v).let { n -> if (n.isNotEmpty()) listOf(Triple(label, n.take(80), false)) else if (depth == 0) parts(v, zone, 1).take(4).map { Triple("$label ${it.first}", it.second, it.third) } else emptyList() }
                is JSONArray -> (0 until v.length()).mapNotNull { i -> v.optJSONObject(i)?.let(::name) ?: v.optString(i).takeIf { v.optJSONArray(i) == null && !KEYLIKE.matches(it) } }.filter { it.isNotEmpty() }
                    .let { names -> if (names.isEmpty()) emptyList() else listOf(Triple(label, names.take(5).joinToString(", ") { it.take(40) } + if (names.size > 5) " and ${names.size - 5} more" else "", false)) }
                else -> v.toString().replace(Regex("\\s+"), " ").trim().let { s ->
                    if (s.isEmpty() || KEYLIKE.matches(s)) emptyList()
                    else local(s, zone)?.let { listOf(Triple(label, it, true)) } ?: listOf(Triple(label, s.take(100), false))
                }
            }
        }
        // Times are what most questions are about, so they come early too. The earlier one is the start.
        val (times, others) = all.partition { it.third }
        return others.take(1) + times.sortedBy { t -> o.keys().asSequence().firstOrNull { it.replace('_', ' ') == t.first }?.let { o.optString(it) } ?: "~" } + others.drop(1)
    }

    /** The first time of [o] itself, or of what is right inside it. */
    private fun start(o: JSONObject, zone: ZoneId): LocalDateTime? {
        fun times(o: JSONObject) = o.keys().asSequence().filter { !SKIP.matches(it) }.mapNotNull { at(o.optString(it), zone) }.minOrNull()
        return times(o) ?: o.keys().asSequence().filter { !SKIP.matches(it) }.mapNotNull { o.optJSONObject(it)?.let(::times) }.minOrNull()
    }

    /** A time in the phone's own zone, or null when [s] is none. */
    private fun at(s: String, zone: ZoneId): LocalDateTime? {
        if (s.length < 16 || s[4] != '-' || 'T' !in s && s[10] != ' ') return null
        val iso = s.replaceFirst(' ', 'T')
        return runCatching { OffsetDateTime.parse(iso).atZoneSameInstant(zone).toLocalDateTime() }.getOrNull() ?: runCatching { LocalDateTime.parse(iso) }.getOrNull()
    }
    private fun local(s: String, zone: ZoneId): String? = at(s, zone)?.let(AT::format)
}
