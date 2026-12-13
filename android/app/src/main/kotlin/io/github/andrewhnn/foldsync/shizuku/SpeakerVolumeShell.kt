package io.github.andrewhnn.foldsync.shizuku

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.IBinder
import android.util.Log
import java.lang.reflect.Proxy
import java.util.concurrent.Executor

/**
 * The built-in speaker in absolute-volume mode while one app is cast (MODIFY_AUDIO_SETTINGS_PRIVILEGED, held by
 * shell): Samsung's media volume bar keeps working but reports 0..100 to [IVolumeCallback] instead of attenuating
 * the speaker, so it drives the receiver's volume. Absolute mode means the framework applies no volume to the
 * speaker, so the cast app (looped back, see [AppAudioMix]) is unaffected and other media on the speaker plays
 * loud; it lasts only for the cast.
 *
 * Restored by [stop]: behaviour back to VARIABLE (0, not FULL) and the saved media volume, because the system
 * leaves the index at maximum. If this process dies the system resets the behaviour itself (checked on the Fold);
 * if the app dies, [stop] runs from its callback's death notice.
 */
internal object SpeakerVolumeShell {
    private const val TAG = "FoldSyncAirPlay"
    private const val ROLE_OUTPUT = 2
    private const val BEHAVIOR_VARIABLE = 0

    private val lock = Any()
    private var savedIndex: Int? = null
    private var callback: IVolumeCallback? = null
    private val death = IBinder.DeathRecipient { stop("app died") }

    fun start(percent: Int, cb: IVolumeCallback): String = synchronized(lock) {
        try {
            stopLocked("restart")
            val ctx = checkNotNull(CallAudioProbe.shellContext()) { "no shell context" }
            val audio = checkNotNull(CallAudioProbe.shellAudioManager(ctx)) { "no AudioManager" }
            savedIndex = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            setAbsolute(ctx, percent.coerceIn(0, 100), cb)
            callback = cb
            runCatching { cb.asBinder().linkToDeath(death, 0) }
            Log.i(TAG, "speaker volume: absolute from $percent % (saved index $savedIndex)")
            "ok saved=$savedIndex"
        } catch (t: Throwable) {
            val reason = CallAudioProbe.describe(t)
            Log.w(TAG, "speaker volume: $reason")
            stopLocked("start failed")
            "error $reason"
        }
    }

    fun stop(reason: String = "stop"): String = synchronized(lock) { stopLocked(reason) }

    private fun stopLocked(reason: String): String {
        val saved = savedIndex ?: return "idle"
        callback?.let { runCatching { it.asBinder().unlinkToDeath(death, 0) } }
        callback = null
        savedIndex = null
        return try {
            val ctx = checkNotNull(CallAudioProbe.shellContext()) { "no shell context" }
            val audio = checkNotNull(CallAudioProbe.shellAudioManager(ctx)) { "no AudioManager" }
            val adaClass = Class.forName("android.media.AudioDeviceAttributes")
            AudioManager::class.java.getMethod("setDeviceVolumeBehavior", adaClass, Int::class.javaPrimitiveType)
                .invoke(audio, speaker(), BEHAVIOR_VARIABLE)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0)
            Log.i(TAG, "speaker volume: restored ($reason), index $saved")
            "restored $saved"
        } catch (t: Throwable) {
            Log.w(TAG, "speaker volume: restore failed ($reason): ${CallAudioProbe.describe(t)}")
            "error ${CallAudioProbe.describe(t)}"
        }
    }

    private fun speaker(): Any = Class.forName("android.media.AudioDeviceAttributes")
        .getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
        .newInstance(ROLE_OUTPUT, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "")

    private fun setAbsolute(ctx: Context, percent: Int, cb: IVolumeCallback) {
        val adaClass = Class.forName("android.media.AudioDeviceAttributes")
        val infoClass = Class.forName("android.media.VolumeInfo")
        val infoBuilderClass = Class.forName("android.media.VolumeInfo\$Builder")
        val int = Int::class.javaPrimitiveType
        val builder = infoBuilderClass.getConstructor(int).newInstance(AudioManager.STREAM_MUSIC)
        infoBuilderClass.getMethod("setMinVolumeIndex", int).invoke(builder, 0)
        infoBuilderClass.getMethod("setMaxVolumeIndex", int).invoke(builder, 100)
        infoBuilderClass.getMethod("setVolumeIndex", int).invoke(builder, percent)
        val info = infoBuilderClass.getMethod("build").invoke(builder)

        val managerClass = Class.forName("android.media.AudioDeviceVolumeManager")
        // Built with the shell context: the system context's own instance has no op package (NPE on the Fold).
        val manager = managerClass.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
            .newInstance(ctx)
        val listenerClass = Class.forName("android.media.AudioDeviceVolumeManager\$OnAudioDeviceVolumeChangedListener")
        val listener = Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass)) { proxy, method, args ->
            when (method.name) {
                "onAudioDeviceVolumeChanged" -> {
                    val volume = args?.getOrNull(1)
                    if (volume != null) {
                        val index = volume.javaClass.getMethod("getVolumeIndex").invoke(volume) as Int
                        val muted = volume.javaClass.getMethod("isMuted").invoke(volume) as Boolean
                        runCatching { cb.onVolume(index, muted) }
                    }
                    null
                }
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "FoldSyncSpeakerVolume"
                else -> null
            }
        }
        val direct = Executor { it.run() }
        // Android 17 / One UI 9: (device, volume, handlesVolumeAdjustment, executor, listener).
        managerClass.getMethod(
            "setDeviceAbsoluteVolumeBehavior",
            adaClass, infoClass, Boolean::class.javaPrimitiveType, Executor::class.java, listenerClass,
        ).invoke(manager, speaker(), info, false, direct, listener)
    }
}
