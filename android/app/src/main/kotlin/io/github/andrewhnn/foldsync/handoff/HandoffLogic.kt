package io.github.andrewhnn.foldsync.handoff

import io.github.andrewhnn.foldsync.protocol.Message
import org.json.JSONArray
import org.json.JSONObject

/**
 * Handoff (protocol v6): pure decisions and parsers, no Android APIs, so they run in JVM tests and in the
 * Shizuku UserService alike. See docs/protocol.md, "Handoff (v6)".
 */
object HandoffLogic {
    const val T_HANDOFF = "handoff"
    const val T_HANDOFF_OPEN = "handoff_open"
    const val T_HANDOFF_TARGET = "handoff_target"
    const val T_HANDOFF_ICON_REQ = "handoff_icon_req"
    const val T_HANDOFF_ICON = "handoff_icon"

    /**
     * Foreground poll while the Mac is subscribed (screen on, unlocked). One getTasks call is ~0.4 ms. It was 2 s,
     * which was most of the delay before the Dock icon showed (measured Dec 10: ~1 s on average, up to 2 s).
     */
    const val POLL_MS = 500L
    /** Re-send the open app this often while it stays open; the Mac hides the icon after 2 min of silence. */
    const val HEARTBEAT_MS = 30_000L
    const val LINK_MAX = 2048
    const val TITLE_MAX = 300
    const val DOMAINS_MAX = 8
    /**
     * Consecutive failed top-task reads before "nothing open" is sent. One empty read happens now and then
     * (seen right after a deep read), and must not hide the Mac's icon. Home, lock and screen off stay instant.
     */
    const val UNKNOWN_GRACE = 2

    /** Address-bar resource ids (suffix after ":id/") of common browsers. */
    val URL_BAR_IDS = setOf(
        "url_bar", // Chrome, Chrome Beta/Dev/Canary, Brave, Edge, Vivaldi
        "location_bar_edit_text", // Samsung Internet
        "mozac_browser_toolbar_url_view", // Firefox
    )

    const val MAPS_PKG = "com.google.android.apps.maps"

    /**
     * Home packages from the `CATEGORY_HOME` activities, minus fallback homes that are not launchers
     * (Settings' `FallbackHome` only runs while the user is locked during boot), so Settings counts as an app.
     */
    fun homePackages(homeActivities: List<Pair<String, String>>): Set<String> =
        homeActivities.filterNot { (_, cls) -> cls.endsWith(".FallbackHome") }.map { it.first }.toSet()

    /** Momentary windows over an app (chooser, permission dialog, share sheet): keep what was open. */
    val TRANSIENT_PKGS = setOf(
        "android",
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.samsung.android.app.sharelive",
        "com.android.intentresolver",
    )

    /** Top task as read through the Shizuku UserService. */
    data class Top(val pkg: String, val cls: String?, val data: String?)

    /** What the Mac's Dock icon shows. Null = nothing open on the Fold. */
    data class Current(val pkg: String, val link: String?)

    /** Kinds of state the watcher can be in for one poll. */
    sealed class Observation {
        /** Screen off or keyguard up. */
        object Locked : Observation()
        /**
         * Top task could not be read (Shizuku down). The previous app is kept for the first
         * [UNKNOWN_GRACE] - 1 reads in a row, then it is nothing open, so a stale icon goes away.
         */
        object Unknown : Observation()
        data class Task(val top: Top) : Observation()
    }

    /**
     * The new [Current] for an observation, given the previous one. [homePkgs] (launchers, recents) and
     * [ownPkg] mean nothing is open; [TRANSIENT_PKGS] keep [previous]. [unknownStreak] counts the failed reads
     * in a row, this one included.
     */
    fun next(
        previous: Current?,
        obs: Observation,
        homePkgs: Set<String>,
        ownPkg: String,
        unknownStreak: Int = 1,
    ): Current? = when (obs) {
        Observation.Locked -> null
        Observation.Unknown -> if (unknownStreak < UNKNOWN_GRACE) previous else null
        is Observation.Task -> {
            val pkg = obs.top.pkg
            when {
                pkg.isEmpty() || pkg in homePkgs || pkg == ownPkg -> null
                pkg in TRANSIENT_PKGS -> previous
                // Same app: keep the link we saw first; the task's intent does not follow in-app navigation.
                previous?.pkg == pkg && obs.top.data == null -> previous
                else -> Current(pkg, shareableLink(obs.top.data))
            }
        }
    }

