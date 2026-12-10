package io.github.andrewhnn.foldsync.shizuku

import android.annotation.SuppressLint
import android.media.AudioManager
import android.os.Binder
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
            var how = set(false, am)
            var state = read(am)
            if (state == true) { Thread.sleep(200); how = set(false, am); state = read(am) }
            // Keep the marker unless the HAL confirms it is off (or can't say), so startup recovery retries.
            if (state != true) runCatching { MARKER.delete() }
            owner = null
            Log.i(TAG, "all-sound mute off ($reason) via $how, now=${state ?: "unknown"}")
            if (state == true) "still muted" else how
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

    /**
     * Runs [block] as the shell uid. Calls arriving from the app over Binder (restoreCallVolume) otherwise carry the
     * app's uid, and Samsung's HAL refuses the parameter for it ("Permission Denied cuid=<app uid>").
     */
    private inline fun <T> asShell(block: () -> T): T {
        val token = Binder.clearCallingIdentity()
        try { return block() } finally { Binder.restoreCallingIdentity(token) }
    }

    /** The HAL's current value, or null if it can't be read. */
    private fun read(am: AudioManager?): Boolean? = asShell {
        runCatching {
            val manager = am ?: CallAudioProbe.shellAudioManager(CallAudioProbe.shellContext())
            val v = manager?.getParameters(KEY)?.substringAfter('=', "")?.trim()?.lowercase()
            when (v) { "true", "1" -> true; "false", "0" -> false; else -> null }
        }.getOrNull()
    }

    private fun set(on: Boolean, am: AudioManager?): String = asShell { set0(on, am) }

    private fun set0(on: Boolean, am: AudioManager?): String {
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
