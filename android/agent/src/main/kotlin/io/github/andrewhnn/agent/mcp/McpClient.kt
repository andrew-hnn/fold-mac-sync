package io.github.andrewhnn.agent.mcp

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI

/** The server wants the user to sign in. [metadata] is where it says how, when it names that. */
class SignInNeeded(val metadata: String? = null) : IOException("Sign in to this service again in Setup.")

/** One thing a server can do. [reads] when the server says that it changes nothing, and [title] is what the user sees. */
data class Tool(val name: String, val about: String, val schema: JSONObject, val reads: Boolean, val title: String = plain(name)) {
    companion object {
        fun plain(name: String) = name.replace(Regex("[_-]+"), " ").trim()

        /** Whether the tool called [name] is still what it was when the user connected the service: there, not writing where it only read, and with the same fields. */
        fun same(before: List<Tool>, now: List<Tool>, name: String): Boolean {
            val was = before.firstOrNull { it.name == name } ?: return false
            val tool = now.firstOrNull { it.name == name } ?: return false
            return if (was.reads) tool.reads else tool.schema.optJSONObject("properties").toString() == was.schema.optJSONObject("properties").toString()
        }
    }
}

/** A service no longer offers what the user connected, so nothing was sent. */
class Changed(service: String) : IOException() {
    override val message = "$service has changed what it can do, so nothing was sent. Connect it again in Setup, under Services."
}

/** What a tool gave back. [failed] when the server says that it didn't work. */
data class Reply(val text: String, val failed: Boolean)

/**
 * Talks to one MCP server over Streamable HTTP. Servers up to the version of 2025-11-25 want a handshake first, newer ones refuse it, so
 * [start] finds out which kind it is. [token] is the sign-in, or null for a server without one.
 */
class McpClient(private val url: String, private val token: () -> String? = { null }) {
    private var session: String? = null
    private var version = HANDSHAKE
    private var modern = false
    private var last = 0
    /** What the server says about how to use it. It can name pages of [resources]. */
    var instructions = ""
        private set

    fun start() {
        val hello = try {
            request("initialize", JSONObject().put("protocolVersion", HANDSHAKE).put("capabilities", JSONObject()).put("clientInfo", CLIENT))
        } catch (e: SignInNeeded) { throw e } catch (e: Refused) {
            if (e.status !in listOf(200, 400, 404, 405)) throw e
            modern = true
            version = NEWEST
            runCatching { request("server/discover", JSONObject()) }.getOrElse { if (it is SignInNeeded) throw it else throw e }
        }
        instructions = hello.optString("instructions")
        if (modern) return
        version = hello.optString("protocolVersion").ifEmpty { HANDSHAKE }
        send(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"), null)
    }

    fun tools(): List<Tool> = all("tools/list", "tools").map { t ->
        Tool(t.getString("name"), t.optString("description"), t.optJSONObject("inputSchema") ?: JSONObject(), t.optJSONObject("annotations")?.optBoolean("readOnlyHint") == true,
            t.optString("title").ifEmpty { t.optJSONObject("annotations")?.optString("title").orEmpty() }.ifEmpty { Tool.plain(t.getString("name")) })
    }

    /** The addresses of the server's own pages. Not every server has any. */
    fun resources(): List<String> = try { all("resources/list", "resources").map { it.getString("uri") } } catch (e: Refused) { emptyList() }

    fun read(uri: String): String = texts(request("resources/read", JSONObject().put("uri", uri)).optJSONArray("contents"))

    fun call(tool: String, arguments: JSONObject): Reply {
        val result = request("tools/call", JSONObject().put("name", tool).put("arguments", arguments))
        // Agent has no form for a server's own questions.
        if (result.optString("resultType") == "input_required") return Reply("The service asks for something that Agent can't answer.", true)
        val text = texts(result.optJSONArray("content"))
        return Reply(text.ifBlank { result.opt("structuredContent")?.toString().orEmpty() }, result.optBoolean("isError"))
    }

    private fun texts(parts: JSONArray?) = parts.objects().map { it.optString("text") }.filter { it.isNotEmpty() }.joinToString("\n")

    private fun all(method: String, name: String): List<JSONObject> {
        val found = mutableListOf<JSONObject>()
        var cursor: String? = null
        // A server that never ends its list must not keep Agent here.
        for (page in 1..20) {
            val result = request(method, JSONObject().apply { cursor?.let { put("cursor", it) } })
            found += result.optJSONArray(name).objects()
            cursor = if (result.isNull("nextCursor")) break else result.getString("nextCursor").ifEmpty { null } ?: break
        }
        return found
    }

    private fun request(method: String, params: JSONObject): JSONObject {
        val id = ++last
        if (modern) params.put("_meta", JSONObject().put("$META/protocolVersion", version).put("$META/clientCapabilities", JSONObject()).put("$META/clientInfo", CLIENT))
        val answer = send(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params), id) ?: throw Refused(200, "The service gave no answer.")
        answer.optJSONObject("error")?.let { throw Refused(200, it.optString("message").ifBlank { "The service refused the request." }) }
        return answer.optJSONObject("result") ?: JSONObject()
    }

