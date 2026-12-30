package io.github.andrewhnn.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

/**
 * Google's Antigravity CLI, downloaded from Google on demand and never shipped in the APK.
 *
 * Android blocks apps from executing files they downloaded, so [run] starts agy through the system linker, which works
 * because agy is dynamically linked. Agent does the updates: agy sits in a read-only folder so its own updater can't
 * swap the file that was checked.
 */
object Agy {
    private const val MANIFEST =
        "https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/android_arm64.json"
    private const val LINKER = "/system/bin/linker64"

    private fun dir(ctx: Context) = File(ctx.filesDir, "agy")
    private fun binary(ctx: Context) = File(dir(ctx), "antigravity")
    /** Holds agy's settings and sign-in. Private to Agent; Agent itself never reads the sign-in. */
    private fun home(ctx: Context) = File(ctx.filesDir, "agy-home")

    fun installed(ctx: Context) = binary(ctx).exists()

    /** Downloads the current version, checks Google's sha512 and unpacks it. Returns the version. */
    fun install(ctx: Context): String {
        val manifest = JSONObject(open(MANIFEST).inputStream.use { it.readBytes().decodeToString() })
        val url = manifest.getString("url")
        require(url.startsWith("https://storage.googleapis.com/antigravity-public/")) { "Unexpected agy address: $url" }

        val archive = File(ctx.cacheDir, "agy.tar.gz")
        val fresh = File(ctx.filesDir, "agy-new").apply { deleteRecursively(); mkdirs() }
        try {
            val sha = MessageDigest.getInstance("SHA-512")
            open(url).inputStream.use { input ->
                archive.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        sha.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
            val actual = sha.digest().joinToString("") { "%02x".format(it) }
            check(actual.equals(manifest.getString("sha512"), ignoreCase = true)) { "agy's checksum doesn't match Google's" }

            val tar = exec(ctx, listOf("/system/bin/tar", "-xzf", archive.path, "-C", fresh.path, "antigravity"), 120)
            check(tar.code == 0) { "Couldn't unpack agy: ${tar.err}" }
            File(fresh, "antigravity").setExecutable(true)

            dir(ctx).apply { setWritable(true); deleteRecursively() }
            check(fresh.renameTo(dir(ctx))) { "Couldn't move agy into place" }
            binary(ctx).setWritable(false)
            dir(ctx).setWritable(false)
        } finally {
            archive.delete()
            fresh.deleteRecursively()
        }
        return manifest.getString("version")
    }

    class Result(val code: Int, val out: String, val err: String, val ms: Long)

    /** Runs agy to the end. [Result.code] is -1 when it was stopped after [timeoutSec]. [onLine] gets each line as agy writes it, on another thread. */
    fun run(ctx: Context, timeoutSec: Long, vararg args: String, onLine: (String) -> Unit = {}, onStart: (Process) -> Unit = {}): Result =
        exec(ctx, command(ctx, args).also { deny(ctx) }, timeoutSec, onLine, onStart)

    /** Starts agy and leaves its input open, with errors merged into the output. The caller ends it. */
    fun start(ctx: Context, vararg args: String): Process = builder(ctx, command(ctx, args)).redirectErrorStream(true).start()

    fun signedIn(ctx: Context) = installed(ctx) && run(ctx, 30, "login", "--status").code == 0

    private fun command(ctx: Context, args: Array<out String>): List<String> {
        check(installed(ctx)) { "agy isn't downloaded" }
        return listOf(LINKER, binary(ctx).path) + args
    }

    /**
     * Offers agy the phone tools at [url] while [block] runs. Besides a web search they are all that it can use, see [DENIED].
     */
    fun <T> withPhone(ctx: Context, url: String, token: String, block: () -> T): T {
        check(turn.tryLock(60, TimeUnit.SECONDS)) { "Gemini is still answering a question. Try again when it's done." }
        try { return offering(ctx, url, token, block) } finally { turn.unlock() }
    }

    /** For a run that must not get the phone tools: agy reads them from a file that all its runs share. */
    fun <T> alone(block: () -> T): T {
        check(turn.tryLock() || cleaning && turn.tryLock(20, TimeUnit.SECONDS)) { "Gemini is working on a task. Ask again when it's done." }
        try { return block() } finally { turn.unlock() }
    }

    /** The ids of all conversations that agy keeps something of, or null when its folder can't be read. */
    fun conversations(ctx: Context): Set<String>? {
        val cli = File(home(ctx), ".gemini/antigravity-cli")
        fun names(dir: String) = File(cli, dir).let { if (it.exists()) it.list()?.toList() else emptyList() }
        val saved = names("conversations") ?: return null
        val sent = names("brain") ?: return null
        return saved.filter { it.endsWith(".db") }.map { it.removeSuffix(".db") }.toSet() + sent
    }

    /** Removes all that agy kept of the conversation [id]. Its own command leaves the transcript with every word that was sent. A question that comes meanwhile waits for it. */
    fun clean(ctx: Context, id: String): Boolean {
        if (!id.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9_-]*"))) return false
        turn.lock()
        cleaning = true
        try {
            val cli = File(home(ctx), ".gemini/antigravity-cli")
            val db = File(cli, "conversations/$id.db")
            // agy fails for one that it has removed already. Its transcript can still be there.
            return (!db.exists() || run(ctx, 15, "conversations", "clean", "--yes", id).code == 0 && !db.exists()) &&
                File(cli, "brain/$id").deleteRecursively().also { File(cli, "presence/$id.lock").delete() }
        } finally { cleaning = false; turn.unlock() }
    }

    private val turn = ReentrantLock(true)
    @Volatile private var cleaning = false

    /**
     * What agy may never do, whatever its mode or a page it read tells it: run commands, touch files or open addresses. Its own mode isn't
     * enough, because in "auto" it reads any file without asking, and its sign-in is one. A denial wins over every mode and every other rule.
     */
    private val DENIED = listOf("command(*)", "write_file(*)", "read_file(*)", "read_url(*)", "execute_url(*)")

    private fun settings(ctx: Context) = File(home(ctx), ".gemini/antigravity-cli/settings.json").apply { parentFile?.mkdirs() }

    /** Changes the rules in agy's settings. It asks before anything they don't name, and without a screen that means no. */
    @Synchronized private fun rule(ctx: Context, change: JSONObject.() -> Unit) {
        val file = settings(ctx)
        val all = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
        // An empty mode is agy's "default". Without one it can choose "auto", which asks less.
        all.put("agentMode", "").put("toolPermission", "request-review")
        val text = all.put("permissions", (all.optJSONObject("permissions") ?: JSONObject()).apply(change)).toString()
        if (!file.exists() || file.readText() != text) file.writeText(text)
    }

    private fun deny(ctx: Context) = rule(ctx) { put("deny", JSONArray(DENIED)) }

    internal fun <T> offering(ctx: Context, url: String, token: String, block: () -> T): T {
        val gemini = File(home(ctx), ".gemini")
        val servers = File(gemini, "config/mcp_config.json").apply { parentFile?.mkdirs() }
        var allow: Any? = null
        var changed = false
        try {
            servers.writeText(JSONObject().put("mcpServers", JSONObject().put("phone", JSONObject().put("serverUrl", url)
                .put("headers", JSONObject().put("Authorization", "Bearer $token")).put("timeoutSeconds", 60))).toString())
            rule(ctx) {
                allow = opt("allow")
                changed = true
                put("allow", JSONArray().put("mcp(phone/*)"))
            }
            return block()
        } finally {
            servers.delete()
            if (changed) rule(ctx) { put("allow", allow) }
        }
    }

    private fun builder(ctx: Context, command: List<String>): ProcessBuilder {
        val home = home(ctx).apply { mkdirs() }
        // An empty folder to work in: agy may look around in it, and its sign-in is in home.
        return ProcessBuilder(command).directory(File(home, "work").apply { mkdirs() }).apply {
            environment()["HOME"] = home.path
            environment()["TMPDIR"] = ctx.cacheDir.path
        }
    }

    private fun exec(ctx: Context, command: List<String>, timeoutSec: Long, onLine: (String) -> Unit = {}, onStart: (Process) -> Unit = {}): Result {
        val t0 = System.currentTimeMillis()
        val process = builder(ctx, command).start()
        onStart(process)
        process.outputStream.close()
        val out = StringBuffer()
        var err = ""
        val readers = listOf(
            thread { runCatching { process.inputStream.bufferedReader().forEachLine { out.append(it).append('\n'); onLine(it) } } },
            thread { runCatching { err = process.errorStream.bufferedReader().readText() } },
        )
        val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        readers.forEach { it.join(2_000) }
        return Result(if (finished) process.exitValue() else -1, out.toString().trim(), err.trim(), System.currentTimeMillis() - t0)
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000
        readTimeout = 60_000
        check(responseCode == 200) { "Download failed with HTTP $responseCode" }
    }
}
