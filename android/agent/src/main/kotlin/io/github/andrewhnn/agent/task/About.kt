package io.github.andrewhnn.agent.task

import org.json.JSONObject
import java.text.Normalizer

/**
 * One line of "About you", sorted by what it is about. The model sorts each line once. After that code knows which kind of task it
 * belongs to: [Type.PLACE] and [Type.RIDE] fill in fields of a ride, and the model only sees the lines that fit the task.
 */
class About(val line: String, val type: Type, private val details: JSONObject = JSONObject()) {
    enum class Type(val says: String, val kinds: Set<Plan.Kind>) {
        PLACE("the real name or address of a place that the user has a word for, such as home or school.", setOf(Plan.Kind.RIDE, Plan.Kind.LOOKUP, Plan.Kind.OTHER)),
        RIDE("the vehicle or the kind of ride that the user likes.", setOf(Plan.Kind.RIDE)),
        FOOD("what the user eats or drinks, and how they like it.", setOf(Plan.Kind.ORDER)),
        OTHER("everything else about the user.", setOf(Plan.Kind.LOOKUP, Plan.Kind.OTHER)),
    }

    private fun detail(name: String) = details.optString(name).trim()

    /** Fills in what the goal of [plan] leaves open. */
    fun fill(plan: Plan) {
        if (plan.kind != Plan.Kind.RIDE) return
        val form = plan.filled
        when (type) {
            Type.PLACE -> if (same(form.optString("destination"), detail("name"))) form.put("destination", detail("place"))
            Type.RIDE -> {
                if (detail("vehicle").isNotEmpty() && !Walk.saysVehicle(plan.goal)) form.put("vehicle", detail("vehicle"))
                // A kind of ride that code doesn't know, such as "electric", counts when the goal has that word.
                if (detail("tier").isNotEmpty() && !Plan.saysTier(plan.goal) && plain(form.optString("tier")).let { it.isEmpty() || it !in plain(plan.goal) }) form.put("tier", detail("tier"))
            }
            else -> {}
        }
    }

    fun json(): String = JSONObject().put("type", type.name).put("details", details).toString()

    companion object {
        fun parse(line: String, json: String): About? = runCatching { JSONObject(json).let { About(line, Type.valueOf(it.getString("type")), it.getJSONObject("details")) } }.getOrNull()

        /** One or two short questions. Null when the model gave no usable answer. */
        fun sort(line: String, ask: Ask): About? {
            val named = Plan.json(ask("Say what a line about the user is about.\n${Type.entries.joinToString("\n") { "- ${it.name.lowercase()}: ${it.says}" }}\nShape: {\"type\": <one of these names>}",
                "Line: $line", Shape.all("type" to Shape.names(Type.entries.map { it.name.lowercase() }))))?.optString("type").orEmpty().trim()
            val details = when (val type = Type.entries.firstOrNull { it.name.equals(named, ignoreCase = true) }) {
                // "Trường: ..." says it already.
                Type.PLACE -> NAMED.matchEntire(line)?.let { JSONObject().put("name", it.groupValues[1].trim()).put("place", it.groupValues[2].trim()) } ?: Plan.json(ask("Take a place from a line about the user. Copy the words of the line.\n- `name`: the user's own word for it, such as \"home\".\n- `place`: its real name or its address.\nShape: {\"name\": <text>, \"place\": <text>}",
                    "Line: $line", Shape.all("name" to Shape.TEXT, "place" to Shape.TEXT)))
                    // Only the user's own words may end up in a search.
                    ?.takeIf { d -> listOf("name", "place").all { d.optString(it).isNotBlank() && plain(line).contains(plain(d.optString(it))) } }
                Type.RIDE -> Plan.json(ask("Take the ride that the user likes from a line about them. Include the fields that the line mentions.\n- vehicle: bike or car.\n- tier: normal for the standard kind, premium for a better one, cheapest for the lowest price.\nShape: one object with these fields",
                    "Line: $line", Shape.some("vehicle" to Shape.names(listOf("bike", "car")), "tier" to Shape.names(listOf("normal", "premium", "cheapest")))))
                null -> return null
                else -> return About(line, type)
            }
            return details?.let { About(line, Type.valueOf(named.uppercase()), it) }
        }

        /** Whether [goal] uses the user's word that [line] explains. A question about the battery needs no address. */
        fun needed(line: String, goal: String) = Wish.words(line.substringBefore(':')).any { it.length > 2 && it in Wish.words(goal) }

        private val NAMED = Regex("([^:]{1,30}):\\s*(\\S.*)")
        private fun same(a: String, b: String) = plain(a).let { it.isNotEmpty() && (it == plain(b) || it in Walk.SCHOOL && plain(b) in Walk.SCHOOL) }
        private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().trim()
    }
}
