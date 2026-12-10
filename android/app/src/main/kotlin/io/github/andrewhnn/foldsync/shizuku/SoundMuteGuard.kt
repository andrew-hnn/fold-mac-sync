package io.github.andrewhnn.foldsync.shizuku

import android.annotation.SuppressLint
import android.media.AudioManager
import android.util.Log
import java.io.File

/**
 * Silences the Fold's own output while [CallAudioStream] sends the call to the Mac, using Samsung's audio-HAL
 * parameter `l_all_sound_mute_enable`. Tested on the Fold 6 (One UI 9): it silences the earpiece (and any headset
 * the call is on) while the VOICE_DOWNLINK capture that goes to the Mac keeps the caller's voice. The framework's
 * STREAM_VOICE_CALL mute ([CallVolumeGuard]) is accepted but ignored by the modem path, so this replaces it.
 *
 * It mutes every sound on the phone, so it must never be left on: a marker file is written before muting and
 * removed after unmuting, and [recoverOnStart] unmutes when the marker is left behind by a process that died.
 * Runs in the shell UserService (uid 2000). Logs outcomes only (tag FoldSyncCallAudio).
 */
@SuppressLint("PrivateApi")
internal object SoundMuteGuard {

    private const val TAG = "FoldSyncCallAudio"
    private const val KEY = "l_all_sound_mute_enable"

    /** Shell-writable, survives the UserService process. */
    private val MARKER = File("/data/local/tmp/foldsync_all_sound_mute")

    private val lock = Any()
    /** The session that muted (only it may unmute with a non-null owner, so a replaced session can't undo its successor). */
    private var owner: Any? = null

    /** Mutes all phone output. Never throws. */
    fun mute(who: Any, am: AudioManager?): String = synchronized(lock) {
        try {
            runCatching { MARKER.writeText("1") }
            val how = set(true, am)
            owner = who
            Log.i(TAG, "all-sound mute on via $how")
            how
        } catch (t: Throwable) {
            Log.w(TAG, "all-sound mute failed: ${t.javaClass.simpleName}")
            "error"
        }
    }

    /**
     * Unmutes. With [who] non-null only if that session muted; with null always (call ended, service ending,
     * startup recovery). No-op when nothing was muted. Never throws.
     */
    fun unmute(who: Any?, reason: String, am: AudioManager? = null): String = synchronized(lock) {
        try {
            if (who != null && owner !== who) return "not owner"
            if (owner == null && !MARKER.exists()) return "not muted"
            val how = set(false, am)
            runCatching { MARKER.delete() }
            owner = null
            Log.i(TAG, "all-sound mute off ($reason) via $how")
            how
        } catch (t: Throwable) {
            Log.w(TAG, "all-sound unmute ($reason) failed: ${t.javaClass.simpleName}")
            "error"
        }
    }

    /** At UserService start: unmute if a previous process died while muted. */
    fun recoverOnStart() {
        Thread({
            val pending = synchronized(lock) { owner == null && MARKER.exists() }
            if (pending) Log.i(TAG, "startup: all-sound mute left on -> ${unmute(null, "startup recovery")}")
        }, "FoldSyncSoundMute").start()
    }

    private fun set(on: Boolean, am: AudioManager?): String {
        val kv = "$KEY=$on"
        val manager = am ?: runCatching { CallAudioProbe.shellAudioManager(CallAudioProbe.shellContext()) }.getOrNull()
        if (manager != null) {
            try {
                manager.setParameters(kv)
                return "AudioManager"
            } catch (t: Throwable) {
                Log.w(TAG, "AudioManager.setParameters: ${t.javaClass.simpleName}")
            }
        }
        val cls = Class.forName("android.media.AudioSystem")
        val r = cls.getMethod("setParameters", String::class.java).invoke(null, kv)
        return "AudioSystem($r)"
    }
}
