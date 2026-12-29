package io.github.andrewhnn.agent.mcp

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Where the user signs in for a server. [resource] is what the server calls itself, and [documents] whether an app's ID can be a web address (CIMD). */
data class Door(val issuer: String, val authorize: String, val token: String, val register: String?, val scopes: List<String>, val resource: String, val saysIssuer: Boolean, val documents: Boolean = false)

/** A sign-in. [until] is when [access] ends, in ms. */
data class Tokens(val access: String, val refresh: String?, val until: Long)

/**
 * Signs in to an MCP server the way its specification says: OAuth in the user's browser, with PKCE. Agent is a public client without a
 * secret. The browser comes back to a port that only this phone can reach.
 */
object OAuth {
    /** Fixed, because some servers only accept the exact address that was registered. */
    const val PORT = 47_119
    const val BACK = "http://127.0.0.1:$PORT/callback"
    /** Agent's own ID for servers that read who an app is from the web. The page there is android/agent/web/client.json. */
    const val ME = "https://andrew-hnn.github.io/fold-mac-sync/agent/client.json"

    /** Finds out where to sign in for the server at [url]. [metadata] is the address that its refusal named. */
    fun door(url: String, metadata: String?): Door {
        val at = URI(url)
        val root = "${at.scheme}://${at.authority}"
        val path = at.path.orEmpty().trimEnd('/')
        val about = listOfNotNull(metadata, "$root/.well-known/oauth-protected-resource$path", "$root/.well-known/oauth-protected-resource").distinct()
            .firstNotNullOfOrNull { page(it) } ?: throw IOException("This service doesn't say where to sign in.")
        val resource = about.optString("resource")
        // Otherwise a server could have Agent sign in for another one, and get that token.
        if (!within(url, resource)) throw IOException("This service names another address for its sign-in, so Agent stops.")
        val issuer = about.optJSONArray("authorization_servers").strings().firstOrNull() ?: throw IOException("This service doesn't say where to sign in.")
        val i = URI(issuer)
        val base = "${i.scheme}://${i.authority}"
        val sub = i.path.orEmpty().trimEnd('/')
        val server = listOf("$base/.well-known/oauth-authorization-server$sub", "$base/.well-known/openid-configuration$sub", "$base$sub/.well-known/openid-configuration").distinct()
            .firstNotNullOfOrNull { a -> page(a)?.takeIf { it.optString("issuer") == issuer } } ?: throw IOException("The sign-in page of this service didn't answer.")
        if ("S256" !in server.optJSONArray("code_challenge_methods_supported").strings()) throw IOException("The sign-in of this service isn't safe enough for an app (no PKCE).")
        return Door(issuer, safe(server.getString("authorization_endpoint")), safe(server.getString("token_endpoint")), server.optString("registration_endpoint").ifEmpty { null }?.let(::safe),
            about.optJSONArray("scopes_supported").strings().ifEmpty { server.optJSONArray("scopes_supported").strings() }, resource, server.optBoolean("authorization_response_iss_parameter_supported"),
            server.optBoolean("client_id_metadata_document_supported"))
    }

    /**
     * Agent's ID for [door], in the order of MCP's specification: the one that the user [typed], the web address, or registering. [registered] is
     * the ID from an earlier registration that still fits. Null when only the user can get one.
     */
    fun client(door: Door, typed: String, registered: String, scope: String, me: String = ME): String? = when {
        typed.isNotEmpty() -> typed
        door.documents && published(me) -> me
        registered.isNotEmpty() -> registered
        door.register != null -> register(door, scope)
        else -> null
    }

    /** Whether Agent's page is online and says what a server will check. Without it, registering can still work. */
    private fun published(me: String) = page(me)?.let { it.optString("client_id") == me && BACK in it.optJSONArray("redirect_uris").strings() } ?: false

    /** Tells the sign-in server about Agent once, and returns the ID it gives Agent. */
    fun register(door: Door, scope: String): String {
        val at = door.register ?: throw IOException("This service only knows apps that were set up by hand. Enter a client ID for Agent.")
        val http = open(at)
        http.requestMethod = "POST"
        http.doOutput = true
        http.setRequestProperty("Content-Type", "application/json")
        http.outputStream.use { it.write(JSONObject().put("client_name", "Agent").put("application_type", "native").put("redirect_uris", JSONArray().put(BACK))
            .put("grant_types", JSONArray().put("authorization_code").put("refresh_token")).put("response_types", JSONArray().put("code"))
            .put("token_endpoint_auth_method", "none").apply { if (scope.isNotEmpty()) put("scope", scope) }.toString().toByteArray()) }
        return answer(http).optString("client_id").ifEmpty { throw IOException("The service didn't accept Agent.") }
    }

    /**
     * Who signed in, as the token itself says, or empty when it can't be read. Nobody checks the signature here, so this may only pick
     * what the user asks to see: the service still decides what they may see.
     */
    fun subject(token: String): String = runCatching {
        JSONObject(String(java.util.Base64.getUrlDecoder().decode(token.split('.').also { check(it.size == 3) }[1]))).optString("sub")
    }.getOrDefault("")

