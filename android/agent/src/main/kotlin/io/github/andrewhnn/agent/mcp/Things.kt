package io.github.andrewhnn.agent.mcp

import org.json.JSONArray
import org.json.JSONObject

/**
 * One thing that a service can tell about and act on, such as a lamp: its fields the way the service names them. Read from a list in YAML,
 * which is how services for a home write what they have.
 */
data class Thing(val fields: Map<String, String>) {
    /** A thing can have more names, and the first is its own. */
    val name get() = (fields["names"] ?: fields["name"]).orEmpty().substringBefore(", ")
    val area get() = (fields["areas"] ?: fields["area"]).orEmpty().substringBefore(", ")
    val domain get() = fields["domain"].orEmpty()
    val state get() = fields["state"].orEmpty() + fields["unit_of_measurement"]?.let { " $it" }.orEmpty()

    /** Opening these can let someone in or do damage, so Agent leaves them to the user. */
    val guarded get() = domain in GUARDED || fields["device_class"].orEmpty() in DOORS ||
        domain !in HARMLESS && (fields["names"] ?: name).let { opens(it) && !LAMP.containsMatchIn(it) }

    fun row() = Row(fields.entries.joinToString("; ") { "${it.key.replace('_', ' ')}: ${it.value}" }.take(Data.LINE), listOf(name, area, state).filter { it.isNotEmpty() }.joinToString(", "))

    companion object {
        private val GUARDED = setOf("lock", "alarm_control_panel", "valve")
        private val DOORS = setOf("door", "garage", "garage_door", "gate", "lock")
        private val DOOR = Regex("door|garage|(?<!\\p{L})(?:gates?|(?:un)?lock(?:s|ed)?|alarm(?! clock)|valves?|siren)(?!\\p{L})|cửa(?! sổ)|cổng|kho[áa](?!\\p{L})|khóa|báo động|van (?:nước|ga)", RegexOption.IGNORE_CASE)
        /** A lock is often built in as a plain switch, a script or a button. A lamp called "Garage" is still a lamp. */
        private val HARMLESS = setOf("light", "fan", "climate", "media_player", "sensor", "binary_sensor", "vacuum", "weather", "person")
        private val LAMP = Regex("light|lamp|đèn|(?<!\\p{L})(?:fan|quạt)(?!\\p{L})", RegexOption.IGNORE_CASE)

        /** Whether [name], of a thing or of a tool, is about something that lets people in or keeps them out. */
        fun opens(name: String) = DOOR.containsMatchIn(name.replace('_', ' '))
        private val FIELD = Regex("^( *)(- )?([A-Za-z_]+):(?: (.*))?$")

        /** The tool that lists what a service has, by name and by place or kind, and that needs nothing to do so. */
        fun lister(tools: List<Tool>) = tools.firstOrNull { t -> t.reads && t.schema.optJSONArray("required").strings().isEmpty() && t.schema.optJSONObject("properties")?.let { it.has("name") && (it.has("area") || it.has("domain")) } == true }

        fun read(text: String): List<Thing> {
            // The list can be the one long text inside an answer in JSON.
            val list = (Data.json(text) as? JSONObject)?.let { o -> o.keys().asSequence().singleOrNull()?.let { o.opt(it) as? String } } ?: text
            val all = mutableListOf<LinkedHashMap<String, String>>()
            var last = ""
            for (line in list.lines()) {
                val m = FIELD.find(line)
                if (m != null && m.groupValues[2].isNotEmpty()) all += LinkedHashMap<String, String>()
                val thing = all.lastOrNull() ?: continue
                if (m != null) { last = m.groupValues[3]; thing[last] = m.groupValues[4].trim() }
                // A long value goes on in the next line.
                else if (line.isNotBlank() && last in thing) thing[last] = (thing[last] + " " + line.trim()).trim()
            }
            return all.map { t -> Thing(t.mapValues { bare(it.value) }.filterValues { it.isNotEmpty() }) }.filter { it.name.isNotEmpty() }
        }

        private fun bare(s: String) = when {
            s.length > 1 && s.startsWith("'") && s.endsWith("'") -> s.drop(1).dropLast(1).replace("''", "'")
            s.length > 1 && s.startsWith("\"") && s.endsWith("\"") -> runCatching { JSONArray("[$s]").getString(0) }.getOrDefault(s)
            else -> s
        }

        private val COMMON = setOf("the", "in", "on", "off", "at", "of", "to", "all", "my", "is", "turn")

        /** What [goal] is likely about comes first, because Gemma can't see everything in a big home. */
        fun sorted(things: List<Thing>, goal: String): List<Thing> {
            val said = Lookup.plain(goal)
            val words = said.split(' ').filter { it.length > 1 && it !in COMMON }.toSet()
            val kinds = Topics.kinds(said)
            return things.sortedByDescending { t -> 3 * (if (t.domain in kinds || t.fields["device_class"] in kinds) 1 else 0) + Lookup.plain("${t.fields["names"] ?: t.name} ${t.area}").split(' ').toSet().count { it in words } }
        }
    }
}