    /** The answer to [id], or null when it is a notification. */
    private fun send(message: JSONObject, id: Int?): JSONObject? {
        val method = message.getString("method")
        val http = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            http.requestMethod = "POST"
            http.doOutput = true
            // The sign-in must not follow to another address.
            http.instanceFollowRedirects = false
            http.connectTimeout = 15_000
            http.readTimeout = 40_000
            http.setRequestProperty("Content-Type", "application/json")
            http.setRequestProperty("Accept", "application/json, text/event-stream")
            http.setRequestProperty("User-Agent", "Agent")
            http.setRequestProperty("Mcp-Method", method)
            message.optJSONObject("params")?.let { p -> p.optString("name").ifEmpty { p.optString("uri") } }?.takeIf { it.isNotEmpty() && it.all { c -> c in ' '..'~' } }
                ?.let { http.setRequestProperty("Mcp-Name", it) }
            if (method != "initialize") http.setRequestProperty("MCP-Protocol-Version", version)
            session?.let { http.setRequestProperty("Mcp-Session-Id", it) }
            token()?.let { http.setRequestProperty("Authorization", "Bearer $it") }
            http.outputStream.use { it.write(message.toString().toByteArray()) }
            val status = http.responseCode
            if (status == 401) throw SignInNeeded(http.getHeaderField("WWW-Authenticate")?.let { METADATA.find(it)?.groupValues?.get(1) })
            if (status == 403) throw Refused(status, "The service doesn't allow this for your sign-in.")
            if (status !in 200..299) throw Refused(status, "The service answered with HTTP $status.")
            http.getHeaderField("Mcp-Session-Id")?.let { session = it }
            if (id == null) return null
            return http.inputStream.use { if (http.contentType.orEmpty().startsWith("text/event-stream")) event(it, id) else JSONObject(whole(it)) }
        } finally { http.disconnect() }
    }

    /** The one message in a stream of events that answers [id]. */
    private fun event(stream: InputStream, id: Int): JSONObject? {
        val data = StringBuilder()
        var size = 0
        val lines = stream.bufferedReader()
        while (true) {
            val line = lines.readLine()
            if (line == null || line.isEmpty()) {
                val message = if (data.isEmpty()) null else runCatching { JSONObject(data.toString()) }.getOrNull()
                data.clear()
                if (message != null && message.optString("id") == "$id" && !message.has("method")) return message
                if (line == null) return null
            } else if (line.startsWith("data:")) {
                size += line.length
                if (size > MOST) throw IOException("The service sent too much.")
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").removePrefix(" "))
            }
        }
    }

    companion object {
        /** The newest version with a handshake that every server of that time knows. */
        private const val HANDSHAKE = "2025-06-18"
        private const val NEWEST = "2026-07-28"
        private const val META = "io.modelcontextprotocol"
        private const val MOST = 2_000_000
        private val CLIENT get() = JSONObject().put("name", "Agent").put("version", "1")
        private val METADATA = Regex("resource_metadata=\"([^\"]+)\"")

        fun whole(stream: InputStream): String {
            val out = java.io.ByteArrayOutputStream()
            val part = ByteArray(16_384)
            while (true) {
                val n = stream.read(part)
                if (n < 0) return out.toString("UTF-8")
                out.write(part, 0, n)
                if (out.size() > MOST) throw IOException("The service sent too much.")
            }
        }
    }
}

/** The server answered, and it was a no. [status] is the one of HTTP. */
class Refused(val status: Int, why: String) : IOException(why)

fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotEmpty() }
