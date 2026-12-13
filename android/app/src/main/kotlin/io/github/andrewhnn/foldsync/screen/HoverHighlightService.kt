package io.github.andrewhnn.foldsync.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Universal Control's hover highlight (docs/protocol.md "Universal Control"). The Mac's pointer is injected
 * as real hover events, but most Android apps draw nothing for a hovered view, so this service finds the
 * element under the pointer (the deepest clickable, checkable or editable node, as [HoverLogic.target]) and
 * tints it like a hovered button, in an accessibility overlay that never takes input.
 *
 * Optional (Universal Control → Hover highlight, on by default). The shell UserService turns the service on in
 * secure settings when a control session starts with the switch on, because Android 13+ blocks the
 * Settings toggle for sideloaded apps; switching it off calls [disableSelf]. FoldSync's own screens are
 * skipped: Compose already shows their hover states.
 *
 * Reads only node bounds and flags; never text. Window content is read only while the pointer is on the Fold.
 */
class HoverHighlightService : AccessibilityService() {

    companion object {
        private const val TAG = "FoldSyncHover"
        /** Shortest gap between two hit tests while the pointer moves. */
        private const val MOVE_INTERVAL_MS = 40L
        /** Same, after the screen changed under a still pointer (scrolling, animations). */
        private const val CHANGE_INTERVAL_MS = 150L
        private const val FADE_MS = 90L

        private const val WATCHED_EVENTS = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

        @Volatile private var instance: HoverHighlightService? = null

        /** Any thread: [source] is at ([x], [y]) on display 0, or left it / stopped hovering ([visible] false). */
        fun pointer(source: Source, x: Float, y: Float, visible: Boolean) {
            instance?.onPointer(source, x.toInt(), y.toInt(), visible)
        }

        /** Any thread: [source] is gone (control session ended, pen monitor stopped). */
        fun clear(source: Source) {
            instance?.onPointer(source, 0, 0, false)
        }

        /** Main thread: the user switched the highlight off; drop out of the enabled services. */
        fun turnOff() {
            instance?.let { Log.i(TAG, "switched off"); it.disableSelf() }
        }
    }

    /** What is hovering: the Mac's pointer (Universal Control) or the S Pen. The latest to move wins. */
    enum class Source { MAC, PEN }

