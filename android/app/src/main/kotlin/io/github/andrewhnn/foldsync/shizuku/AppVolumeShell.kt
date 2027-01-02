package io.github.andrewhnn.foldsync.shizuku

import android.media.AudioManager
import android.util.Log

/**
 * Samsung's per-app volume (AudioManager.getAppVolume / setAppVolume, One UI; 0..100, 100 = unchanged), as shell.
 * It is applied to the app's tracks before an AudioPolicy mix captures them (checked on the Fold), so for a
 * one-app cast it sets that app's loudness on the receiver, from Samsung's own volume panel, while the media
 * volume bar keeps controlling the Fold's speaker.
 */
internal object AppVolumeShell {
    private const val TAG = "FoldSyncAirPlay"

    /** [get]'s answer on a phone that has no per-app volume at all, as opposed to -1 for a failed read. */
    const val UNSUPPORTED = -2

    fun get(uid: Int): Int = try {
        AudioManager::class.java.getMethod("getAppVolume", Int::class.javaPrimitiveType)
            .invoke(audio(), uid) as Int
    } catch (e: NoSuchMethodException) {
        UNSUPPORTED
    } catch (t: Throwable) {
        Log.w(TAG, "app volume: get($uid) ${CallAudioProbe.describe(t)}")
        -1
    }

    fun set(uid: Int, volume: Int): String = try {
        val audio = audio()
        AudioManager::class.java.getMethod("setAppVolume", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .invoke(audio, uid, volume.coerceIn(0, 100))
        val now = get(uid)
        Log.i(TAG, "app volume: uid $uid set to $volume, now $now")
        "ok $now"
    } catch (t: Throwable) {
        Log.w(TAG, "app volume: set($uid, $volume) ${CallAudioProbe.describe(t)}")
        "error ${CallAudioProbe.describe(t)}"
    }

    private fun audio(): AudioManager {
        val ctx = checkNotNull(CallAudioProbe.shellContext()) { "no shell context" }
        return checkNotNull(CallAudioProbe.shellAudioManager(ctx)) { "no AudioManager" }
    }
}
