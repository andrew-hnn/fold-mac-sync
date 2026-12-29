package io.github.andrewhnn.agent.mcp

import org.json.JSONObject
import java.time.OffsetDateTime

/**
 * A look-up that a service has written down ready to use: its [title], what it says [about] it, and the [arguments] for [tool]. [options]
 * are the values a field can have, where the service lists them.
 */
data class Request(val title: String, val about: String, val tool: String, val arguments: JSONObject, val options: Map<String, List<String>> = emptyMap(), val extra: List<String> = emptyList()) {
    /** "GET /things/{thing_key}", for a service that has one tool for all its operations. */
    val operation get() = arguments.optString("operation")
    val path get() = operation.substringAfter(' ', "")
    /** What has to be known before it can run. */
    val holes get() = HOLE.findAll(path).map { it.groupValues[1] }.toList()
    /** The object in [arguments] that holds the filters. */
    val query get() = if (operation.isEmpty()) arguments else arguments.optJSONObject("query") ?: JSONObject()
    /** The two fields that are the start and the end of a time, or null. */
    val times get() = query.keys().asSequence().filter { time(query.optString(it)) != null }.sortedBy { time(query.optString(it)) }.toList().takeIf { it.size == 2 }
    /** What a request of the user can fill in. */
    val fields get() = (holes + query.keys().asSequence() + extra).distinct().filter { it !in times.orEmpty() && !PAGING.matches(it) }

    fun json(): JSONObject = JSONObject().put("title", title).put("about", about).put("tool", tool).put("arguments", arguments)
        .put("options", JSONObject().apply { for ((k, v) in options) put(k, org.json.JSONArray(v)) }).put("extra", org.json.JSONArray(extra))

    companion object {
        private val HOLE = Regex("\\{(\\w+)\\}")
        private val PAGING = Regex("page_?size|limit|cursor|offset|page|max_bytes", RegexOption.IGNORE_CASE)
        private fun time(value: String) = runCatching { OffsetDateTime.parse(value) }.getOrNull()

        fun of(o: JSONObject) = Request(o.getString("title"), o.optString("about"), o.getString("tool"), o.getJSONObject("arguments"),
            o.optJSONObject("options")?.let { all -> all.keys().asSequence().associateWith { all.optJSONArray(it).strings() } }.orEmpty(), o.optJSONArray("extra").strings())
    }
}

/** Finds the ready-made requests in a service's own pages, which are Markdown with the arguments of a tool in JSON. */
object Requests {
    private val BLOCK = Regex("```(?:json)?\\s*\\n(.*?)```", RegexOption.DOT_MATCHES_ALL)
    private val TITLE = Regex("\\*\\*(.+?)\\*\\*")
    private val HEADING = Regex("^#{2,3} +(.+)$", RegexOption.MULTILINE)
    private val CODE = Regex("`([^`]+)`")
    private val FIELD = Regex("[a-z][a-z0-9]*(?:_[a-z0-9]+)*")
    private val LISTED = Regex("`([a-z][a-z0-9_]*)` ?\\(([^)]*`[^)]*)\\)")
    private val FILTERS = Regex("\\bFilter\\b[^.]*(?:\\([^)]*\\)[^.]*)*\\.?")
    /** Addresses of more pages that a text names. */
    private val PAGE = Regex("skill://[\\w./-]+")

    fun pages(text: String) = PAGE.findAll(text).map { it.value.trimEnd('.') }.distinct().toList()

    fun read(page: String, tools: List<Tool>): List<Request> {
        var from = 0
        return BLOCK.findAll(page).mapNotNull { m ->
            val before = page.substring(from, m.range.first)
            from = m.range.last + 1
            val arguments = runCatching { JSONObject(m.groupValues[1]) }.getOrNull() ?: return@mapNotNull null
            val tool = tools.filter { fits(arguments, it) }.let { fit -> fit.singleOrNull() ?: fit.firstOrNull { "`${it.name}`" in page } } ?: return@mapNotNull null
            if (!Looks.only(tool, arguments)) return@mapNotNull null
            val title = TITLE.findAll(before).lastOrNull()
            val heading = HEADING.findAll(before).lastOrNull()
            val name = title?.groupValues?.get(1) ?: heading?.groupValues?.get(1) ?: return@mapNotNull null
            // A bold title starts the text of its own block, and without one the heading does.
            val text = before.substring((title ?: heading)!!.range.last + 1).replace(Regex("\\s+"), " ").trim(' ', '.', ':')
            val options = LISTED.findAll(text).associate { l -> l.groupValues[1] to CODE.findAll(l.groupValues[2]).map { it.groupValues[1] }.toList() }
            val filters = FILTERS.findAll(text).joinToString(" ") { it.value }
            val plain = LISTED.replace(filters) { "`${it.groupValues[1]}`" }
            Request(name.trim(' ', '.', ':'), CODE.replace(text.replace(SCOPE, "")) { it.groupValues[1] }.trim(' ', '.', ':').take(220), tool.name, arguments, options,
                CODE.findAll(plain).map { it.groupValues[1] }.filter { FIELD.matches(it) }.toList())
        }.toList()
    }

    /** A permission in brackets right after the title. */
    private val SCOPE = Regex("^\\(`[a-z_]+:[a-z]+`\\)[. ]*")

    /** Whether [arguments] are ones that [tool] takes. */
    private fun fits(arguments: JSONObject, tool: Tool): Boolean {
        val known = tool.schema.optJSONObject("properties") ?: return false
        return arguments.length() > 0 && arguments.keys().asSequence().all { known.has(it) } && tool.schema.optJSONArray("required").strings().all { arguments.has(it) }
    }

