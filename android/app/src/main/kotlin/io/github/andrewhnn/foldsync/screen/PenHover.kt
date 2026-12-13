package io.github.andrewhnn.foldsync.screen

import android.content.Context
import android.util.Log
import io.github.andrewhnn.foldsync.shizuku.IClipService
import io.github.andrewhnn.foldsync.shizuku.IPenCallback
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard

/**
 * S Pen side of the hover highlight, app half. While the Hover highlight switch is on and Shizuku is usable,
 * keeps the clip UserService bound and has it report S Pen hover positions ([io.github.andrewhnn.foldsync.shizuku.PenHoverShell]),
 * which go to [HoverHighlightService] like the Mac's pointer. Also turns the accessibility service on, so the
 * pen works without a Universal Control session. Owned by SyncService; [sync] on the main thread.
 */
class PenHover(context: Context, private val clip: ShizukuClipboard) {

    companion object {
        private const val TAG = "FoldSyncPen"
        private const val HOLD = "penHover"
    }

    private val app = context.applicationContext
    @Volatile private var wanted = false

    private val callback = object : IPenCallback.Stub() {
        override fun onPen(x: Float, y: Float, visible: Boolean) {
            if (wanted) HoverHighlightService.pointer(HoverHighlightService.Source.PEN, x, y, visible)
        }
    }

    /** Main thread: starts or stops the pen monitor to match the switch and Shizuku. */
    fun sync() {
        val on = ControlCursor.hoverHighlight(app) && ShizukuClipboard.usable()
        if (on == wanted) return
        wanted = on
        if (on) {
            clip.setHold(true, HOLD)
            clip.withService { svc -> if (svc != null) start(svc) }
        } else {
            HoverHighlightService.clear(HoverHighlightService.Source.PEN)
            clip.withService { svc ->
                runCatching { svc?.penHoverStop() }
                clip.setHold(false, HOLD)
            }
        }
    }

    /**
     * Any thread: the clip UserService (re)connected. A new process has no monitor yet; Shizuku may also have
     * become usable since the last [sync].
     */
    fun onServiceConnected(svc: IClipService) {
        if (!wanted && ControlCursor.hoverHighlight(app)) {
            wanted = true
            clip.setHold(true, HOLD)
        }
        if (wanted) start(svc)
    }

    fun shutdown() {
        wanted = false
        HoverHighlightService.clear(HoverHighlightService.Source.PEN)
        clip.withService { svc -> runCatching { svc?.penHoverStop() } }
        clip.setHold(false, HOLD)
    }

    private fun start(svc: IClipService) {
        val service = runCatching { svc.setHoverHighlight(true) }.getOrElse { "error ${it.javaClass.simpleName}" }
        val pen = runCatching { svc.penHoverStart(callback) }.getOrElse { "error ${it.javaClass.simpleName}" }
        Log.i(TAG, "pen hover: $pen; accessibility service: $service")
    }
}
