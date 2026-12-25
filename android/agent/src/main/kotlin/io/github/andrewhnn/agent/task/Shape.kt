package io.github.andrewhnn.agent.task

import org.json.JSONArray
import org.json.JSONObject

/** One question for the model. [Shape] is the JSON schema that its answer has to fit. */
fun interface Ask {
    operator fun invoke(rules: String, situation: String, shape: String): String
}

/**
 * JSON schemas for the model's answers. A free answer is checked with [fits], and one that doesn't fit is asked for again so that the
 * model can only write text that does. So an answer is always readable and never names a line that isn't there. It can still be wrong, so every question keeps a way to say "none of these". The schemas are
 * plain text, because the fields are written in the order they stand in and org.json doesn't promise to keep it.
 */
object Shape {
    /** Written the way models write JSON, and without room for endless spaces and line breaks. */
    private const val STYLE = """"x-guidance":{"whitespace_flexible":false,"key_separator":": ","item_separator":", "}"""

    /** The limit and the one of [TEXTS] make sure that an answer ends before the tokens do. */
    const val TEXT = """{"type":"string","maxLength":200}"""
    const val NUMBER = """{"type":"integer"}"""
    const val TEXTS = """{"type":"array","items":{"type":"string","minLength":1,"maxLength":60},"maxItems":6}"""
    /** Any object, for a form that only another app knows. */
    const val ANY = """{$STYLE,"type":"object"}"""
    val YES = all("yes" to """{"type":"boolean"}""")

    /** An object that has every one of [fields]. */
    fun all(vararg fields: Pair<String, String>) = fields(fields.toList(), fields.map { it.first })
    /** An object that can leave out any of [fields], because the user doesn't mention everything. */
    fun some(vararg fields: Pair<String, String>) = fields(fields.toList(), emptyList())

    /** An object that needs only the first of [fields]. With no lines to name there is nothing to say about them either. */
    fun first(vararg fields: Pair<String, String>) = fields(fields.toList(), listOf(fields[0].first))

    fun names(names: Collection<String>) = names.joinToString(",", """{"enum":[""", "]}") { "\"$it\"" }
    fun numbers(numbers: Iterable<Int>) = numbers.joinToString(",", """{"enum":[""", "]}")
    /**
     * Whether [answer] is JSON that has the fields of [shape], with a choice for each name. A number that isn't among the choices, or
     * one written as "L3", still fits: the code that asked takes a line that isn't there for none. Forced to choose again, the model
     * would only name a line that is there and wrong.
     */
    fun fits(answer: String, shape: String): Boolean {
        val said = Plan.json(answer) ?: return false
        val schema = JSONObject(shape)
        val fields = schema.optJSONObject("properties") ?: return true
        val required = schema.optJSONArray("required")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
        return required.all { said.has(it) && !said.isNull(it) } && said.keys().asSequence().all { name -> said.isNull(name) || fields.optJSONObject(name)?.let { fits(said.get(name), it) } != false }
    }

    private fun fits(value: Any, field: JSONObject): Boolean = when {
        field.has("enum") && field.getJSONArray("enum").let { it.length() > 0 && it.get(0).toString().toIntOrNull() != null } -> value.toString().any { it.isDigit() }
        field.has("enum") -> field.getJSONArray("enum").let { a -> (0 until a.length()).any { a.get(it).toString().equals(value.toString().trim(), ignoreCase = true) } }
        field.optString("type") == "array" -> value is JSONArray && field.optJSONObject("items").let { item -> item == null || (0 until value.length()).all { fits(value.get(it), item) } }
        field.optString("type") == "boolean" -> value.toString().lowercase() in listOf("true", "false")
        field.optString("type") == "integer" -> value.toString().any { it.isDigit() }
        else -> value !is JSONObject && value !is JSONArray && value.toString().trim().length >= field.optInt("minLength")
    }

    /** Some of [numbers], or none. */
    fun list(numbers: Collection<Int>) = """{"type":"array","items":${numbers(numbers)},"maxItems":$MOST}"""

    /** More lines than this don't answer one question. */
    const val MOST = 20

    private fun fields(fields: List<Pair<String, String>>, required: List<String>) =
        fields.joinToString(",", """{$STYLE,"type":"object","properties":{""", "}") { (name, shape) -> "\"$name\":$shape" } +
            required.joinToString(",", ""","required":[""", """],"additionalProperties":false}""") { "\"$it\"" }
}
