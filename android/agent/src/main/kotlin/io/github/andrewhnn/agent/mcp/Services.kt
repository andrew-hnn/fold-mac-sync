package io.github.andrewhnn.agent.mcp

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.andrewhnn.agent.task.Ask
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * An MCP server that the user added. [words] are what questions for it are about, and [gemini] whether Gemini may look for a request that
 * the service hasn't written down. With [changes], Agent may change things there after the user's yes to each one. The rest is what Agent learned from the server when it connected.
 */
data class Service(
    val id: String, val name: String, val url: String, val words: String = "", val on: Boolean = true, val gemini: Boolean = false, val changes: Boolean = false, val connected: Boolean = false,
    /** Agent's ID at the sign-in server [issuer], and whether the user [typed] it. */
    val client: String = "", val typed: Boolean = false, val issuer: String = "", val token: String = "", val resource: String = "", val scope: String = "",
    val own: String = "", val tools: List<Tool> = emptyList(), val requests: List<Request> = emptyList(),
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("url", url).put("words", words).put("on", on).put("gemini", gemini).put("changes", changes).put("connected", connected)
        .put("client", client).put("typed", typed).put("issuer", issuer).put("token", token).put("resource", resource).put("scope", scope).put("own", own)
        .put("tools", JSONArray(tools.map { JSONObject().put("name", it.name).put("about", it.about).put("schema", it.schema).put("reads", it.reads).put("title", it.title) })).put("requests", JSONArray(requests.map { it.json() }))

    companion object {
        fun of(o: JSONObject) = Service(o.getString("id"), o.getString("name"), o.getString("url"), o.optString("words"), o.optBoolean("on", true), o.optBoolean("gemini"), o.optBoolean("changes"), o.optBoolean("connected"),
            o.optString("client"), o.optBoolean("typed"), o.optString("issuer"), o.optString("token"), o.optString("resource"), o.optString("scope"), o.optString("own"),
            o.optJSONArray("tools").objects().map { Tool(it.getString("name"), it.optString("about"), it.optJSONObject("schema") ?: JSONObject(), it.optBoolean("reads"), it.optString("title").ifEmpty { Tool.plain(it.getString("name")) }) }, o.optJSONArray("requests").objects().map(Request::of))
    }
}

/** The user's services. They are kept on this phone, and each sign-in is locked with a key that never leaves the phone's keystore. */
object Services {
    private val mutable = MutableStateFlow<List<Service>?>(null)
    val all: StateFlow<List<Service>?> = mutable.asStateFlow()

    @Synchronized
    fun load(ctx: Context): List<Service> = mutable.value ?: runCatching { JSONArray(prefs(ctx).getString("all", "[]")).objects().map(Service::of) }.getOrDefault(emptyList()).also { mutable.value = it }

    fun get(ctx: Context, id: String) = load(ctx).firstOrNull { it.id == id }

    /** Adds a service, or gives back the one that has this address. */
    fun add(ctx: Context, name: String, address: String): Service {
        val url = address(address)
        load(ctx).firstOrNull { it.url == url }?.let { return it }
        val service = Service(UUID.randomUUID().toString(), name.trim().ifEmpty { URI(url).host }, url)
        save(ctx) { it + service }
        return service
    }

    fun address(text: String): String {
        val typed = text.trim().trimEnd('/')
        val url = OAuth.safe(if ("://" in typed) typed else "https://$typed")
        require(!URI(url).host.isNullOrEmpty() && URI(url).userInfo == null) { "That isn't an address." }
        return url
    }

    fun change(ctx: Context, id: String, change: (Service) -> Service) = save(ctx) { all -> all.map { if (it.id == id) change(it) else it } }

    fun remove(ctx: Context, id: String) {
        save(ctx) { all -> all.filter { it.id != id } }
        secrets(ctx).edit().remove(id).apply()
    }

    fun signOut(ctx: Context, id: String) {
        secrets(ctx).edit().remove(id).apply()
        change(ctx, id) { it.copy(connected = false) }
    }

    @Synchronized
    private fun save(ctx: Context, change: (List<Service>) -> List<Service>) {
        val now = change(load(ctx))
        prefs(ctx).edit().putString("all", JSONArray(now.map { it.json() }).toString()).apply()
        mutable.value = now
    }

    /** The services that a question can be for, by their name and their words. One that needs a new sign-in still counts, or its question would be offered to Gemini. */
    fun fitting(ctx: Context, goal: String) = load(ctx).filter { it.on && (it.connected || it.tools.isNotEmpty()) && Topics.fit(goal, it.name, it.words) }

    fun client(ctx: Context, service: Service, url: String = service.url) = McpClient(url) { access(ctx, service.id) }

    /** The sign-in for [id], renewed when it has run out. Null when the service has none. */
    @Synchronized
    private fun access(ctx: Context, id: String): String? {
        val saved = tokens(ctx, id) ?: return null
        if (saved.until - 60_000 > System.currentTimeMillis()) return saved.access
        val service = get(ctx, id) ?: throw SignInNeeded()
        // Most servers take a refresh token only once, so the new one is saved before anything else.
        val fresh = saved.refresh?.let { OAuth.renew(service.token, service.client, service.resource, it) }
        if (fresh == null) { signOut(ctx, id); throw SignInNeeded() }
        return fresh.also { keep(ctx, id, it) }.access
    }

