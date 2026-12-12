package io.github.andrewhnn.foldsync.airplay

import android.os.ParcelFileDescriptor
import android.util.Log
import com.henry.kite.capture.PcmInputOpener
import com.henry.kite.capture.StreamPcmInput
import io.github.andrewhnn.foldsync.service.SyncService
import io.github.andrewhnn.foldsync.shizuku.IClipService
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * AirPlay audio captured as shell through FoldSync's Shizuku UserService (whole audio output, REMOTE_SUBMIX).
 * Unlike MediaProjection capture, playback leaves the Fold's speaker and the Fold's volume keys scale the sound,
 * so no muting or remote volume session is needed. [start] returns null when Shizuku is not usable or capture
 * does not start; the caller then falls back to MediaProjection capture.
 */
internal object ShellOutputAudio {
    private const val TAG = "FoldSyncAirPlay"
    private const val HOLD = "airplayAudio"

    suspend fun start(sampleRate: Int): PcmInputOpener? {
        val shizuku = SyncService.shizuku ?: return null
        if (!ShizukuClipboard.usable()) return null
        shizuku.setHold(true, HOLD)
        val svc: IClipService? = suspendCancellableCoroutine { cont -> shizuku.withService { cont.resume(it) } }
        val first = svc?.let { runCatching { it.startOutputAudio(sampleRate) }.getOrNull() }
        if (svc == null || first == null) {
            Log.i(TAG, "Shell output audio unavailable; using MediaProjection capture")
            release()
            return null
        }
        Log.i(TAG, "Using shell output audio")
        return Opener(svc, sampleRate, first)
    }

    fun release() {
        SyncService.shizuku?.setHold(false, HOLD)
    }

    /** Hands out the pipe opened by [start] first, then a fresh capture for each later open. */
    private class Opener(
        private val svc: IClipService,
        private val sampleRate: Int,
        private var pending: ParcelFileDescriptor?,
    ) : PcmInputOpener {
        override fun open(): StreamPcmInput {
            val pfd = synchronized(this) { pending.also { pending = null } }
                ?: svc.startOutputAudio(sampleRate)
                ?: error("Shell output audio did not start")
            return StreamPcmInput(ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
                runCatching { svc.stopOutputAudio() }
            }
        }
    }
}
