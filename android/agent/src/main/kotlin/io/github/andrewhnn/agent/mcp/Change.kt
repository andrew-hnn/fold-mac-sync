package io.github.andrewhnn.agent.mcp

import io.github.andrewhnn.agent.task.Ask
import io.github.andrewhnn.agent.task.Evidence
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.Shape
import org.json.JSONArray
import org.json.JSONObject

/**
 * Changes something through a service, such as turning off a lamp. Gemma, on the phone, chooses the tool and the things from what the service
 * lists. The user sees exactly what will be sent, and nothing is sent without [confirm]. Where the service lists its things, every call names
 * one of them, so a slip can't reach a whole room.
 */
class Change(
    private val service: String,
    private val tools: List<Tool>,
    private val call: (String, JSONObject) -> Reply,
    private val ask: Ask,
    private val confirm: (String) -> Boolean,
    private val say: (String) -> Unit = {},
    /** Told before each call how many are on their way by then, and of how many. */
    private val sending: (Int, Int) -> Unit = { _, _ -> },
) {
    /** What came of [goal], or null when no tool does what it asks. */
    fun make(goal: String): String? {
        val tool = choose(goal) ?: return null
        val fields = tool.schema.optJSONObject("properties") ?: JSONObject()
        say("Change: ${tool.name}")
        if (Thing.opens(tool.name) || Thing.opens(tool.title)) return left(tool.title)
        val lister = Thing.lister(tools).takeIf { fields.has("name") }
        var things = emptyList<Thing>()
        if (lister != null) {
            val reply = call(lister.name, JSONObject())
            if (reply.failed) return "$service didn't say what it has, so I changed nothing."
            things = pick(goal, tool, Thing.read(reply.text))
            if (things.isEmpty()) return "Answer: I didn't find that in $service, so I changed nothing."
            if (things.size > MOST) return "Answer: That is more than $MOST things at once, so I changed nothing. Ask for one room, or for fewer."
            things.firstOrNull { it.guarded }?.let { return left(it.name) }
        }
        val open = fields.keys().asSequence().filter { !(lister != null && it in PLACE) && !it.startsWith("preferred_") }.toList()
        val values = if (open.isEmpty()) JSONObject() else fill(goal, tool, open, fields)
        val missing = tool.schema.optJSONArray("required").strings().filter { it in open && !values.has(it) }
        if (missing.isNotEmpty() || open.isNotEmpty() && values.length() == 0) return "I need you: What should I set for ${Lookup.word(missing.firstOrNull() ?: open[0])}?"
        // Without a list of things, only the values say what it is about.
        if (lister == null) values.keys().asSequence().map { values.get(it).toString() }.firstOrNull(Thing::opens)?.let { return left(it) }
        val calls = if (lister == null) listOf(values) else things.map { t ->
            JSONObject(values.toString()).put("name", t.name).apply {
                if (t.area.isNotEmpty() && fields.has("area")) put("area", t.area)
                if (t.domain.isNotEmpty() && fields.has("domain")) put("domain", if (list(fields.optJSONObject("domain"))) JSONArray().put(t.domain) else t.domain)
            }
        }
        val told = values.keys().asSequence().map { "${Lookup.word(it)}: ${values.get(it)}" }.toList()
        val what = things.map { t -> listOf(t.name, t.area).filter { it.isNotEmpty() }.joinToString(", ") + if (t.state.isEmpty()) "" else " (now ${t.state})" }
        if (!confirm((listOf("$service: ${tool.title}") + told + what).joinToString("\n"))) return "Answer: I changed nothing."
        val done = mutableListOf<String>()
        for ((i, arguments) in calls.withIndex()) {
            val name = things.getOrNull(i)?.name ?: tool.title
            // It is never sent twice, because it may have worked although the answer got lost.
            sending(i + 1, calls.size)
            val reply = runCatching { call(tool.name, arguments) }.getOrElse { if (it is Changed) throw it; return after(done) + "I don't know whether \"$name\" worked: ${it.message}" }
            if (reply.failed || (Data.json(reply.text) as? JSONObject)?.optString("response_type") == "error") return after(done) + "$service refused \"$name\". ${reason(reply.text)}"
            done += name
        }
        return "Answer: Done. ${tool.title}: ${if (things.isEmpty()) told.joinToString(", ").ifEmpty { service } else done.joinToString(", ")}"
    }

    private fun left(name: String) = "Answer: Agent leaves locks, alarms, valves and doors to you, so I changed nothing. That includes $name."
    private fun after(done: List<String>) = if (done.isEmpty()) "" else "Only these worked: ${done.joinToString(", ")}. "
    private fun reason(text: String): String = (Data.json(text) as? JSONObject)?.let { o -> o.optString("error").ifEmpty { o.optJSONObject("speech")?.optJSONObject("plain")?.optString("speech").orEmpty() } }.orEmpty().ifEmpty { text.lineSequence().first() }.take(200)

    private fun choose(goal: String): Tool? {
        val shown = offered(tools).take(SHOWN)
        if (shown.isEmpty()) return null
        val lines = shown.mapIndexed { i, t -> "[${i + 1}] ${t.title}: ${t.about.lineSequence().first().take(110)}" }
        val said = Plan.json(ask("""Choose the action that does what a user asks for. The actions are those of the service $service.
- An action fits when it makes the change that the user wants.
- The number is 0 when the user only wants to know something, and when no action makes that change.
Shape: {"id": <the number of the action that fits, or 0>}""", "Actions:\n${lines.joinToString("\n")}\n\nRequest: $goal", Shape.all("id" to Shape.numbers(0..shown.size))))
        return said?.optString("id")?.let { NUMBER.find(it)?.value?.toIntOrNull() }?.let { shown.getOrNull(it - 1) }
    }

    private fun pick(goal: String, tool: Tool, all: List<Thing>): List<Thing> {
        val sorted = Thing.sorted(all, goal)
        val lines = sorted.map { t -> listOf(t.name, t.area, t.domain.replace('_', ' '), t.state).filter { it.isNotEmpty() }.joinToString("; ").take(140) }
        val shown = Evidence.fitting(lines)
        if (shown.isEmpty()) return emptyList()
        val said = Plan.json(ask("""Choose the things in a home that a user's request is about. Each line has a number, a name, a room, a kind and a state.
- `ids`: the numbers of the things that the user names. One thing named gives one number, and "all" in a room gives everything of that kind there.
- `ids` is empty when the things that the user names aren't in the list.
Shape: {"ids": [<numbers>]}""", "Action: ${tool.title}\nThings:\n${shown.mapIndexed { i, l -> "[${i + 1}] $l" }.joinToString("\n")}\n\nRequest: $goal", Shape.all("ids" to Shape.list(shown.indices.map { it + 1 })))) ?: return emptyList()
        return NUMBER.findAll(said.optString("ids")).mapNotNull { it.value.toIntOrNull()?.let { n -> sorted.take(shown.size).getOrNull(n - 1) } }.distinct().toList()
    }

    /** The user sees every value before it is sent, so here it only has to be of the right kind. */
    private fun fill(goal: String, tool: Tool, open: List<String>, fields: JSONObject): JSONObject {
        val lines = open.map { f -> val s = fields.optJSONObject(f); f + (choices(s).ifEmpty { null }?.let { " (${it.take(20).joinToString(", ")})" } ?: s?.optString("description")?.ifEmpty { null }?.let { " (${it.lineSequence().first().take(90)})" }.orEmpty()) }
        val answer = Plan.json(ask("""Take the details of an action from a user's request.
- Each field gets what the request says for it. Where a field lists its values, it gets the one that the request means.
- The things that it is done to are already taken care of.
- A field that the request says nothing about is left out.
Shape: {<field>: <value from the request>}""", "Action: ${tool.title}\nFields:\n${lines.joinToString("\n")}\n\nRequest: $goal", Shape.some(*open.map { it to Shape.TEXT }.toTypedArray()))) ?: return JSONObject()
        val values = JSONObject()
        for (name in open) {
            val said = answer.optString(name).trim()
            if (said.isEmpty() || answer.isNull(name) || said.equals("null", ignoreCase = true)) continue
            typed(said, fields.optJSONObject(name))?.let { values.put(name, it) }
        }
        return values
    }

    companion object {
        private const val SHOWN = 30
        private const val MOST = 10
        private val PLACE = setOf("name", "area", "floor", "domain", "device_class")
        private val NUMBER = Regex("\\d+")
        private val ASKS = Regex("(?<!\\p{L})(?:is|are|was|were|what|what's|which|how|when|where|who|why|does|do i|show|list|gì|nào|bao nhiêu|mấy|chưa|không|đang|ở đâu|khi nào)(?!\\p{L})")

        /** Whether [goal] sounds like a question. The other way is tried too, so this only decides what comes first. */
        fun question(goal: String) = ASKS.containsMatchIn(Lookup.plain(goal))

        /** The tools that can change something, and that Agent can fill in. One tool for every operation isn't among them: its name doesn't say what it would do. */
        fun offered(tools: List<Tool>) = tools.filter { t ->
            val fields = t.schema.optJSONObject("properties") ?: JSONObject()
            !t.reads && !Finder.manual(t) && !fields.has("operation") && !fields.has("action") && !t.schema.has("\$ref") &&
                t.schema.optJSONArray("required").strings().all { r -> fields.optJSONObject(r)?.let { kind(it) != "object" } == true }
        }

        private fun ways(s: JSONObject?) = s?.let { listOf(it) + it.optJSONArray("anyOf").objects() + it.optJSONArray("oneOf").objects() }.orEmpty()
        private fun kind(s: JSONObject?): String = ways(s).firstNotNullOfOrNull { w -> w.optJSONArray("type").strings().firstOrNull { it != "null" } ?: w.optString("type").takeIf { it.isNotEmpty() && it != "null" && !it.startsWith("[") } } ?: "string"
        private fun list(s: JSONObject?) = kind(s) == "array"
        private fun choices(s: JSONObject?): List<String> = ways(s).firstNotNullOfOrNull { w -> w.optJSONArray("enum").strings().ifEmpty { w.optJSONObject("items")?.optJSONArray("enum").strings() }.ifEmpty { null } }.orEmpty()

        /** [said] as the kind of value that [schema] wants, or null when it isn't one. */
        private fun typed(said: String, schema: JSONObject?): Any? {
            val options = choices(schema)
            val value = if (options.isEmpty()) said else options.firstOrNull { it.equals(said, ignoreCase = true) } ?: return null
            return when (kind(schema)) {
                "integer" -> AMOUNT.find(value)?.value?.replace(',', '.')?.toDoubleOrNull()?.let { Math.round(it).toInt() }
                "number" -> AMOUNT.find(value)?.value?.replace(',', '.')?.toDoubleOrNull()?.let { if (it % 1 == 0.0) it.toInt() else it }
                "boolean" -> value.toBooleanStrictOrNull()
                "array" -> JSONArray().put(value)
                "object" -> null
                else -> value
            }
        }
        private val AMOUNT = Regex("-?\\d+(?:[.,]\\d+)?")
    }
}
