package io.github.andrewhnn.foldsync.shizuku

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.IBinder
import android.util.Log
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Silences the Fold's earpiece (voice-call stream only) while [CallAudioStream] sends the call to the Mac, and puts
 * it back exactly afterwards. Runs in the shell UserService (uid 2000: MODIFY_AUDIO_SETTINGS_PRIVILEGED,
 * MODIFY_PHONE_STATE, MODIFY_AUDIO_ROUTING). Logic in [CallVolumeLogic]; this is the Android side.
 *
 * The original state is written to [STATE_FILE] before anything changes, and removed after the restore, so if this
 * process dies mid-call the next UserService start (or the app's call-ended call) restores it.
 * Logs which path worked (tag FoldSyncCallAudio); never numbers or audio.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "BlockedPrivateApi")
internal object CallVolumeGuard {

    private const val TAG = "FoldSyncCallAudio"
    private const val SHELL_PACKAGE = "com.android.shell"
    private const val STREAM_VOICE_CALL = 0
    private const val ADJUST_MUTE = -100
    private const val ADJUST_UNMUTE = 100
    private const val MODE_IN_CALL = 2
    /** AudioDeviceAttributes.ROLE_OUTPUT */
    private const val ROLE_OUTPUT = 2

    /** Shell-writable, survives the UserService process. */
    private val STATE_FILE = File("/data/local/tmp/foldsync_call_volume.txt")

    private val lock = Any()
    /** The session that silenced the stream (only it may restore, so a replaced session can't undo its successor). */
    private var owner: Any? = null
    private var methodsLogged = false

    /** Saves the state and silences the voice-call stream. Never throws. */
    fun silence(who: Any, am: AudioManager?): String = synchronized(lock) {
        try {
            if (am == null) return "no AudioManager".also { Log.i(TAG, "silence: $it") }
            logMethodsOnce(am)
            val (_, r) = CallVolumeLogic.silence(AndroidOps(am), load(), ::persist)
            owner = who
            r.log.forEach { Log.i(TAG, "silence: $it") }
            r.method
        } catch (t: Throwable) {
            Log.w(TAG, "silence failed: ${CallVolumeLogic.describe(t)}")
            "error"
        }
    }

    /**
     * Restores the saved state. With [who] non-null only if that session is the one that silenced it; with null
     * always (call ended, service ending, startup recovery). No-op when nothing is saved. Never throws.
     */
    fun restore(who: Any?, reason: String, am: AudioManager? = null): String = synchronized(lock) {
        try {
            if (who != null && owner !== who) return "not owner"
            val saved = load() ?: run { owner = null; return "nothing saved" }
            val manager = am ?: CallAudioProbe.shellAudioManager(CallAudioProbe.shellContext())
                ?: return "no AudioManager".also { Log.i(TAG, "restore ($reason): $it, kept saved state") }
            val r = CallVolumeLogic.restore(AndroidOps(manager), saved)
            r.log.forEach { Log.i(TAG, "restore ($reason): $it") }
            // Cleared even if a step failed: retrying later could overwrite a volume the user has since changed.
            persist(null)
            owner = null
            if (r.ok) "restored ${r.method}" else "partly restored ${r.method}"
        } catch (t: Throwable) {
            Log.w(TAG, "restore ($reason) failed: ${CallVolumeLogic.describe(t)}")
            "error"
        }
    }

    /** At UserService start: restore a state left by a process that died, unless a session already took it over. */
    fun recoverOnStart() {
        Thread({
            val pending = synchronized(lock) { owner == null && load() != null }
            if (pending) Log.i(TAG, "startup: saved call volume found -> ${restore(null, "startup recovery")}")
        }, "FoldSyncCallVolume").start()
    }

    private fun load(): SavedCallVolume? = try {
        if (STATE_FILE.exists()) SavedCallVolume.decode(STATE_FILE.readText()) else null
    } catch (t: Throwable) {
        Log.w(TAG, "volume state read failed: ${t.javaClass.simpleName}")
        null
    }

