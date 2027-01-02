package io.github.andrewhnn.foldsync.airplay

import android.os.ParcelFileDescriptor
import android.util.Log
import com.henry.kite.capture.PcmInput
import com.henry.kite.capture.PcmInputOpener
import com.henry.kite.capture.StreamPcmInput
import io.github.andrewhnn.foldsync.service.SyncService
import io.github.andrewhnn.foldsync.shizuku.AppVolumeShell
import io.github.andrewhnn.foldsync.shizuku.IClipService
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * AirPlay audio captured as shell through FoldSync's Shizuku UserService. If "A single app" was picked in the
 * capture prompt, only that app is captured (a loopback mix, before the media volume but after Samsung's per-app
 * volume); otherwise the whole output (REMOTE_SUBMIX), which the Fold's media volume
 * scales. Either way playback leaves the Fold's speaker, so no muting or remote volume session is needed.
 * [start] returns null when Shizuku is not usable or capture does not start; the caller then falls back to
 * MediaProjection capture.
 */
internal object ShellOutputAudio {
    private const val TAG = "FoldSyncAirPlay"
    private const val HOLD = "airplayAudio"

    /** Capture that started: [appUid] is the one app captured, or -1 for the whole output. */
    class Started(val input: PcmInputOpener, val appUid: Int, internal val service: IClipService)

    suspend fun start(sampleRate: Int): Started? {
        val shizuku = SyncService.shizuku ?: return null
        if (!ShizukuClipboard.usable()) return null
        shizuku.setHold(true, HOLD)
        val svc: IClipService? = try {
            suspendCancellableCoroutine { cont -> shizuku.withService { cont.resume(it) } }
        } catch (e: CancellationException) {
            release()
            throw e
        }
        if (svc == null) {
            release()
            return null
        }
        val uid = runCatching { svc.projectedAppUid() }.getOrDefault(-1)
        var appUid = -1
        var first: ParcelFileDescriptor? = null
        if (uid > 0) {
            first = runCatching { svc.startAppAudio(sampleRate, uid) }.getOrNull()
            if (first != null) appUid = uid else Log.w(TAG, "App capture for uid $uid failed; capturing everything")
        }
        if (first == null) first = runCatching { svc.startOutputAudio(sampleRate) }.getOrNull()
        if (first == null) {
            Log.i(TAG, "Shell output audio unavailable; using MediaProjection capture")
            release()
            return null
        }
        Log.i(TAG, "Using shell ${if (appUid > 0) "app ($appUid)" else "output"} audio")
        return Started(Opener(svc, sampleRate, appUid, first), appUid, svc)
    }

    /** Samsung's per-app volume (0..100) for [uid], -1 if the read failed, or [AppVolumeShell.UNSUPPORTED]. */
    fun appVolume(started: Started, uid: Int): Int =
        runCatching { started.service.getAppVolume(uid) }.getOrDefault(-1)

    /** Sets Samsung's per-app volume for [uid]; true if it took. */
    fun setAppVolume(started: Started, uid: Int, volume: Int): Boolean {
        val result = runCatching { started.service.setAppVolume(uid, volume) }
            .getOrElse { "error ${it.message}" }
        Log.i(TAG, "App volume for $uid: $result")
        return result.startsWith("ok")
    }

    /** Ends the capture, also when nothing has read from it yet, and gives the sound back to the phone. */
    fun stop(started: Started) {
        runCatching { started.service.stopOutputAudio() }
        release()
    }

    private fun release() {
        SyncService.shizuku?.setHold(false, HOLD)
    }

    /** Hands out the pipe opened by [start] first, then a fresh capture of the same source for each later open. */
    private class Opener(
        private val svc: IClipService,
        private val sampleRate: Int,
        private val appUid: Int,
        private var pending: ParcelFileDescriptor?,
    ) : PcmInputOpener {
        override fun open(): PcmInput {
            val pfd = synchronized(this) { pending.also { pending = null } }
                ?: (if (appUid > 0) svc.startAppAudio(sampleRate, appUid) else svc.startOutputAudio(sampleRate))
                ?: error("Shell output audio did not start")
            val pipe = StreamPcmInput(ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
                runCatching { svc.stopOutputAudio() }
            }
            // Delay and pace the shell audio so capture jitter isn't heard (see PaddedPcmInput).
            return PaddedPcmInput(pipe, bytesPerSecond = sampleRate * 4) { Log.i(TAG, "Shell audio $it") }
        }
    }
}
