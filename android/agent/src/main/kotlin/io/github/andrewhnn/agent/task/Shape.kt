package io.github.andrewhnn.agent.task

/** One question for the model. [Shape] is the JSON schema that its answer has to fit. */
fun interface Ask {
    operator fun invoke(rules: String, situation: String, shape: String): String
}

/**
 * JSON schemas for the model's answers. The model can only write text that fits, so an answer is always readable and never
 * names a line that isn't there. It can still be wrong, so every question keeps a way to say "none of these". The schemas are
 * plain text, because the fields are written in the order they stand in and org.json doesn't promise to keep it.
 */
object Shape {
    /** Written the way models write JSON, and without room for endless spaces and line breaks. */
    private const val STYLE = """"x-guidance":{"whitespace_flexible":false,"key_separator":": ","item_separator":", "}"""

    /** The limit and the one of [TEXTS] make sure that an answer ends before the tokens do. */
    const val TEXT = """{"type":"string","maxLength":200}"""
    const val NUMBER = """{"type":"integer"}"""
    const val TEXTS = """{"type":"array","items":{"type":"string","maxLength":60},"maxItems":6}"""
    /** Any object, for a form that only another app knows. */
    const val ANY = """{$STYLE,"type":"object"}"""
    val YES = all("yes" to """{"type":"boolean"}""")

    /** An object that has every one of [fields]. */
    fun all(vararg fields: Pair<String, String>) = fields(fields.toList(), fields.map { it.first })
    /** An object that can leave out any of [fields], because the user doesn't mention everything. */
    fun some(vararg fields: Pair<String, String>) = fields(fields.toList(), emptyList())

    fun names(names: Collection<String>) = names.joinToString(",", """{"enum":[""", "]}") { "\"$it\"" }
    fun numbers(numbers: Iterable<Int>) = numbers.joinToString(",", """{"enum":[""", "]}")
    /** Some of [numbers], or none. */
    fun list(numbers: Collection<Int>) = """{"type":"array","items":${numbers(numbers)},"maxItems":$MOST}"""

    /** More lines than this don't answer one question. */
    const val MOST = 20

    private fun fields(fields: List<Pair<String, String>>, required: List<String>) =
        fields.joinToString(",", """{$STYLE,"type":"object","properties":{""", "}") { (name, shape) -> "\"$name\":$shape" } +
            required.joinToString(",", ""","required":[""", """],"additionalProperties":false}""") { "\"$it\"" }
}
