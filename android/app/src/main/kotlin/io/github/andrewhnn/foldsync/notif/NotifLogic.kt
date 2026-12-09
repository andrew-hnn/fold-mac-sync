package io.github.andrewhnn.foldsync.notif

import io.github.andrewhnn.foldsync.protocol.Message
import org.json.JSONObject
import java.util.Base64

/**
 * Pure notification-mirroring logic (no Android types) so it runs in JVM unit tests.
 * Spec: docs/protocol.md, "Notifications (v2)".
 */
object NotifFilter {
    /** Values of android.app.NotificationManager.IMPORTANCE_* (copied so tests need no android.jar). */
    const val IMPORTANCE_UNSPECIFIED = -1000
    const val IMPORTANCE_NONE = 0
    const val IMPORTANCE_MIN = 1
    const val IMPORTANCE_LOW = 2

    enum class Result { MIRROR, OWN_APP, ONGOING, GROUP_SUMMARY, LOW_IMPORTANCE, EMPTY, MASTER_OFF, APP_OFF }

    /**
     * Decides whether a posted notification is mirrored. [importance] is the channel importance from
     * the ranking ([IMPORTANCE_UNSPECIFIED] if unknown, which is not filtered). [title]/[text] are the
     * already-extracted strings.
     */
    fun check(
        pkg: String,
        ownPkg: String,
        ongoing: Boolean,
        foregroundService: Boolean,
        groupSummary: Boolean,
        importance: Int,
        title: String?,
        text: String?,
        masterEnabled: Boolean,
        appEnabled: Boolean,
    ): Result = when {
        pkg == ownPkg -> Result.OWN_APP
        ongoing || foregroundService -> Result.ONGOING
        groupSummary -> Result.GROUP_SUMMARY
        importance != IMPORTANCE_UNSPECIFIED && importance <= IMPORTANCE_LOW -> Result.LOW_IMPORTANCE
        title.isNullOrBlank() && text.isNullOrBlank() -> Result.EMPTY
        !masterEnabled -> Result.MASTER_OFF
        !appEnabled -> Result.APP_OFF
        else -> Result.MIRROR
    }

    /** Apps with this result are listed in settings (they post real notifications; the user may switch them). */
    fun isUserVisibleApp(r: Result) = r == Result.MIRROR || r == Result.MASTER_OFF || r == Result.APP_OFF
}

/** Fields of a `notif` body, already extracted from the StatusBarNotification. */
data class NotifContent(
    val key: String,
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val sub: String?,
    val conv: Boolean,
    val postedAt: Long,
)

object NotifMessages {
    /** Caps so one notification stays well within 255 BLE chunks. */
    const val TITLE_MAX = 256
    const val TEXT_MAX = 4000
    const val SUB_MAX = 256
    /** Icon PNG bytes cap (protocol table: "base64 png, <=4 KiB"). Larger icons are omitted. */
    const val ICON_MAX_BYTES = 4 * 1024

    /**
     * Body text: the last MessagingStyle message as "sender: text" (or just text without a sender),
     * else EXTRA_BIG_TEXT, else EXTRA_TEXT.
     */
    fun pickText(text: String?, bigText: String?, lastSender: String?, lastMessage: String?): String = when {
        !lastMessage.isNullOrBlank() ->
            if (lastSender.isNullOrBlank()) lastMessage else "$lastSender: $lastMessage"
        !bigText.isNullOrBlank() -> bigText
        else -> text.orEmpty()
    }

    /** Base64 (standard, padded) of [png], or null if empty or over [ICON_MAX_BYTES]. */
    fun encodeIcon(png: ByteArray?): String? {
        if (png == null || png.isEmpty() || png.size > ICON_MAX_BYTES) return null
        return Base64.getEncoder().encodeToString(png)
    }

    fun body(c: NotifContent, iconBase64: String?): JSONObject {
        val b = JSONObject()
            .put("key", c.key)
            .put("pkg", c.pkg)
            .put("app", c.app)
            .put("title", c.title.take(TITLE_MAX))
            .put("text", c.text.take(TEXT_MAX))
            .put("postedAt", c.postedAt)
        c.sub?.takeIf { it.isNotBlank() }?.let { b.put("sub", it.take(SUB_MAX)) }
        if (c.conv) b.put("conv", true)
        if (!iconBase64.isNullOrEmpty()) b.put("icon", iconBase64)
        return b
    }

    fun notif(from: String, c: NotifContent, iconBase64: String?, nowMs: Long = System.currentTimeMillis()) =
        Message.new(Message.T_NOTIF, from, body(c, iconBase64), nowMs)

    fun dismiss(from: String, key: String, nowMs: Long = System.currentTimeMillis()) =
        Message.new(Message.T_NOTIF_DISMISS, from, JSONObject().put("key", key), nowMs)
}

/** Drops a re-post of the same key within [windowMs] when title and text are unchanged. Not thread-safe. */
class NotifThrottle(private val windowMs: Long = 1_000, private val maxKeys: Int = 256) {
    private class Last(val title: String, val text: String, val at: Long)

    private val last = object : LinkedHashMap<String, Last>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Last>?) = size > maxKeys
    }

    /** True if this post should be dropped. Otherwise records it as sent. */
    fun shouldDrop(key: String, title: String, text: String, nowMs: Long): Boolean {
        val prev = last[key]
        if (prev != null && nowMs - prev.at < windowMs && prev.title == title && prev.text == text) return true
        last[key] = Last(title, text, nowMs)
        return false
    }

    fun forget(key: String) {
        last.remove(key)
    }
}

/** Insertion-ordered set that evicts the oldest key past [max]. Not thread-safe. */
class BoundedKeySet(private val max: Int = 512) {
    private val keys = LinkedHashSet<String>()

    fun add(key: String) {
        keys.remove(key)
        keys.add(key)
        while (keys.size > max) keys.remove(keys.first())
    }

    /** Removes [key]; true if it was present. */
    fun remove(key: String): Boolean = keys.remove(key)

    operator fun contains(key: String) = key in keys

    val size: Int get() = keys.size
}