    /** Decides when to send `handoff`: on every change and as a heartbeat while an app stays open. */
    class Sender {
        private var sentAny = false
        private var last: Current? = null
        private var lastAt = 0L

        /** Forget what was sent (new Mac subscription), so the next poll re-sends. */
        fun reset() {
            sentAny = false
            last = null
            lastAt = 0L
        }

        fun shouldSend(current: Current?, nowMs: Long): Boolean {
            val send = !sentAny || current != last || (current != null && nowMs - lastAt >= HEARTBEAT_MS)
            if (send) {
                sentAny = true
                last = current
                lastAt = nowMs
            }
            return send
        }
    }

    /** Only links that mean something on a Mac: web, map and mail. Others (content://, app schemes) are dropped. */
    fun shareableLink(data: String?): String? {
        val d = data?.trim().orEmpty()
        if (d.isEmpty() || d.length > LINK_MAX) return null
        val scheme = d.substringBefore(':', "").lowercase()
        return if (scheme in setOf("http", "https", "geo", "mailto")) d else null
    }

    // ---- messages ----

    /**
     * `handoff` body. [current] null = nothing open. [iconHash] identifies the app icon; the Mac keeps icons on
     * disk by pkg and hash and asks with `handoff_icon_req` only when it lacks that one, so the icon bytes are
     * not on this (latency-sensitive) message.
     */
    fun handoffBody(current: Current?, app: String?, iconHash: String?): JSONObject {
        val b = JSONObject()
        if (current == null) {
            b.put("pkg", JSONObject.NULL)
            return b
        }
        b.put("pkg", current.pkg)
        b.put("app", (app ?: current.pkg).take(TITLE_MAX))
        current.link?.let { b.put("link", it) }
        iconHash?.let { b.put("iconHash", it) }
        return b
    }

    fun handoff(from: String, current: Current?, app: String?, iconHash: String?) =
        Message.new(T_HANDOFF, from, handoffBody(current, app, iconHash))

    /** `handoff_icon` (Fold -> Mac), the answer to `handoff_icon_req`. [icon] base64 PNG. */
    fun iconBody(pkg: String, hash: String, icon: String): JSONObject =
        JSONObject().put("pkg", pkg).put("hash", hash).put("icon", icon)

    fun icon(from: String, pkg: String, hash: String, icon: String) =
        Message.new(T_HANDOFF_ICON, from, iconBody(pkg, hash, icon))

    /** Short content hash of an icon's PNG bytes: the first 16 hex chars of its SHA-256. */
    fun iconHash(png: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(png).take(8)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** pkg of a `handoff_open` body, or null. */
    fun parseOpen(body: JSONObject): String? =
        body.optString("pkg", "").trim().takeIf { it.isNotEmpty() && it.length <= 255 }

    /** What a deep read found for the app the Mac asked about. All fields optional. */
    data class Target(
        val pkg: String,
        val link: String? = null,
        val url: String? = null,
        val place: String? = null,
        val mediaTitle: String? = null,
        val mediaArtist: String? = null,
        val domains: List<String> = emptyList(),
        /** False if the app was no longer in front, so only cached facts were used. */
        val live: Boolean = true,
    )

    fun targetBody(t: Target): JSONObject {
        val b = JSONObject().put("pkg", t.pkg).put("live", t.live)
        t.link?.let { b.put("link", it) }
        t.url?.let { b.put("url", it) }
        t.place?.let { b.put("place", it.take(TITLE_MAX)) }
        if (t.mediaTitle != null) {
            val m = JSONObject().put("title", t.mediaTitle.take(TITLE_MAX))
            t.mediaArtist?.let { m.put("artist", it.take(TITLE_MAX)) }
            b.put("media", m)
        }
        if (t.domains.isNotEmpty()) b.put("web", JSONArray(t.domains.take(DOMAINS_MAX)))
        return b
    }

    fun target(from: String, t: Target) = Message.new(T_HANDOFF_TARGET, from, targetBody(t))

    // ---- parsers for shell output ----

    /**
     * Title and artist of [pkg]'s media session from `dumpsys media_session`. The metadata line is
     * `metadata: size=N, description=<title>, <subtitle>, <description>` (MediaDescription.toString), so the
     * last two comma-separated parts are subtitle and description and the rest is the title.
     */
    fun parseMediaSession(dump: String, pkg: String): Pair<String, String?>? {
        var inPkg = false
        for (raw in dump.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("package=")) {
                inPkg = line.removePrefix("package=").trim() == pkg
                continue
            }
            if (!inPkg || !line.startsWith("metadata:")) continue
            val desc = line.substringAfter("description=", "")
            if (desc.isEmpty()) continue
            val parts = desc.split(", ")
            val title: String
            val artist: String?
            if (parts.size >= 3) {
                title = parts.dropLast(2).joinToString(", ")
                artist = parts[parts.size - 2].takeUnless { it == "null" || it.isBlank() }
            } else {
                title = parts[0]
                artist = parts.getOrNull(1)?.takeUnless { it == "null" || it.isBlank() }
            }
            if (title.isBlank() || title == "null") continue
            return title.trim() to artist?.trim()
        }
        return null
    }

