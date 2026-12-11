package io.github.andrewhnn.foldsync.screen

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicReference

/**
 * Universal Control's pointer on the Fold (docs/protocol.md "Universal Control"). Android draws no
 * pointer for injected mouse events, so the app draws an arrow in a small overlay window that never
 * takes touches or focus. The window sits one pixel right of and below the hot spot, so it is never
 * over the point that gets clicked (an overlay there would block the click as an untrusted occlusion).
 *
 * Positions come from the shell service at the Mac's mouse rate; only the latest is applied, once
 * per main-thread turn. The app holds SYSTEM_ALERT_WINDOW (shell grants it with appops when a
 * control session starts); without it the pointer is just not drawn.
 */
object ControlCursor {
    private const val TAG = "FoldSyncControl"

    private class Pos(val x: Float, val y: Float, val visible: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val pending = AtomicReference<Pos?>(null)
    private var app: Context? = null
    private var view: ArrowView? = null
    private var params: WindowManager.LayoutParams? = null
    private var failed = false

    /** Any thread. */
    fun update(context: Context, x: Float, y: Float, visible: Boolean) {
        app = context.applicationContext
        if (pending.getAndSet(Pos(x, y, visible)) == null) main.post(::apply)
    }

    /** Any thread: hides it (session ended). */
    fun hide() {
        pending.set(null)
        main.post { remove() }
    }

    private fun apply() {
        val p = pending.getAndSet(null) ?: return
        if (!p.visible) { remove(); return }
        val ctx = app ?: return
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return
        val v = view
        val lp = params
        if (v == null || lp == null) {
            if (failed) return
            val nv = ArrowView(ctx)
            val nlp = WindowManager.LayoutParams(
                nv.w, nv.h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                windowAnimations = 0
                title = "FoldSync pointer"
                x = p.x.toInt() + 1
                y = p.y.toInt() + 1
            }
            try {
                wm.addView(nv, nlp)
                view = nv
                params = nlp
            } catch (t: Throwable) {
                // No overlay permission: control still works, without a visible pointer.
                failed = true
                Log.w(TAG, "cannot show the pointer: ${t.javaClass.simpleName}: ${t.message}")
            }
            return
        }
        val nx = p.x.toInt() + 1
        val ny = p.y.toInt() + 1
        if (nx == lp.x && ny == lp.y) return
        lp.x = nx
        lp.y = ny
        runCatching { wm.updateViewLayout(v, lp) }
    }

    private fun remove() {
        failed = false // try again next session (the grant may have arrived)
        val v = view ?: return
        view = null
        params = null
        runCatching { app?.getSystemService(WindowManager::class.java)?.removeViewImmediate(v) }
    }

    /** The classic arrow, tip at (0, 0): white with a dark outline. */
    private class ArrowView(context: Context) : View(context) {
        private val unit = context.resources.displayMetrics.density * 1.25f
        private val stroke = unit * 1.1f
        val w = (12 * unit + stroke * 2).toInt()
        val h = (19 * unit + stroke * 2).toInt()
        private val path = Path().apply {
            val pts = floatArrayOf(0f, 0f, 0f, 16f, 4f, 12.5f, 7f, 18.5f, 9.5f, 17.5f, 6.8f, 11.5f, 11.5f, 11.5f)
            val o = stroke / 2
            moveTo(o + pts[0] * unit, o + pts[1] * unit)
            var i = 2
            while (i < pts.size) { lineTo(o + pts[i] * unit, o + pts[i + 1] * unit); i += 2 }
            close()
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.FILL }
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1A1A1A.toInt(); style = Paint.Style.STROKE; strokeWidth = stroke; strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawPath(path, fill)
            canvas.drawPath(path, outline)
        }
    }
}