    /** A request for every tool that the service marks as only reading, for a service without pages of its own. */
    fun plain(tools: List<Tool>) = tools.filter { it.reads && !it.schema.has("\$ref") }.map { t ->
        val fields = t.schema.optJSONObject("properties") ?: JSONObject()
        val known = fields.keys().asSequence().toList()
        Request(t.title, t.about.lineSequence().first().take(220), t.name, JSONObject(),
            known.associateWith { fields.optJSONObject(it)?.optJSONArray("enum").strings() }.filterValues { it.isNotEmpty() }, known)
    }
}

/** Agent only looks things up in a service. */
object Looks {
    private val PARTS = setOf("operation", "path_params", "query")

    /** Whether calling [tool] with [arguments] changes nothing. A tool for every operation says so by the operation, and any other by its own word. */
    fun only(tool: Tool, arguments: JSONObject): Boolean {
        val operation = arguments.optString("operation")
        if (operation.isEmpty()) return tool.reads
        return OPERATION.matches(operation) && arguments.keys().asSequence().all { it in PARTS }
    }

    /** One address without a second line or a question of its own, so that nothing hides behind the "GET". */
    private val OPERATION = Regex("GET /[\\w/{}.-]*")
}

/** The words that tell that a question is for a service. */
object Topics {
    /** What a service is likely asked about, from the names of what it lists. The user can change them. */
    fun of(requests: List<Request>): String = requests.filter { it.operation.isNotEmpty() }.map { r -> r.path.split('/').last { it.isNotEmpty() && !it.startsWith("{") } }.filter { it != "me" }.distinct()
        .flatMap { listOf(it.replace('_', ' ').replace('-', ' ')) + also(it) }.distinct().joinToString(", ")

    /** The same from the [things] that a service lists: their kinds and rooms. */
    fun things(things: List<Thing>): String = (things.flatMap { listOf(it.domain, it.fields["device_class"].orEmpty()) }.distinct().filter { it in KINDS }.flatMap { listOf(it.replace('_', ' ')) + KINDS.getValue(it) } + things.map { it.area })
        .filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(60).joinToString(", ")

    /** The kinds of things, as a service names them, that the plain words [said] are about. */
    fun kinds(said: String): Set<String> = KINDS.filter { (kind, words) -> (words + kind.replace('_', ' ')).any { fit(said, it, "") } }.keys

    private fun also(word: String) = ALSO[word] ?: ALSO[word.removeSuffix("s")] ?: ALSO[word.removeSuffix("es")] ?: emptyList()

    /** Whether [goal] names the service [name] or one of its [words], which stand between commas. */
    fun fit(goal: String, name: String, words: String): Boolean {
        val said = Lookup.plain(goal)
        return (words.split(',', '\n') + name).map(Lookup::plain).filter { it.length > 1 }.any { word ->
            // One or many: "class" and "classes", "story" and "stories".
            val stem = Regex.escape(word.removeSuffix("s"))
            Regex("(?<![\\p{L}\\p{N}])(?:${Regex.escape(word)}|$stem|${stem}s|${Regex.escape(word.removeSuffix("es"))}|${Regex.escape(word.removeSuffix("ies"))}y)(?![\\p{L}\\p{N}])").containsMatchIn(said)
        }
    }

    /** How people ask for some common things without their name, also in Vietnamese. */
    private val ALSO = mapOf("class" to listOf("lớp"), "session" to listOf("teach", "teaching", "lesson", "dạy", "buổi học", "ca dạy"), "student" to listOf("học sinh", "học viên"), "registration" to listOf("students", "học sinh", "học viên"),
        "test" to listOf("bài kiểm tra"), "coursework" to listOf("homework", "bài tập"), "task" to listOf("việc cần làm"), "device" to listOf("thiết bị"))

    /** What a home has, by the names that services for homes use, and what people call it. */
    private val KINDS = mapOf("light" to listOf("lamp", "đèn"), "climate" to listOf("air conditioner", "aircon", "thermostat", "điều hòa", "điều hoà", "máy lạnh"), "fan" to listOf("quạt"), "cover" to listOf("curtain", "blind", "rèm"),
        "media_player" to listOf("speaker", "tv", "loa", "tivi"), "vacuum" to listOf("robot", "hút bụi"), "switch" to listOf("plug", "socket", "công tắc", "ổ cắm"), "humidifier" to listOf("dehumidifier", "máy hút ẩm", "tạo ẩm"),
        "water_heater" to listOf("bình nóng lạnh"), "lock" to listOf("khóa", "khoá"), "temperature" to listOf("nhiệt độ"), "humidity" to listOf("độ ẩm"))
}

/** What Agent may ask a service for. */
object Scopes {
    private val READS = Regex("(?:^|[:._/-])(?:read|readonly|view)(?:$|[:._/-])", RegexOption.IGNORE_CASE)
    private val USUAL = Regex("profile|class|session|test|registration|user|calendar|event|file|page|doc|task|note|device", RegexOption.IGNORE_CASE)
    private const val STAY = "offline_access"

    /** The scopes to look things up that the user can choose from. */
    fun reading(all: List<String>) = all.filter { READS.containsMatchIn(it) }
    /** Those that are chosen at first. What is about money or a person's file is left to the user. */
    fun usual(reading: List<String>) = reading.filter { USUAL.containsMatchIn(it.substringBefore(':')) && ':' in it }.ifEmpty { reading }
    /** What the sign-in asks for: the [chosen] ones, and to stay signed in. */
    fun ask(all: List<String>, chosen: List<String>) = (chosen + listOf(STAY).filter { it in all }).joinToString(" ")
}
