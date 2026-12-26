package io.github.andrewhnn.agent.task

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Lists and runs other apps' AppFunctions through `cmd app_function`. Runs in Shizuku's shell process, which may call them.
 * It has no limits of its own: only [Functions] may ask it to run one.
 * [run] takes the command as separate arguments, so no shell reads them.
 */
class ShellFunctions(private val run: (List<String>) -> String = ::exec) {
    /**
     * A JSON list of `{app, id, enabled, about, parameters: [{name, type, required}]}`. Descriptions are cut short, because all of
     * them may be too much for one call between processes.
     */
    fun list(): String {
        // IllegalStateException is one of the few exceptions that cross to Agent's process.
        try {
            val out = run(listOf("cmd", "app_function", "list-app-functions", "--user", USER))
            val found = linkedMapOf<Pair<String, String>, JSONObject>()
            collect(JSONTokener(out).nextValue(), "", found)
            return JSONArray(found.values.map { it.apply { if (!has("enabled")) put("enabled", !optBoolean("off")) }.apply { remove("off") } }).toString()
        } catch (e: Exception) { error("The app functions can't be listed: ${e.message}") }
    }

    fun call(app: String, id: String, arguments: String): String {
        // A value starting with "-" would be read as an option.
        require(PACKAGE.matches(app) && ID.matches(id) && arguments.startsWith("{")) { "Not a function call." }
        val command = mutableListOf("cmd", "app_function", "execute-app-function", "--user", USER,
            "--package", app, "--function", id, "--parameters", arguments)
        // A "show" function only returns a PendingIntent. Without this the command opens nothing.
        if (Fn(app, id).name.startsWith("show")) command += listOf("--pending-intent-path", "property/androidAppfunctionsReturnValue")
        val out = try { run(command).trim() } catch (e: Exception) { error(e.message ?: "The command failed.") }
        // Errors and "Timed out" come as plain text, a result as JSON.
        check(out.startsWith("{")) { out.take(300).ifEmpty { "No answer." } }
        // The whole answer goes through Binder, which fails near 1 MB.
        return out.take(MAX_RESULT)
    }

    /**
     * Finds every object with a function id, wherever it sits, because the layout of the listing may differ between
     * Android versions. A package comes from the object itself or from the key around it. A function can appear
     * twice, as what the app declares and as its current state, so the two are merged.
     */
    private fun collect(v: Any?, app: String, into: MutableMap<Pair<String, String>, JSONObject>) {
        if (v is JSONArray) (0 until v.length()).forEach { collect(v.opt(it), app, into) }
        if (v !is JSONObject) return
        val here = text(v, "packageName", "package") ?: app
        val id = text(v, "functionIdentifier", "functionId", "id")
        if (id != null && ID.matches(id) && PACKAGE.matches(here) && !v.has("dataType")) {
            val f = into.getOrPut(here to id) { JSONObject().put("app", here).put("id", id).put("parameters", JSONArray()) }
            // Current state, which wins over the default. The numbers are assumed: 1 on, 2 off, 0 the default.
            when (val now = single(v.opt("enabled") ?: v.opt("isEnabled"))) {
                is Boolean -> f.put("enabled", now)
                is Number -> if (now.toInt() != 0) f.put("enabled", now.toInt() == 1)
            }
            if (single(v.opt("enabledByDefault")) == false) f.put("off", true)
            parameters(v).takeIf { it.length() > 0 }?.let { f.put("parameters", it) }
            text(v, "schemaName")?.let { f.put("schema", it) }
            text(v, "description")?.let { f.put("about", it.replace(Regex("\\s+"), " ").trim().take(ABOUT)) }
            return
        }
        v.keys().forEach { k -> collect(v.opt(k), if ('.' in k && PACKAGE.matches(k)) k else here, into) }
    }

    private fun parameters(function: JSONObject): JSONArray {
        val out = JSONArray()
        val list = function.optJSONArray("parameters") ?: return out
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            val name = text(p, "name") ?: continue
            val data = single(p.opt("dataType") ?: p.opt("dataTypeMetadata")) as? JSONObject
            val type = text(p, "type") ?: data?.let { text(it, "type") ?: TYPES[(single(it.opt("type")) as? Number)?.toInt()] }
            out.put(JSONObject().put("name", name).put("type", type.orEmpty())
                .put("required", (single(p.opt("isRequired") ?: p.opt("required")) as? Boolean) ?: false))
        }
        return out
    }

    /** Some listings wrap each value in a one-item list. */
    private fun single(v: Any?) = if (v is JSONArray && v.length() == 1) v.opt(0) else v

    private fun text(o: JSONObject, vararg keys: String) =
        keys.firstNotNullOfOrNull { (single(o.opt(it)) as? String)?.takeIf(String::isNotEmpty) }

    private companion object {
        /** The main user. The phone has another profile that Agent must never use. */
        const val USER = "0"
        const val MAX_RESULT = 100_000
        const val ABOUT = 160
        /** The type numbers seen on the phone. */
        val TYPES = mapOf(1 to "boolean", 7 to "int", 8 to "string", 10 to "list", 11 to "object")
        val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        val ID = Regex("[A-Za-z][A-Za-z0-9_.$#]*")

        fun exec(command: List<String>): String {
            val process = ProcessBuilder(command).start()
            var out = ""
            var errors = ""
            // Read while it runs: a full pipe would stop the command.
            val readers = listOf(
                thread { out = process.inputStream.bufferedReader().readText() },
                thread { errors = process.errorStream.bufferedReader().readText() },
            )
            // The command gives up after 30 s by itself.
            if (!process.waitFor(40, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                error("No answer in 40 s.")
            }
            readers.forEach { it.join(5_000) }
            // A failure may be only on the error stream.
            return out.ifBlank { errors }
        }
    }
}