    /** Calls the tools of [service]. What each may do was learned when it was connected, so that is compared first: a tool that only read could write by now. */
    private fun calls(ctx: Context, service: Service, stopped: () -> Boolean): (String, JSONObject) -> Reply {
        val client = lazy { client(ctx, service).apply { start() }.let { it to it.tools() } }
        return { tool, arguments ->
            check(!stopped()) { "Stopped." }
            val (open, now) = client.value
            if (!Tool.same(service.tools, now, tool)) throw Changed(service.name)
            check(!stopped()) { "Stopped." }
            open.call(tool, arguments)
        }
    }

    fun lookup(ctx: Context, service: Service, ask: Ask, say: (String) -> Unit, stopped: () -> Boolean): Lookup {
        return Lookup(service.name, service.tools, service.requests, service.own, calls(ctx, service, stopped), ask, say, me = { access(ctx, service.id)?.let(OAuth::subject).orEmpty() })
    }

    fun change(ctx: Context, service: Service, ask: Ask, confirm: (String) -> Boolean, say: (String) -> Unit, stopped: () -> Boolean, sending: (Int, Int) -> Unit): Change {
        return Change(service.name, service.tools, calls(ctx, service, stopped), ask, confirm, say, sending)
    }

    /** Reads what a service can do, and saves it. Tells whether there is anything to look up. */
    fun learn(ctx: Context, id: String): Boolean {
        val service = checkNotNull(get(ctx, id)) { "The service was removed." }
        val (url, client) = open(ctx, service)
        val tools = client.tools()
        // A page can name others. A handful is plenty for what fits in Gemma's view.
        val pages = LinkedHashMap<String, String>()
        val open = ArrayDeque(Requests.pages(client.instructions + "\n" + tools.joinToString("\n") { it.about }) + client.resources().filter { it.endsWith(".md") || it.startsWith("skill:") })
        while (open.isNotEmpty() && pages.size < 8) {
            val page = open.removeFirst()
            if (page in pages) continue
            pages[page] = runCatching { client.read(page) }.getOrDefault("").take(60_000)
            open += Requests.pages(pages.getValue(page))
        }
        val requests = pages.values.flatMap { Requests.read(it, tools) }.distinctBy { it.title }.ifEmpty { Requests.plain(tools) }
        val own = own(requests) { tool, arguments -> client.call(tool, arguments) }
        val words = Topics.of(requests).ifEmpty { Thing.lister(tools)?.let { t -> runCatching { client.call(t.name, JSONObject()) }.getOrNull()?.takeIf { !it.failed }?.let { Topics.things(Thing.read(it.text)) } }.orEmpty() }
        change(ctx, id) { it.copy(url = url, connected = true, tools = tools, requests = requests, own = own, words = it.words.ifBlank { words }) }
        return requests.isNotEmpty()
    }

    /** Some servers are at the address itself, and most are at its /mcp. */
    private fun open(ctx: Context, service: Service): Pair<String, McpClient> {
        val urls = listOf(service.url) + if (URI(service.url).path.isNullOrEmpty()) listOf(service.url + "/mcp") else emptyList()
        for ((i, url) in urls.withIndex()) {
            val client = client(ctx, service, url)
            try { client.start(); return url to client } catch (e: Refused) { if (i == urls.lastIndex || e.status !in listOf(200, 400, 404, 405)) throw e }
        }
        error("No address")
    }

    /** Compares a few things from the service to find out which field has their key. */
    private fun own(requests: List<Request>, call: (String, JSONObject) -> Reply): String {
        val all = listOfNotNull(requests.firstOrNull { it.path.endsWith("/me") }) + Lookup.lists(requests).filter { it.operation.isNotEmpty() }.take(3)
        return Data.own(all.mapNotNull { r ->
            val query = JSONObject()
            if (r.query.has("page_size")) query.put("page_size", 1)
            runCatching { call(r.tool, JSONObject().put("operation", r.operation).apply { if (query.length() > 0) put("query", query) }) }.getOrNull()?.takeIf { !it.failed }?.let { Data.things(Data.json(it.text)).firstOrNull() }
        })
    }

    fun keep(ctx: Context, id: String, tokens: Tokens) {
        val cipher = Cipher.getInstance(WAY).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.iv + cipher.doFinal(JSONObject().put("a", tokens.access).put("r", tokens.refresh.orEmpty()).put("u", tokens.until).toString().toByteArray())
        secrets(ctx).edit().putString(id, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
    }

    private fun tokens(ctx: Context, id: String): Tokens? = secrets(ctx).getString(id, null)?.let { saved ->
        runCatching {
            val sealed = Base64.decode(saved, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(WAY).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12)) }
            val o = JSONObject(cipher.doFinal(sealed, 12, sealed.size - 12).decodeToString())
            Tokens(o.getString("a"), o.optString("r").ifEmpty { null }, o.getLong("u"))
        }.getOrNull() ?: throw SignInNeeded()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private const val KEY = "services"
    private const val WAY = "AES/GCM/NoPadding"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("services", Context.MODE_PRIVATE)
    private fun secrets(ctx: Context) = ctx.getSharedPreferences("service-sign-ins", Context.MODE_PRIVATE)
}
