package io.github.andrewhnn.agent.mcp

import io.github.andrewhnn.agent.task.Ask
import io.github.andrewhnn.agent.task.Offered
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.Shape
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lets Gemini find a look-up that a service hasn't written down. It gets the question without the names in it ([Names]), and what the
 * service can do. It never gets anything that the service holds: [wanted] is run by [Lookup] after Gemini is done, and Gemma reads the result.
 */
class Finder(private val tools: List<Tool>, private val ask: (String, JSONObject) -> Reply) : Offered {
    /** What Gemini chose. */
    @Volatile var wanted: Wanted? = null
        private set
    private var calls = 0
    /** Tools that only tell what the service can do. */
    private val manuals = tools.filter { manual(it) }

    override fun list(): JSONArray = JSONArray().apply {
        if (manuals.isEmpty()) put(tool("list_tools", "Lists what the service can look up.", JSONObject()))
        for (t in manuals) put(tool(t.name, t.about.take(1_500), t.schema.optJSONObject("properties") ?: JSONObject(), t.schema.optJSONArray("required").strings()))
        put(tool("look_up", "Always last. Hands over the one look-up that answers the question. Agent runs it after you are done, and answers with whether it was accepted.",
            JSONObject().put("tool", JSONObject().put("type", "string")).put("arguments", JSONObject().put("type", "object")), listOf("tool", "arguments")))
    }

    @Synchronized
    override fun call(name: String, args: JSONObject): String {
        if (++calls > MOST) return "That were too many calls. Call look_up now, or end."
        if (name == "look_up") {
            val tool = tools.firstOrNull { it.name == args.optString("tool") } ?: return "There is no such tool. The tools: ${tools.filter { it !in manuals }.joinToString { it.name }}"
            val arguments = args.optJSONObject("arguments") ?: return "arguments has to be an object."
            if (!Looks.only(tool, arguments)) return "Only look-ups are accepted: a GET operation with path_params and query, or a tool that only reads."
            wanted = Wanted(tool.name, JSONObject(arguments.toString()))
            return "Accepted. You are done."
        }
        if (name == "list_tools") return tools.filter { it.reads }.joinToString("\n") { "${it.name}: ${it.about.lineSequence().first().take(200)} Arguments: ${it.schema.optJSONObject("properties")?.toString().orEmpty().take(600)}" }.ifEmpty { "Nothing." }
        val manual = manuals.firstOrNull { it.name == name } ?: return "There is no tool called $name."
        return ask(manual.name, args).text.take(14_000)
    }

    private fun tool(name: String, about: String, fields: JSONObject, required: List<String> = emptyList()) = JSONObject().put("name", name).put("description", about)
        .put("inputSchema", JSONObject().put("type", "object").put("properties", fields).put("required", JSONArray(required)))

    companion object {
        private const val MOST = 15
        /** "find_operations", "describe_operation". Anything else could return what the service holds. */
        private val MANUAL = Regex("(?:find|search|list|describe|get)_(?:operations?|endpoints?|tools?|schemas?)$")

        fun manual(tool: Tool) = MANUAL.containsMatchIn(tool.name)

        /** What Gemini is told. [goal] has no names in it any more. */
        fun prompt(service: String, goal: String, today: String) = """You find the one look-up in the service $service that answers a question. You don't answer the question, and you don't see the result.
1. Find the operation that has the answer, and read its description.
2. Call look_up once with the tool that runs it and its arguments.
Rules:
- Only look-ups: operations that read. When the question wants something changed, or nothing fits, end without look_up.
- NAME1, NAME2 and so on stand for names that you don't get. Use them where a name belongs, also where the service wants a key: Agent replaces them.
- Where a key of the signed-in user belongs, write "me".
- Every other key is unknown to you, so choose a look-up that does without it.
- Use the filters that the question asks for. Write times with their offset.
It is now $today.

Question: $goal"""
    }
}

/** Takes the names out of a question before Gemini gets it, and puts them back into what Gemini chose. */
class Names(goal: String, ask: Ask) {
    private val names: List<String>
    /** The question with NAME1 for the first name. */
    val hidden: String
    /** False when Gemma gave no answer, and then nothing may go out. */
    val sure: Boolean

    init {
        val said = Plan.json(ask("""Find the names in a user's question.
- A name is what a person, a class, a group, a place or a thing is called, also when it is written in small letters. Numbers of phones and accounts count too.
- `names`: each name exactly as the question writes it. Empty when there are none.
Shape: {"names": [<text>]}""", "Question: $goal", Shape.all("names" to Shape.TEXTS)))
        val found = said?.optJSONArray("names").strings().map { it.trim() }.filter { it.isNotEmpty() }
        // Gemma likes to write "linh" as "Linh". The question's own spelling is what has to go.
        val told = found.mapNotNull { name -> goal.indexOf(name, ignoreCase = true).takeIf { it >= 0 }?.let { goal.substring(it, it + name.length) } }
        // A name that isn't in the question as Gemma wrote it would still be in there.
        sure = said?.optJSONArray("names") != null && told.size == found.size
        // Gemma can miss one. A capital inside a sentence, a long number or an address is hidden whatever it says.
        val seen = (CAPITALS.findAll(goal).map { if (it.range.first == 0) FIRST.replace(it.value, "") else it.value }.filter { it.isNotEmpty() && !COMMON.matches(it) } + OTHER.findAll(goal).map { it.value })
        names = (told + seen).distinct().sortedByDescending { it.length }
        hidden = names.foldIndexed(goal) { i, text, name -> text.replace(Regex("(?<![\\p{L}\\p{N}])${Regex.escape(name)}(?=s?(?![\\p{L}\\p{N}]))", RegexOption.IGNORE_CASE), "NAME${i + 1}") }
    }

    fun restore(wanted: Wanted): Wanted {
        var text = wanted.arguments.toString()
        // From the last, so that NAME1 doesn't match in NAME12.
        for (i in names.indices.reversed()) text = text.replace("NAME${i + 1}", JSONObject.quote(names[i]).drop(1).dropLast(1))
        return wanted.copy(arguments = JSONObject(text))
    }

    private companion object {
        val CAPITALS = Regex("\\p{Lu}[\\p{L}\\p{N}]*(?: \\p{Lu}[\\p{L}\\p{N}]*)*")
        /** How a question can begin. Any other first word may be a name. */
        val FIRST = Regex("^(?:What|Which|Who|Whose|When|Where|Why|How|Is|Are|Was|Were|Do|Does|Did|Has|Have|Can|Could|Will|Would|Should|Show|List|Find|Tell|Give|Get|Look|Check|Count|Search|Any|All|The|My|I|In|On|At|For|From|Of|Please|Today|Tomorrow|Yesterday|This|Next|Last|" +
            "Có|Cho|Hôm|Ngày|Tuần|Tháng|Khi|Lúc|Ai|Tôi|Mình|Em|Bao|Mấy|Xem|Tìm|Kiểm|Liệt|Danh|Lớp|Lịch|Sáng|Chiều|Tối|Mai|Trong|Những|Các|Số)(?![\\p{L}\\p{N}]) ?")
        val COMMON = Regex("I|Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|January|February|March|April|May|June|July|August|September|October|November|December")
        val OTHER = Regex("\\S+@\\S+|\\+?\\d[\\d .-]{6,}\\d")
    }
}