    private fun persist(s: SavedCallVolume?) {
        try {
            if (s == null) {
                STATE_FILE.delete()
            } else {
                val tmp = File(STATE_FILE.path + ".tmp")
                tmp.writeText(s.encode())
                if (!tmp.renameTo(STATE_FILE)) { STATE_FILE.writeText(s.encode()); tmp.delete() }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "volume state write failed: ${t.javaClass.simpleName}")
        }
    }

    // ---- discovery log ----

    private val samsungClasses = listOf(
        "android.media.SemAudioManager",
        "com.samsung.android.media.SemAudioManager",
        "com.samsung.android.media.SemAudioSystem",
        "android.media.SemAudioSystem",
        "com.samsung.android.audio.AudioManagerHelper",
    )

    private fun logMethodsOnce(am: AudioManager) {
        if (methodsLogged) return
        methodsLogged = true
        fun interesting(m: Method): Boolean {
            val n = m.name
            return n.contains("Volume") && (n.contains("Voice") || n.contains("Call") || n.startsWith("sem"))
        }
        fun names(c: Class<*>) = (c.methods.toList() + c.declaredMethods.toList()).filter(::interesting)
            .map { it.name + "/" + it.parameterTypes.size }.distinct().sorted()
        runCatching { Log.i(TAG, "volume methods AudioManager: ${names(am.javaClass)}") }
        runCatching { Log.i(TAG, "volume methods IAudioService: ${names(Class.forName("android.media.IAudioService"))}") }
        for (cn in samsungClasses) {
            val c = runCatching { Class.forName(cn) }.getOrNull() ?: continue
            runCatching { Log.i(TAG, "volume methods $cn: ${names(c)}") }
        }
    }

    // ---- Android ops ----

    private class AndroidOps(private val am: AudioManager) : CallVolumeOps {