    /** One try to sign in. [page] is what the browser opens. */
    class Try(private val door: Door, private val client: String, scope: String) {
        private val state = random()
        private val secret = random() + random()
        private val challenge = encoded(MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()))
        val page = door.authorize + (if ('?' in door.authorize) "&" else "?") + form("response_type" to "code", "client_id" to client, "redirect_uri" to BACK, "scope" to scope,
            "state" to state, "code_challenge" to challenge, "code_challenge_method" to "S256", "resource" to door.resource)

        /** Waits on [socket] until the browser comes back, and then gets the sign-in. */
        fun finish(socket: ServerSocket, until: Long, now: () -> Long = System::currentTimeMillis): Tokens {
            while (true) {
                val left = until - now()
                if (left <= 0) throw IOException("Sign-in took too long. Try again.")
                socket.soTimeout = left.toInt().coerceAtLeast(1)
                val back = try { socket.accept() } catch (e: SocketTimeoutException) { continue }
                val said = back.use { s ->
                    s.soTimeout = 5_000
                    // Any app on the phone can knock here. Only the browser knows [state].
                    val line = runCatching { s.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty().take(8_000)
                    val fields = if (line.startsWith("GET /callback?")) fields(line.substringAfter('?').substringBefore(' ')) else emptyMap()
                    val ours = MessageDigest.isEqual(fields["state"].orEmpty().toByteArray(), state.toByteArray()) &&
                        (fields["iss"]?.let { it == door.issuer } ?: !door.saysIssuer)
                    val text = if (!ours) "Not found" else if (fields["code"] != null) "You're signed in. Go back to Agent." else "That didn't work. Go back to Agent."
                    runCatching {
                        s.getOutputStream().write(("HTTP/1.1 ${if (ours) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n" +
                            "<!doctype html><meta name=viewport content=\"width=device-width\"><title>Agent</title><p style=\"font:20px sans-serif;margin:3em 1.5em\">$text</p>").toByteArray())
                    }
                    fields.takeIf { ours }
                } ?: continue
                val code = said["code"] ?: throw IOException(if (said["error"] == "access_denied") "You didn't allow it, so Agent isn't signed in." else "The service refused the sign-in.")
                return tokens(door.token, now, null, "grant_type" to "authorization_code", "code" to code, "redirect_uri" to BACK, "client_id" to client, "code_verifier" to secret, "resource" to door.resource)
            }
        }
    }

    /** A new sign-in from an old one. Null when the user has to do it again. */
    fun renew(token: String, client: String, resource: String, refresh: String, now: () -> Long = System::currentTimeMillis): Tokens? = try {
        tokens(token, now, refresh, "grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to client, "resource" to resource)
    } catch (e: Refused) { if (e.status in 400..401) null else throw e }

    fun listen() = try { ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1")) } catch (e: IOException) { throw IOException("Another app is in the way of the sign-in. Try again in a minute.") }

    private fun tokens(at: String, now: () -> Long, old: String?, vararg fields: Pair<String, String>): Tokens {
        val http = open(at)
        http.requestMethod = "POST"
        http.doOutput = true
        http.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        http.outputStream.use { it.write(form(*fields).toByteArray()) }
        val said = answer(http)
        return Tokens(said.getString("access_token"), said.optString("refresh_token").ifEmpty { old }, now() + said.optLong("expires_in", 3_600) * 1_000)
    }

    /** The body never gets into an error, because it can hold what only the user should see. */
    private fun answer(http: HttpURLConnection): JSONObject = try {
        val status = http.responseCode
        if (status !in 200..299) throw Refused(status, "The sign-in server answered with HTTP $status.")
        JSONObject(http.inputStream.use(McpClient::whole))
    } finally { http.disconnect() }

    private fun page(at: String): JSONObject? = runCatching { answer(open(safe(at))) }.getOrNull()

    private fun open(at: String) = (URI(at).toURL().openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 15_000
        readTimeout = 20_000
        setRequestProperty("Accept", "application/json")
        setRequestProperty("User-Agent", "Agent")
    }

    /** Only this phone itself may do without encryption, and only for tests. */
    fun safe(at: String): String {
        val u = URI(at)
        if (u.scheme != "https" && !(u.scheme == "http" && u.host == "127.0.0.1")) throw IOException("The address has to start with https.")
        return at
    }

    private fun within(url: String, resource: String): Boolean {
        val a = runCatching { URI(url) }.getOrNull() ?: return false
        val b = runCatching { URI(resource) }.getOrNull() ?: return false
        val path = b.path.orEmpty().trimEnd('/')
        return a.scheme == b.scheme && a.authority.equals(b.authority, ignoreCase = true) && (a.path.orEmpty().trimEnd('/') + "/").startsWith("$path/")
    }

    private fun form(vararg fields: Pair<String, String>) = fields.filter { it.second.isNotEmpty() }.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
    private fun fields(query: String) = query.split('&').filter { '=' in it }.associate { it.substringBefore('=') to runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("") }
    private fun random() = encoded(ByteArray(24).also { SecureRandom().nextBytes(it) })
    private fun encoded(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