    private class Point(val source: Source, val x: Int, val y: Int, val visible: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("hover-highlight").apply { start() }
    private val bg = Handler(thread.looper)

    // Pointer and hit-test state, [bg] thread only (except [latest]).
    @Volatile private var latest = Point(Source.MAC, 0, 0, false)
    private var scheduled = false
    private var lastTest = 0L
    private var shown: HoverLogic.Box? = null
    private var stale = true
    /** Event types last asked for; null until set once. */
    @Volatile private var watching: Boolean? = null
    private val rect = Rect()

    // Overlay, main thread only.
    private var view: HighlightView? = null
    private var params: WindowManager.LayoutParams? = null

    override fun onServiceConnected() {
        instance = this
        Log.i(TAG, "connected")
        setWatching(false)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        main.post { removeOverlay() }
        Log.i(TAG, "unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        thread.quitSafely()
        removeOverlay()
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        bg.post {
            if (!latest.visible) return@post
            stale = true
            schedule(CHANGE_INTERVAL_MS)
        }
    }

    // ---- hit testing ([bg]) ----

    private fun onPointer(source: Source, x: Int, y: Int, visible: Boolean) {
        bg.post {
            // A source leaving only hides the highlight if it is the one being shown.
            if (!visible && latest.source != source) return@post
            latest = Point(source, x, y, visible)
            if (!visible) {
                bg.removeCallbacks(test)
                scheduled = false
                stale = true
                show(null)
                setWatching(false)
                return@post
            }
            setWatching(true)
            schedule(MOVE_INTERVAL_MS)
        }
    }

    private fun schedule(interval: Long) {
        if (scheduled) return
        scheduled = true
        val wait = (lastTest + interval - SystemClock.uptimeMillis()).coerceAtLeast(0)
        bg.postDelayed(test, wait)
    }

    private val test = Runnable {
        scheduled = false
        val p = latest
        if (!p.visible) return@Runnable
        // Still over the same element and nothing changed: keep it.
        shown?.let { if (!stale && it.contains(p.x, p.y)) return@Runnable }
        lastTest = SystemClock.uptimeMillis()
        stale = false
        val box = try {
            hitTest(p.x, p.y)
        } catch (t: Throwable) {
            Log.w(TAG, "hit test failed: ${t.javaClass.simpleName}")
            null
        }
        show(box)
    }

    private fun hitTest(x: Int, y: Int): HoverLogic.Box? {
        val window = windows
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .sortedByDescending { it.layer }
            .firstOrNull { it.getBoundsInScreen(rect); rect.contains(x, y) }
            ?: return null
        val root = window.root ?: return null
        if (root.packageName?.toString() == packageName) return null
        val dm = resources.displayMetrics
        val node = HoverLogic.target(
            root, x, y, HoverLogic.maxArea(dm.widthPixels, dm.heightPixels),
            bounds = ::boxOf,
            actionable = { it.isClickable || it.isLongClickable || it.isCheckable || it.isEditable },
            childCount = { it.childCount },
            child = { n, i -> n.getChild(i) },
        ) ?: return null
        return boxOf(node)
    }

    private fun boxOf(n: AccessibilityNodeInfo): HoverLogic.Box? {
        if (!n.isVisibleToUser) return null
        n.getBoundsInScreen(rect)
        return HoverLogic.Box(rect.left, rect.top, rect.right, rect.bottom)
    }

    private fun show(box: HoverLogic.Box?) {
        if (box == shown) return
        shown = box
        main.post { draw(box) }
    }

    /** Asks for change events only while the pointer is on the Fold, so the service is idle otherwise. */
    private fun setWatching(on: Boolean) {
        if (on == watching) return
        watching = on
        main.post {
            val info = serviceInfo ?: return@post
            info.eventTypes = if (on) WATCHED_EVENTS else 0
            info.notificationTimeout = 100
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            runCatching { serviceInfo = info }
        }
    }

    // ---- overlay (main) ----

    private fun draw(box: HoverLogic.Box?) {
        val wm = getSystemService(WindowManager::class.java) ?: return
        val v = view
        if (box == null) {
            v?.animate()?.alpha(0f)?.setDuration(FADE_MS)?.start()
            return
        }
        val lp = params
        if (v == null || lp == null) {
            val nv = HighlightView(this).apply { alpha = 0f }
            val nlp = WindowManager.LayoutParams(
                box.width, box.height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                windowAnimations = 0
                title = "FoldSync hover"
                x = box.left
                y = box.top
            }
            try {
                wm.addView(nv, nlp)
                view = nv
                params = nlp
                nv.animate().alpha(1f).setDuration(FADE_MS).start()
            } catch (t: Throwable) {
                Log.w(TAG, "cannot show the highlight: ${t.javaClass.simpleName}: ${t.message}")
            }
            return
        }
        lp.x = box.left
        lp.y = box.top
        lp.width = box.width
        lp.height = box.height
        runCatching { wm.updateViewLayout(v, lp) }
        v.invalidate()
        v.animate().alpha(1f).setDuration(if (v.alpha == 0f) FADE_MS else 0L).start()
    }

    private fun removeOverlay() {
        val v = view ?: return
        view = null
        params = null
        runCatching { getSystemService(WindowManager::class.java)?.removeViewImmediate(v) }
    }

    /** A hovered-button tint: the system accent at low opacity, with a thin edge, so it reads on light and dark. */
    private class HighlightView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val accent = context.getColor(android.R.color.system_accent1_500)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (accent and 0x00FFFFFF) or 0x2E000000 // ~18%
            style = Paint.Style.FILL
        }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (accent and 0x00FFFFFF) or 0x8C000000.toInt() // ~55%
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
        }
        private val r = RectF()

        override fun onDraw(canvas: Canvas) {
            val half = edge.strokeWidth / 2
            r.set(half, half, width - half, height - half)
            val radius = minOf(minOf(width, height) / 2f, 20 * density)
            canvas.drawRoundRect(r, radius, radius, fill)
            canvas.drawRoundRect(r, radius, radius, edge)
        }
    }
}