    data class Screen(val url: String? = null, val place: String? = null)

    private val NODE = Regex("<node [^>]*>")
    private fun attr(node: String, name: String): String =
        Regex(" $name=\"([^\"]*)\"").find(node)?.groupValues?.get(1)?.let(::unescapeXml).orEmpty()

    fun unescapeXml(s: String): String {
        if ('&' !in s) return s
        return Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);").replace(s) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                else -> {
                    val cp = if (e.startsWith("#x")) e.substring(2).toIntOrNull(16) else e.substring(1).toIntOrNull()
                    cp?.let { String(Character.toChars(it)) } ?: m.value
                }
            }
        }
    }

    /** Browser address bar and Maps place from a `uiautomator dump --windows` file, for [pkg] only. */
    fun parseUiDump(xml: String, pkg: String): Screen {
        var url: String? = null
        var directions: String? = null
        var omnibox: String? = null
        for (m in NODE.findAll(xml)) {
            val node = m.value
            if (attr(node, "package") != pkg) continue
            val id = attr(node, "resource-id").substringAfter(":id/", "")
            val text = attr(node, "text")
            val desc = attr(node, "content-desc")
            if (url == null && id in URL_BAR_IDS) url = addressBarUrl(text)
            if (pkg == MAPS_PKG) {
                if (directions == null && desc.startsWith("Directions to ")) {
                    directions = desc.removePrefix("Directions to ").trim().ifEmpty { null }
                }
                if (omnibox == null && id == "search_omnibox_text_box") omnibox = (text.ifEmpty { desc }).trim().ifEmpty { null }
            }
        }
        return Screen(url = url, place = directions ?: omnibox)
    }

    /**
     * Address-bar text as a URL. Browsers hide the scheme ("en.wikipedia.org/wiki/X"), so https is assumed.
     * Hints and search text (spaces, no dot) are not URLs.
     */
    fun addressBarUrl(text: String): String? {
        val t = text.trim()
        if (t.isEmpty() || t.length > LINK_MAX || t.any { it.isWhitespace() }) return null
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        val host = t.substringBefore('/')
        if ('.' !in host || host.startsWith('.') || host.endsWith('.')) return null
        return "https://$t"
    }

    /**
     * Verified web domains from `pm get-app-links <pkg>`: hosts whose state is "verified" or
     * "system_configured", wildcards dropped, shortest first (the main site tends to be the shortest).
     */
    fun parseAppLinks(out: String): List<String> {
        val hosts = LinkedHashSet<String>()
        val line = Regex("^\\s*([A-Za-z0-9.-]+\\.[A-Za-z]{2,}):\\s*(verified|system_configured|approved)\\s*$")
        for (raw in out.lineSequence()) {
            val m = line.find(raw) ?: continue
            hosts += m.groupValues[1].lowercase()
        }
        return hosts.sortedWith(compareBy({ it.removePrefix("www.").length }, { it })).take(DOMAINS_MAX)
    }
}
