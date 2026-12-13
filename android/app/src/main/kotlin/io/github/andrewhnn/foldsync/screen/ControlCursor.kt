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
import io.github.andrewhnn.foldsync.service.SyncService
import java.util.concurrent.atomic.AtomicReference

/**
 * Universal Control's pointer on the Fold (docs/protocol.md "Universal Control"). Android draws no
 * pointer for injected mouse events, so the app draws a cursor in a small overlay window that never
 * takes touches or focus. The window sits one pixel right of and below the hot spot, so it is never
 * over the point that gets clicked (an overlay there would block the click as an untrusted occlusion).
 *
 * Positions come from the shell service at the Mac's mouse rate; only the latest is applied, once
 * per main-thread turn. The app holds SYSTEM_ALERT_WINDOW (shell grants it with appops when a
 * control session starts); without it the pointer is just not drawn.
 */
object ControlCursor {
    private const val TAG = "FoldSyncControl"
    private const val PREFS = "universal_control"
    private const val KEY_STYLE = "cursor_style"
    private const val KEY_HOVER = "hover_highlight"

    enum class Style(val key: String) {
        ARROW("arrow"), DOT("dot"), RING("ring"),
    }

    private class Pos(val x: Float, val y: Float, val visible: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val pending = AtomicReference<Pos?>(null)
    private var app: Context? = null
    private var view: CursorView? = null
    private var params: WindowManager.LayoutParams? = null
    private var failed = false

    fun style(context: Context): Style {
        val key = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STYLE, null)
        return Style.entries.firstOrNull { it.key == key } ?: Style.ARROW
    }

    fun setStyle(context: Context, style: Style) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_STYLE, style.key).apply()
        main.post { view?.style = style }
    }

    /** Hover highlight ([HoverHighlightService]) switch; on unless the user turned it off. */
    fun hoverHighlight(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_HOVER, true)

    /**
     * Main thread. Covers the Mac pointer and the S Pen. Off drops the service at once; on is applied by the
     * S Pen monitor ([PenHover], through SyncService) and by a running control session.
     */
    fun setHoverHighlight(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_HOVER, on).apply()
        if (!on) HoverHighlightService.turnOff()
        ScreenSessions.applyHoverHighlight(context)
        SyncService.refreshHover(context)
    }

    /** Any thread. */
    fun update(context: Context, x: Float, y: Float, visible: Boolean) {
        app = context.applicationContext
        if (pending.getAndSet(Pos(x, y, visible)) == null) main.post(::apply)
        HoverHighlightService.pointer(HoverHighlightService.Source.MAC, x, y, visible)
    }

    /** Any thread: hides it (session ended). */
    fun hide() {
        pending.set(null)
        main.post { remove() }
        HoverHighlightService.clear(HoverHighlightService.Source.MAC)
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
            val nv = CursorView(ctx, style(ctx))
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

    /** Draws each style inside the same click-safe overlay bounds. */
    private class CursorView(context: Context, initialStyle: Style) : View(context) {
        var style = initialStyle
            set(value) {
                field = value
                invalidate()
            }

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

        private val darkFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A1A1A.toInt() }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = unit
        }

        override fun onDraw(canvas: Canvas) {
            when (style) {
                Style.ARROW -> {
                    canvas.drawPath(path, fill)
                    canvas.drawPath(path, outline)
                }
                Style.DOT -> {
                    val center = 4 * unit
                    canvas.drawCircle(center, center, 3.5f * unit, darkFill)
                    canvas.drawCircle(center, center, 2.5f * unit, fill)
                }
                Style.RING -> {
                    val center = 6 * unit
                    val radius = 4 * unit
                    canvas.drawCircle(center, center, radius, outline)
                    canvas.drawCircle(center, center, radius + unit, outline)
                    canvas.drawCircle(center, center, radius + unit / 2, ring)
                }
            }
        }
    }
}