        private val audioService: Any? by lazy {
            runCatching {
                val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                    .invoke(null, "audio") as IBinder
                Class.forName("android.media.IAudioService\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, b)
            }.getOrNull()
        }

        private val voiceAttrs: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        override fun index(): Int? = am.getStreamVolume(STREAM_VOICE_CALL)
        override fun minIndex(): Int = am.getStreamMinVolume(STREAM_VOICE_CALL)
        override fun isMuted(): Boolean = am.isStreamMute(STREAM_VOICE_CALL)
        override fun inCall(): Boolean = am.mode == MODE_IN_CALL

        override fun routedDevice(): Pair<Int, String>? {
            val list = am.javaClass.getMethod("getDevicesForAttributes", AudioAttributes::class.java).invoke(am, voiceAttrs) as List<*>
            val d = list.firstOrNull() ?: return null
            val type = d.javaClass.getMethod("getType").invoke(d) as Int
            val addr = d.javaClass.getMethod("getAddress").invoke(d) as String? ?: ""
            return type to addr
        }

        override fun setIndexAttempts(index: Int): List<VolumeAttempt> {
            val out = ArrayList<VolumeAttempt>()
            out += VolumeAttempt("AudioManager.setStreamVolume") { am.setStreamVolume(STREAM_VOICE_CALL, index, 0) }
            audioService?.let { svc ->
                for (name in listOf("setStreamVolume", "setStreamVolumeWithAttribution")) {
                    out += serviceAttempts(svc, name, intArrayOf(STREAM_VOICE_CALL, index, 0))
                }
                out += serviceAttempts(svc, "setVolumeIndexForAttributes", intArrayOf(index, 0))
            }
            out += samsungAttempts(index)
            routedDevice0()?.let { (type, addr) ->
                out += VolumeAttempt("AudioManager.setDeviceVolume") { if (!setDeviceIndex(type, addr, index)) error("unsupported") }
            }
            return out
        }

        override fun muteAttempts(): List<VolumeAttempt> = adjustAttempts(ADJUST_MUTE)
        override fun unmuteAttempts(): List<VolumeAttempt> = adjustAttempts(ADJUST_UNMUTE)

        private fun adjustAttempts(direction: Int): List<VolumeAttempt> {
            val out = ArrayList<VolumeAttempt>()
            out += VolumeAttempt("AudioManager.adjustStreamVolume") { am.adjustStreamVolume(STREAM_VOICE_CALL, direction, 0) }
            audioService?.let { svc ->
                for (name in listOf("adjustStreamVolume", "adjustStreamVolumeWithAttribution")) {
                    out += serviceAttempts(svc, name, intArrayOf(STREAM_VOICE_CALL, direction, 0))
                }
            }
            return out
        }

        override fun setDeviceIndex(type: Int, address: String, index: Int): Boolean {
            val vi = volumeInfo(index) ?: return false
            val ada = deviceAttrs(type, address) ?: return false
            val m = am.javaClass.methods.firstOrNull { it.name == "setDeviceVolume" && it.parameterTypes.size == 2 } ?: return false
            m.invoke(am, vi, ada)
            return true
        }

        override fun deviceIndex(type: Int, address: String): Int? {
            val vi = volumeInfo(null) ?: return null
            val ada = deviceAttrs(type, address) ?: return null
            val m = am.javaClass.methods.firstOrNull { it.name == "getDeviceVolume" && it.parameterTypes.size == 2 } ?: return null
            val r = m.invoke(am, vi, ada) ?: return null
            return r.javaClass.getMethod("getVolumeIndex").invoke(r) as Int
        }

        private fun routedDevice0(): Pair<Int, String>? = runCatching { routedDevice() }.getOrNull()

        private fun volumeInfo(index: Int?): Any? = runCatching {
            val b = Class.forName("android.media.VolumeInfo\$Builder").getConstructor(Int::class.javaPrimitiveType).newInstance(STREAM_VOICE_CALL)
            if (index != null) b.javaClass.getMethod("setVolumeIndex", Int::class.javaPrimitiveType).invoke(b, index)
            b.javaClass.getMethod("build").invoke(b)
        }.getOrNull()

        private fun deviceAttrs(type: Int, address: String): Any? = runCatching {
            Class.forName("android.media.AudioDeviceAttributes")
                .getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
                .newInstance(ROLE_OUTPUT, type, address)
        }.getOrNull()

        /** Every overload of [name] on IAudioService whose parameters are ints (exactly [ints]), Strings, AudioAttributes or booleans. */
        private fun serviceAttempts(svc: Any, name: String, ints: IntArray): List<VolumeAttempt> =
            svc.javaClass.methods.filter { it.name == name }.mapNotNull { m ->
                val args = fillArgs(m, ints) ?: return@mapNotNull null
                VolumeAttempt("IAudioService.$name/${m.parameterTypes.size}") { m.invoke(svc, *args) }
            }

        /** Samsung-only setters taking (stream, index, flags), on AudioManager or static on a Samsung audio class. */
        private fun samsungAttempts(index: Int): List<VolumeAttempt> {
            val out = ArrayList<VolumeAttempt>()
            fun candidate(m: Method) = m.name.startsWith("sem") && m.name.contains("set", ignoreCase = true) &&
                m.name.contains("StreamVolume") && m.parameterTypes.size == 3 &&
                m.parameterTypes.all { it == Int::class.javaPrimitiveType }
            am.javaClass.methods.filter(::candidate).forEach { m ->
                out += VolumeAttempt("AudioManager.${m.name}") { m.invoke(am, STREAM_VOICE_CALL, index, 0) }
            }
            for (cn in samsungClasses) {
                val c = runCatching { Class.forName(cn) }.getOrNull() ?: continue
                c.methods.filter { candidate(it) && Modifier.isStatic(it.modifiers) }.forEach { m ->
                    out += VolumeAttempt("${c.simpleName}.${m.name}") { m.invoke(null, STREAM_VOICE_CALL, index, 0) }
                }
            }
            return out
        }

        private fun fillArgs(m: Method, ints: IntArray): Array<Any?>? {
            if (m.parameterTypes.count { it == Int::class.javaPrimitiveType } != ints.size) return null
            var i = 0
            var strings = 0
            return m.parameterTypes.map { t ->
                when (t) {
                    Int::class.javaPrimitiveType -> ints[i++]
                    String::class.java -> if (strings++ == 0) SHELL_PACKAGE else null
                    AudioAttributes::class.java -> voiceAttrs
                    Boolean::class.javaPrimitiveType -> false
                    else -> return null
                }
            }.toTypedArray()
        }
    }
}
