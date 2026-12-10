package io.github.andrewhnn.foldsync.shizuku

import android.os.Bundle
import android.os.IBinder
import android.util.Log
import io.github.andrewhnn.foldsync.handoff.HandoffLogic
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit

/**
 * Handoff (protocol v6), shell side: reads the top task through IActivityTaskManager and, on request, the
 * browser address bar / Maps place (`uiautomator dump --windows`), the app's media session
 * (`dumpsys media_session`) and its verified web domains (`pm get-app-links`). Runs in the Shizuku
 * UserService as uid 2000. Logs outcomes only, never URLs, titles or places.
 */
class HandoffShell {

    companion object {
        private const val TAG = "FoldSyncHandoff"
        /** Measured on the Fold 6: 2.5-3.3 s; it fails after ~12 s while a video plays, so give up sooner. */
        private const val UI_DUMP_TIMEOUT_MS = 6_000L
        private const val CMD_TIMEOUT_MS = 4_000L
        private const val OUTPUT_MAX = 2 * 1024 * 1024
        private const val UI_FILE = "/data/local/tmp/foldsync_handoff_ui.xml"
    }

    private val lock = Any()
    private var atm: Any? = null
    private var getTasks: Method? = null

    /**
     * Top task of the default display: "pkg", "cls", "data" (the task's intent data, may be absent).
     * "error" instead when the call fails. About 0.4 ms on the Fold 6.
     */
    fun topTask(): Bundle = synchronized(lock) {
        val out = Bundle()
        try {
            val (service, method) = taskMethod()
            val p = method.parameterTypes
            // getTasks(int maxNum, boolean filterOnlyVisibleRecents, boolean keepIntentExtra, int displayId) on
            // API 31+; older releases have fewer arguments. Fill by type: first int = 1, other ints = 0.
            var firstInt = true
            val args = Array<Any?>(p.size) { i ->
                when (p[i]) {
                    Int::class.javaPrimitiveType -> if (firstInt) { firstInt = false; 1 } else 0
                    Boolean::class.javaPrimitiveType -> false
                    else -> null
                }
            }
            val list = method.invoke(service, *args) as? List<*>
            val info = list?.firstOrNull()
            if (info == null) {
                out.putString("error", "no tasks")
                return out
            }
            val c = info.javaClass
            val top = c.getField("topActivity").get(info) as? android.content.ComponentName
                ?: c.getField("baseActivity").get(info) as? android.content.ComponentName
            val intent = c.getField("baseIntent").get(info) as? android.content.Intent
            if (top == null) {
                out.putString("error", "no top activity")
                return out
            }
            out.putString("pkg", top.packageName)
            out.putString("cls", top.className)
            intent?.dataString?.let { out.putString("data", it) }
        } catch (t: Throwable) {
            val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            Log.w(TAG, "getTasks failed: ${cause.javaClass.simpleName}")
            atm = null
            getTasks = null
            out.putString("error", cause.javaClass.simpleName)
        }
        out
    }

    private fun taskMethod(): Pair<Any, Method> {
        val a = atm
        val m = getTasks
        if (a != null && m != null) return a to m
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, "activity_task") as IBinder
        val service = Class.forName("android.app.IActivityTaskManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)!!
        val method = service.javaClass.methods
            .filter { it.name == "getTasks" }
            .maxByOrNull { it.parameterTypes.size }
            ?: throw NoSuchMethodException("getTasks")
        atm = service
        getTasks = method
        return service to method
    }

    /**
     * Deep read for [pkg] when the user clicks the Mac's Dock icon. [screen]: also dump the UI (browsers and
     * Maps; skipped for others because it is slow and fails while video plays). Returns "url", "place",
     * "title", "artist" (each optional) and "domains" (string array), plus "timing" for the log.
     */
    fun read(pkg: String, screen: Boolean): Bundle {
        val out = Bundle()
        val t0 = System.nanoTime()
        runCatching {
            val media = run(listOf("dumpsys", "media_session"), CMD_TIMEOUT_MS)
            HandoffLogic.parseMediaSession(media, pkg)?.let { (title, artist) ->
                out.putString("title", title)
                artist?.let { out.putString("artist", it) }
            }
        }.onFailure { Log.w(TAG, "media_session read failed: ${it.javaClass.simpleName}") }
        val tMedia = System.nanoTime()
        runCatching {
            val links = run(listOf("pm", "get-app-links", pkg), CMD_TIMEOUT_MS)
            out.putStringArray("domains", HandoffLogic.parseAppLinks(links).toTypedArray())
        }.onFailure { Log.w(TAG, "get-app-links failed: ${it.javaClass.simpleName}") }
        val tLinks = System.nanoTime()
        if (screen) {
            try {
                val f = File(UI_FILE)
                f.delete()
                run(listOf("uiautomator", "dump", "--windows", UI_FILE), UI_DUMP_TIMEOUT_MS)
                if (f.isFile) {
                    val parsed = HandoffLogic.parseUiDump(f.readText(), pkg)
                    parsed.url?.let { out.putString("url", it) }
                    parsed.place?.let { out.putString("place", it) }
                }
                f.delete()
            } catch (t: Throwable) {
                Log.w(TAG, "ui dump failed: ${t.javaClass.simpleName}")
                runCatching { File(UI_FILE).delete() }
            }
        }
        val tEnd = System.nanoTime()
        val ms = { a: Long, b: Long -> (b - a) / 1_000_000 }
        val timing = "media=${ms(t0, tMedia)}ms links=${ms(tMedia, tLinks)}ms ui=${if (screen) "${ms(tLinks, tEnd)}ms" else "skipped"}"
        out.putString("timing", timing)
        Log.i(
            TAG,
            "read: $timing url=${out.containsKey("url")} place=${out.containsKey("place")} " +
                "media=${out.containsKey("title")} domains=${out.getStringArray("domains")?.size ?: 0}",
        )
        return out
    }

    /** Runs [cmd], returns stdout+stderr (capped). Kills it after [timeoutMs]. */
    private fun run(cmd: List<String>, timeoutMs: Long): String {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val buf = ByteArrayOutputStream()
        val reader = Thread {
            runCatching {
                p.inputStream.use { ins ->
                    val b = ByteArray(16 * 1024)
                    while (true) {
                        val n = ins.read(b)
                        if (n < 0) break
                        if (buf.size() < OUTPUT_MAX) buf.write(b, 0, minOf(n, OUTPUT_MAX - buf.size()))
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            p.destroyForcibly()
            Log.i(TAG, "${cmd.first()} timed out after ${timeoutMs}ms")
        }
        reader.join(500)
        return buf.toString(Charsets.UTF_8.name())
    }
}
