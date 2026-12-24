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
     * A JSON list of `{app, id, enabled, parameters: [{name, type, required}]}`. Descriptions are dropped:
     * nothing needs them, and all of them may be too much for one call between processes.
     */
    fun list(): String {
        val out = run(listOf("cmd", "app_function", "list-app-functions", "--user", USER))
        val found = JSONArray()
        collect(JSONTokener(out).nextValue(), "", found)
        return found.toString()
    }

    fun call(app: String, id: String, arguments: String): String {
        // A value starting with "-" would be read as an option.
        require(PACKAGE.matches(app) && ID.matches(id) && arguments.startsWith("{")) { "Not a function call." }
        val out = run(listOf("cmd", "app_function", "execute-app-function", "--user", USER,
            "--package", app, "--function", id, "--parameters", arguments))
        // The whole answer goes through Binder, which fails near 1 MB.
        return out.take(MAX_RESULT)
    }

    /**
     * Finds every object with a function id, wherever it sits, because the layout of the listing differs between
     * Android versions. A package comes from the object itself or from the key or object around it.
     */
    private fun collect(v: Any?, app: String, into: JSONArray) {
        if (v is JSONArray) (0 until v.length()).forEach { collect(v.opt(it), app, into) }
        if (v !is JSONObject) return
        val here = text(v, "packageName", "package") ?: app
        val id = text(v, "functionIdentifier", "functionId", "id")
        if (id != null && ID.matches(id) && PACKAGE.matches(here) && !v.has("dataType")) {
            val enabled = listOf("enabled", "isEnabled", "enabledByDefault").firstNotNullOfOrNull { single(v.opt(it)) as? Boolean }
            into.put(JSONObject().put("app", here).put("id", id).put("enabled", enabled ?: true).put("parameters", parameters(v)))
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
            val type = text(p, "type") ?: p.optJSONObject("dataType")?.let { text(it, "type") }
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
            if (!process.waitFor(40, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                error("No answer in 40 s.")
            }
            readers.forEach { it.join(5_000) }
            // Some shell commands report a failure only as text on the error stream.
            check(process.exitValue() == 0 && out.isNotBlank()) { errors.ifBlank { out }.trim().take(300).ifEmpty { "No answer." } }
            return out
        }
    }
}
