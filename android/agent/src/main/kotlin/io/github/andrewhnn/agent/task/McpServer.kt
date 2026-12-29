package io.github.andrewhnn.agent.task

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import kotlin.concurrent.thread

/** Tools that agy may use, in the shape that MCP wants. */
interface Offered {
    /** An answer to a call has gone out, and it was no error. */
    fun sent() = Unit

    fun list(): JSONArray
    fun call(name: String, args: JSONObject): String = error("No text answer")
    fun content(name: String, args: JSONObject): JSONArray = JSONArray().put(block(call(name, args)))
}

private fun block(text: String) = JSONObject().put("type", "text").put("text", text)

internal fun Offered.result(name: String, args: JSONObject): JSONObject {
    val reply = runCatching { content(name, args) }
    return JSONObject().put("isError", reply.isFailure).put("content", reply.getOrElse {
        JSONArray().put(block("That failed: ${it.message}"))
    })
}

/**
 * Offers [tools] to agy over MCP (Streamable HTTP, plain JSON answers), for as long as one task runs. Only this phone can
 * reach it, and only with [token], because other apps can reach local ports too.
 */
class McpServer(private val tools: Offered) : AutoCloseable {
    val token = UUID.randomUUID().toString()
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${socket.localPort}/mcp"

    init {
        thread(name = "mcp") {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: continue
                thread { client.use { runCatching { serve(it) }.onFailure { e -> Log.w("AgentProbe", "MCP request failed", e) } } }
            }
        }
    }

    override fun close() = socket.close()

    private fun serve(client: Socket) {
        client.soTimeout = 30_000
        val input = client.getInputStream().buffered()
        val method = line(input).substringBefore(' ')
        val headers = generateSequence { line(input).ifEmpty { null } }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        if (!MessageDigest.isEqual(headers["authorization"].orEmpty().toByteArray(), "Bearer $token".toByteArray())) return answer(client, "401 Unauthorized")
        if (method != "POST") return answer(client, "405 Method Not Allowed")
        val size = headers["content-length"]?.toIntOrNull() ?: return answer(client, "411 Length Required")
        if (size > 1_000_000) return answer(client, "413 Content Too Large")
        val body = ByteArray(size)
        var at = 0
        while (at < size) { val n = input.read(body, at, size - at); if (n < 0) return; at += n }
        if (socket.isClosed) return
        val request = JSONObject(body.decodeToString())
        val reply = reply(request) ?: return answer(client, "202 Accepted")
        if (socket.isClosed) return
        answer(client, "200 OK", reply.toString())
        if (request.optString("method") == "tools/call" && reply.optJSONObject("result")?.optBoolean("isError") == false) tools.sent()
    }

    /** Null for a notification, which gets no answer. */
    private fun reply(request: JSONObject): JSONObject? {
        val id = request.opt("id") ?: return null
        val params = request.optJSONObject("params") ?: JSONObject()
        val result = when (request.optString("method")) {
            "initialize" -> JSONObject().put("protocolVersion", params.optString("protocolVersion"))
                .put("capabilities", JSONObject().put("tools", JSONObject()))
                .put("serverInfo", JSONObject().put("name", "phone").put("version", "1"))
            "tools/list" -> JSONObject().put("tools", tools.list())
            "tools/call" -> tools.result(params.optString("name"), params.optJSONObject("arguments") ?: JSONObject())
            "ping" -> JSONObject()
            else -> return JSONObject().put("jsonrpc", "2.0").put("id", id).put("error", JSONObject().put("code", -32601).put("message", "Unknown method"))
        }
        return JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)
    }

    private fun answer(client: Socket, status: String, body: String = "") {
        val bytes = body.toByteArray()
        client.getOutputStream().apply {
            write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes)
            flush()
        }
    }

    private fun line(input: InputStream): String {
        val out = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) out.append(c.toChar())
            check(out.length < 16_000) { "Header too long" }
        }
        return out.toString()
    }
}
