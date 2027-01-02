package io.github.andrewhnn.foldsync.shizuku

import android.content.ClipData
import android.os.Binder
import android.os.Bundle
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kotlin.system.exitProcess

/**
 * Shizuku UserService: Shizuku starts this class in its own app_process as the shell user
 * (uid 2000), loaded from this APK. It talks to the system "clipboard" service directly with the
 * shell identity, which may read the clipboard in the background (READ_CLIPBOARD_IN_BACKGROUND),
 * and forwards text clips to the app over [IClipCallback]. It also hosts the instant hotspot
 * ([HotspotShell]), which needs the shell identity for the tethering and soft AP config calls.
 *
 * Hidden APIs are reached by reflection. app_process is not a zygote-forked app, so the runtime
 * does not enforce hidden-API restrictions here (Shizuku's own server relies on the same fact).
 * IClipboard signatures differ by release, so methods are picked by name and parameter count and
 * their arguments are filled by type:
 *  - API 29-30: getPrimaryClip(pkg, userId); add/removePrimaryClipChangedListener(l, pkg, userId)
 *  - API 31-33: + attributionTag:  getPrimaryClip(pkg, tag, userId); add/remove(l, pkg, tag, userId)
 *  - API 34-36: + deviceId:        getPrimaryClip(pkg, tag, userId, deviceId); add/remove(l, pkg, tag, userId, deviceId)
 *
 * Must keep a public no-argument constructor (Shizuku instantiates it reflectively).
 */
class ClipUserService : IClipService.Stub() {

    companion object {
        private const val TAG = "FoldSyncClipSvc"
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val LISTENER_DESCRIPTOR = "android.content.IOnPrimaryClipChangedListener"
        /** ClipDescription.EXTRA_IS_SENSITIVE (API 33), set by password managers. */
        private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
        /** TextPaster.EXTRA_TYPING (screen package; not imported to keep this service's classes apart). */
        private const val FOLDSYNC_IMAGE_AUTHORITY = "io.github.andrewhnn.foldsync.clipboard"
        private const val EXTRA_TYPING = "io.github.andrewhnn.foldsync.TYPING"
        private const val CLIP_MAX_BYTES = 32 * 1024
        /** Context.DEVICE_ID_DEFAULT */
        private const val DEVICE_ID_DEFAULT = 0
        /** The listener can fire more than once for one copy; drop identical text within this window. */
        private const val DUPLICATE_WINDOW_MS = 1_500L
    }

    private val lock = Any()
    private var clipboard: Any? = null
    private var getClip: Method? = null
    private var removeListener: Method? = null
    private var listenerIface: Class<*>? = null
    private var listenerProxy: Any? = null
    private var callback: IClipCallback? = null
    private var userId = 0
    private var lastTimestamp: Long? = null
    private var lastText: String? = null
    private var lastAt = 0L

    private val callbackDeath = IBinder.DeathRecipient {
        // The app process died: nothing left to report to.
        Log.i(TAG, "app callback died, exiting")
        runCatching { CallAudioStream.stop("app died") }
        runCatching { SoundMuteGuard.unmute(null, "app died") }
        runCatching { CallVolumeGuard.restore(null, "app died") }
        synchronized(lock) { stopLocked() }
        exitProcess(0)
    }

