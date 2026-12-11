package io.github.andrewhnn.foldsync.screen

import android.content.ClipData
import android.os.IBinder
import android.os.PersistableBundle
import android.os.Process
import android.util.Log
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Types text that no key can produce (Vietnamese and other non-ASCII text the Mac's input method composed)
 * by pasting it: puts it on the clipboard as shell, sends Paste through [pasteKey], and puts the user's
 * own clip back shortly after. Runs as shell in the screen UserService.
 *
 * Our clips carry [EXTRA_TYPING], ClipDescription's IS_SENSITIVE (keyboards keep it out of their history
 * and previews) and SystemUI's SUPPRESS_CLIPBOARD_OVERLAY (honoured for shell), so nothing shows on the
 * Fold; the clipboard sync (ClipUserService) skips clips with [EXTRA_TYPING] or IS_SENSITIVE, so neither
 * the typed text nor the restored clip is sent to the Mac.
 */
class TextPaster(private val pasteKey: () -> Unit) {

    companion object {
        private const val TAG = "FoldSyncPaste"
        private const val SHELL_PACKAGE = "com.android.shell"
        const val EXTRA_TYPING = "io.github.andrewhnn.foldsync.TYPING"
        private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
        private const val EXTRA_SUPPRESS_OVERLAY = "com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY"
        /** The user's clip comes back this long after the last paste (a word at a time while typing). */
        private const val RESTORE_AFTER_MS = 1_500L
    }

    private class Api(val cb: Any, val get: Method, val set: Method, val clear: Method?)

    private val api: Api? by lazy {
        try {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "clipboard") as IBinder
            val iface = Class.forName("android.content.IClipboard")
            val cb = Class.forName("android.content.IClipboard\$Stub").getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)!!
            fun pick(name: String, first: Class<*>?): Method? = iface.methods.filter { m ->
                m.name == name && m.parameterTypes.withIndex().all { (i, t) ->
                    (i == 0 && first != null && t == first) || t == String::class.java || t == Int::class.javaPrimitiveType
                } && (first == null || m.parameterTypes.firstOrNull() == first)
            }.maxByOrNull { it.parameterTypes.size }
            Api(
                cb,
                pick("getPrimaryClip", null) ?: error("no getPrimaryClip"),
                pick("setPrimaryClip", ClipData::class.java) ?: error("no setPrimaryClip"),
                pick("clearPrimaryClip", null),
            )
        } catch (t: Throwable) {
            Log.e(TAG, "clipboard unavailable", t)
            null
        }
    }

    private val lock = Object()
    /** The user's clip while ours is on the clipboard (null inside = the clipboard was empty). */
    private var saved: Array<ClipData?>? = null
    private var restoreAt = 0L
    private var restorer: Thread? = null

    /** Blocking: pastes [text] into the focused field. */
    fun type(text: String) {
        val a = api ?: return
        synchronized(lock) {
            try {
                if (saved == null) saved = arrayOf(call(a.get, a.cb, null) as ClipData?)
                val clip = ClipData.newPlainText("FoldSync typing", text)
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(EXTRA_TYPING, true)
                    putBoolean(EXTRA_IS_SENSITIVE, true)
                    putBoolean(EXTRA_SUPPRESS_OVERLAY, true)
                }
                call(a.set, a.cb, clip)
            } catch (t: Throwable) {
                Log.w(TAG, "set clip failed", (t as? InvocationTargetException)?.targetException ?: t)
                return
            }
            restoreAt = System.currentTimeMillis() + RESTORE_AFTER_MS
            if (restorer == null) restorer = Thread(::restoreLoop, "paste-restore").apply { isDaemon = true; start() }
        }
        pasteKey()
    }

    /** Puts the user's clip back now (session ending). */
    fun restoreNow() {
        synchronized(lock) { restoreLocked() }
    }

    private fun restoreLoop() {
        while (true) {
            synchronized(lock) {
                val wait = restoreAt - System.currentTimeMillis()
                if (wait <= 0) {
                    restoreLocked()
                    restorer = null
                    return
                }
                lock.wait(wait)
            }
        }
    }

    private fun restoreLocked() {
        val s = saved ?: return
        saved = null
        val a = api ?: return
        try {
            val old = s[0]
            if (old == null) {
                a.clear?.let { call(it, a.cb, null) }
            } else {
                val extras = old.description.extras ?: PersistableBundle()
                extras.putBoolean(EXTRA_TYPING, true)
                extras.putBoolean(EXTRA_SUPPRESS_OVERLAY, true)
                old.description.extras = extras
                call(a.set, a.cb, old)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "restore failed", (t as? InvocationTargetException)?.targetException ?: t)
        }
    }

    /** First String = shell package, later Strings (attribution tag) null; first int = user, later (device id) 0. */
    private fun call(m: Method, target: Any, clip: ClipData?): Any? {
        var strings = 0
        var ints = 0
        val args = m.parameterTypes.map { t ->
            when (t) {
                ClipData::class.java -> clip
                String::class.java -> if (strings++ == 0) SHELL_PACKAGE else null
                Int::class.javaPrimitiveType -> if (ints++ == 0) Process.myUid() / 100_000 else 0
                else -> null
            }
        }.toTypedArray()
        return m.invoke(target, *args)
    }
}