    /** Our own IOnPrimaryClipChangedListener: its only method is oneway dispatchPrimaryClipChanged(). */
    private val listenerBinder = object : Binder(LISTENER_DESCRIPTOR) {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == FIRST_CALL_TRANSACTION) {
                onPrimaryClipChanged()
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    override fun destroy() {
        runCatching { OutputAudioShell.stop() }
        runCatching { CallAudioStream.stop("service destroyed") }
        runCatching { SoundMuteGuard.unmute(null, "service destroyed") }
        runCatching { CallVolumeGuard.restore(null, "service destroyed") }
        synchronized(lock) { stopLocked() }
        exitProcess(0)
    }

    override fun stop() {
        synchronized(lock) { stopLocked() }
    }

    // ---- AirPlay output audio (OutputAudioShell) ----

    override fun startOutputAudio(sampleRate: Int): android.os.ParcelFileDescriptor? = OutputAudioShell.start(sampleRate)

    override fun stopOutputAudio() = OutputAudioShell.stop()

    // These run as shell, not as the calling app: AudioPolicy and the volume APIs check permissions against
    // Binder.getCallingUid() through the context (createAudioRecordSink returned null for the app's uid).

    override fun startAppAudio(sampleRate: Int, uid: Int): android.os.ParcelFileDescriptor? =
        if (uid > 0) asShell { OutputAudioShell.start(sampleRate, uid) } else null

    override fun projectedAppUid(): Int = asShell { ProjectedApp.uid() }

    override fun getAppVolume(uid: Int): Int = asShell { AppVolumeShell.get(uid) }

    override fun setAppVolume(uid: Int, volume: Int): String = asShell { AppVolumeShell.set(uid, volume) }

    private inline fun <T> asShell(block: () -> T): T {
        val token = Binder.clearCallingIdentity()
        try {
            return block()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    // ---- instant hotspot (HotspotShell); independent of the clipboard listener and its lock ----

    private val hotspot = HotspotShell()

    init {
        // A previous UserService process may have died mid-call with the earpiece silenced: put it back.
        runCatching { SoundMuteGuard.recoverOnStart() }
        // Older builds changed the voice-call volume instead; put any state they left back too.
        runCatching { CallVolumeGuard.recoverOnStart() }
    }

    // ---- call audio: feasibility probe (CallAudioProbe, logs only) and the stream to the Mac (CallAudioStream) ----

    // Not run automatically any more: during a call it would hold the voice-call capture sources that
    // CallAudioStream uses. Still callable through probeCallAudio() for diagnostics.

    override fun probeCallAudio(): String = try {
        CallAudioProbe.probeAsync("call active")
    } catch (t: Throwable) {
        "error ${t.javaClass.simpleName}"
    }

    override fun startCallAudio(
        addrsCsv: String?,
        port: Int,
        callId: String?,
        sendKey: ByteArray?,
        recvKey: ByteArray?,
        mic: Boolean,
    ): String = try {
        val addrs = addrsCsv.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        when {
            addrs.isEmpty() || port !in 1..65535 -> "error bad address"
            callId.isNullOrEmpty() -> "error no call id"
            sendKey == null || sendKey.size != 32 || recvKey == null || recvKey.size != 32 -> "error bad keys"
            else -> CallAudioStream.start(addrs, port, callId, sendKey, recvKey, mic)
        }
    } catch (t: Throwable) {
        "error ${t.javaClass.simpleName}"
    }

    override fun restoreCallVolume(): String = try {
        val mute = SoundMuteGuard.unmute(null, "app asked")
        val vol = CallVolumeGuard.restore(null, "app asked")
        "mute: $mute; volume: $vol"
    } catch (t: Throwable) {
        "error ${t.javaClass.simpleName}"
    }

    override fun stopCallAudio(): String = try {
        CallAudioStream.stop("app asked")
    } catch (t: Throwable) {
        "error ${t.javaClass.simpleName}"
    }

    override fun hotspotStart(): String = hotspot.start()

    override fun hotspotStop(): String = hotspot.stop()

    override fun hotspotInfo(): Bundle = hotspot.info()

    override fun hotspotCheckIe(reapply: Boolean): String = hotspot.checkIe(reapply)

    // ---- Handoff (HandoffShell): top task and the deep read on a Mac click ----

    private val handoff = HandoffShell()

    override fun handoffTopTask(): Bundle = handoff.topTask()

    override fun handoffRead(pkg: String?, screen: Boolean): Bundle =
        if (pkg.isNullOrBlank()) Bundle() else handoff.read(pkg, screen)

    // ---- Android's own Handoff (ContinuityShell): the Mac in the taskbar ----

    private val continuity = ContinuityShell()

    override fun continuityOffer(userId: Int, task: Int, pkg: String?, callback: IContinuityCallback?) {
        if (!pkg.isNullOrBlank() && callback != null) continuity.offer(userId, task, pkg, callback)
    }

    override fun continuityAnswer(task: Int, url: String?, component: String?) = continuity.answer(task, url, component)

    override fun continuityClear() = continuity.clear()

    override fun continuityUndo(userId: Int): String = continuity.undo(userId)

    override fun removeHoverService(): String = HoverServiceCleanup.run()

    override fun start(cb: IClipCallback?, userId: Int): String = synchronized(lock) {
        if (cb == null) return "error no callback"
        stopLocked()
        try {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, "clipboard") as IBinder?
                ?: return "error clipboard service not found"
            val iface = Class.forName("android.content.IClipboard")
            val cbd = Class.forName("android.content.IClipboard\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder) ?: return "error IClipboard.asInterface returned null"
            val lIface = Class.forName(LISTENER_DESCRIPTOR)
            // asInterface() on a Binder with no attached interface yields a Stub.Proxy around it;
            // IClipboard's proxy then writes proxy.asBinder() == listenerBinder into the parcel.
            val proxy = Class.forName("$LISTENER_DESCRIPTOR\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, listenerBinder) ?: return "error listener asInterface returned null"

            val sdk = Build.VERSION.SDK_INT
            val get = pick(iface, "getPrimaryClip", lIface, if (sdk >= 34) 4 else if (sdk >= 31) 3 else 2)
                ?: return "error no usable getPrimaryClip"
            val listenCount = if (sdk >= 34) 5 else if (sdk >= 31) 4 else 3
            val add = pick(iface, "addPrimaryClipChangedListener", lIface, listenCount)
                ?: return "error no usable addPrimaryClipChangedListener"
            val remove = pick(iface, "removePrimaryClipChangedListener", lIface, listenCount)

            this.userId = userId
            clipboard = cbd
            getClip = get
            removeListener = remove
            listenerIface = lIface
            listenerProxy = proxy

            add.invoke(cbd, *args(add, lIface, proxy, userId))
            cb.asBinder().linkToDeath(callbackDeath, 0)
            callback = cb
            val result = "ok uid=${Process.myUid()} sdk=$sdk ${signature(get)}; ${signature(add)}"
            Log.i(TAG, result)
            result
        } catch (t: Throwable) {
            val cause = (t as? InvocationTargetException)?.targetException ?: t
            Log.e(TAG, "start failed", cause)
            clipboard = null
            "error ${cause.javaClass.simpleName}: ${cause.message}"
        }
    }

    private fun stopLocked() {
        val cbd = clipboard
        val remove = removeListener
        val lIface = listenerIface
        val proxy = listenerProxy
        if (cbd != null && remove != null && lIface != null && proxy != null) {
            try {
                remove.invoke(cbd, *args(remove, lIface, proxy, userId))
            } catch (t: Throwable) {
                Log.w(TAG, "removePrimaryClipChangedListener failed", t)
            }
        }
        callback?.let { runCatching { it.asBinder().unlinkToDeath(callbackDeath, 0) } }
        callback = null
        clipboard = null
        lastTimestamp = null
        lastText = null
    }

    /** Binder thread. */
    private fun onPrimaryClipChanged() {
        val text: String
        val cb: IClipCallback
        synchronized(lock) {
            cb = callback ?: return
            val cbd = clipboard ?: return
            val get = getClip ?: return
            val lIface = listenerIface ?: return
            val clip = try {
                get.invoke(cbd, *args(get, lIface, null, userId)) as ClipData?
            } catch (t: Throwable) {
                Log.w(TAG, "getPrimaryClip failed", (t as? InvocationTargetException)?.targetException ?: t)
                return
            }
            val timestamp = clip?.description?.timestamp?.takeIf { it > 0 }
            if (timestamp != null && timestamp == lastTimestamp) return
            lastTimestamp = timestamp
            runCatching { cb.onClipboardChanged() }
            if (clip == null) return
            if (forwardUri(clip, cb)) return
            text = textOf(clip) ?: return
            val now = SystemClock.elapsedRealtime()
            if (text == lastText && now - lastAt < DUPLICATE_WINDOW_MS) {
                Log.i(TAG, "changed: duplicate within window, dropped")
                return
            }
            lastText = text
            lastAt = now
        }
        try {
            cb.onClip(text)
            Log.i(TAG, "changed: delivered ${text.length} chars to app")
        } catch (t: Throwable) {
            Log.w(TAG, "callback failed", t)
        }
    }

    private fun forwardUri(clip: ClipData, cb: IClipCallback): Boolean {
        val description = clip.description
        val item = if (clip.itemCount > 0) clip.getItemAt(0) else return false
        val uri = item.uri
        if (uri?.scheme != "content") return false
        if (uri.authority?.substringAfter('@') == FOLDSYNC_IMAGE_AUTHORITY) return true
        val extras = description.extras
        if (extras?.getBoolean(EXTRA_IS_SENSITIVE) == true || extras?.getBoolean(EXTRA_TYPING) == true) return true
        if (!description.hasMimeType("image/*") && item.text != null &&
            description.hasMimeType("text/plain")) return false
        try {
            // getPrimaryClip grants its caller access to the URI. Open it under that same identity.
            ShellClipboardImage.read(uri, userId)?.use { fd ->
                if (description.hasMimeType("image/*")) {
                    cb.onImage(fd)
                } else {
                    val name = ShellClipboardImage.displayName(uri, userId)
                        ?: description.label?.toString()
                        ?: uri.lastPathSegment
                        ?: "Copied file"
                    val mime = (0 until description.mimeTypeCount)
                        .map(description::getMimeType)
                        .firstOrNull { it.contains('/') && it != "text/uri-list" }
                        ?: "application/octet-stream"
                    cb.onFile(fd, name.substringAfterLast('/').substringAfterLast('\\'), mime)
                }
                Log.i(TAG, "clipboard content descriptor opened as shell")
            }
        } catch (t: Exception) {
            val cause = (t as? InvocationTargetException)?.targetException ?: t
            Log.i(TAG, "clipboard content unavailable as shell: ${cause.javaClass.simpleName}")
        }
        return true
    }

    /** Plain text of the first item, or null for sensitive, non-text, empty or oversized clips. */
    private fun textOf(clip: ClipData): String? {
        val desc = clip.description
        val mimes = desc?.let { d -> (0 until d.mimeTypeCount).joinToString(",") { d.getMimeType(it) } }
        val extras = desc?.extras
        val sensitive = extras != null && extras.getBoolean(EXTRA_IS_SENSITIVE, false)
        // Mirror-window typing puts text on the clipboard to paste it, then the user's clip back: send neither.
        if (extras != null && extras.getBoolean(EXTRA_TYPING, false)) {
            Log.i(TAG, "changed: mirror typing clip, skipped")
            return null
        }
        val item = if (clip.itemCount > 0) clip.getItemAt(0) else null
        // Some sources (and One UI) put only HTML or an intent/uri in the item; fall back to the
        // HTML stripped of tags before giving up.
        val raw: CharSequence? = item?.text
            ?: item?.htmlText?.let { android.text.Html.fromHtml(it, android.text.Html.FROM_HTML_MODE_LEGACY) }
        val text = raw?.toString()?.trim('\uFFFC')
        val bytes = text?.toByteArray(Charsets.UTF_8)?.size ?: -1
        Log.i(
            TAG,
            "changed: items=${clip.itemCount} mimes=[$mimes] sensitive=$sensitive " +
                "hasText=${item?.text != null} hasHtml=${item?.htmlText != null} hasUri=${item?.uri != null} " +
                "hasIntent=${item?.intent != null} bytes=$bytes",
        )
        if (sensitive || text.isNullOrEmpty() || bytes > CLIP_MAX_BYTES) return null
        return text
    }

    /**
     * The method named [name] whose parameters are only listener/String/int, preferring
     * [expected] parameters, else the longest (newest) one.
     */
    private fun pick(iface: Class<*>, name: String, lIface: Class<*>, expected: Int): Method? {
        val candidates = iface.methods.filter { m ->
            m.name == name && m.parameterTypes.all {
                it == String::class.java || it == Int::class.javaPrimitiveType || it == lIface
            }
        }
        return candidates.firstOrNull { it.parameterTypes.size == expected }
            ?: candidates.maxByOrNull { it.parameterTypes.size }
    }

    /** First String = calling package, later Strings (attributionTag) = null; first int = userId, later ints (deviceId) = 0. */
    private fun args(m: Method, lIface: Class<*>, listener: Any?, userId: Int): Array<Any?> {
        var strings = 0
        var ints = 0
        return m.parameterTypes.map { t ->
            when (t) {
                lIface -> listener
                String::class.java -> if (strings++ == 0) SHELL_PACKAGE else null
                Int::class.javaPrimitiveType -> if (ints++ == 0) userId else DEVICE_ID_DEFAULT
                else -> null
            }
        }.toTypedArray()
    }

    private fun signature(m: Method) =
        m.name + m.parameterTypes.joinToString(",", "(", ")") { it.simpleName }
}
