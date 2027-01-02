package io.github.andrewhnn.agent.suggest

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.andrewhnn.agent.ui.PhoneTheme

/**
 * Something small of Agent's over another app. It never takes the keyboard away from that app, and touches beside it go through.
 * Android draws it below the keyboard. Only for the main thread.
 */
class Floating(ctx: Context, private val outside: (() -> Unit)? = null, content: @Composable () -> Unit) : SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    private val window = ctx.createDisplayContext(ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY))
        .createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val manager = window.getSystemService(WindowManager::class.java)
    private val view = ComposeView(window)
    private var up = false
    /** Counts the calls of [stir], so that only the last one goes on. */
    private var stirs = 0
    /** When its content was first drawn, or 0. Until then there is a window that nobody can see. */
    var seen = 0L
        private set
    /** Called when Android never draws it. It is closed by then. */
    var blank: () -> Unit = {}

    /** The whole screen, in pixels. */
    val screen: Rect get() = manager.maximumWindowMetrics.bounds
    fun px(dp: Int) = (dp * window.resources.displayMetrics.density).toInt()

    fun dp(px: Int) = (px / window.resources.displayMetrics.density).toInt()

    init {
        saved.performRestore(null)
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        view.setContent {
            LaunchedEffect(Unit) { repeat(2) { withFrameNanos {} }; seen = SystemClock.uptimeMillis() }
            PhoneTheme { content() }
        }
        if (outside != null) view.setOnTouchListener { _, e -> (e.action == MotionEvent.ACTION_OUTSIDE).also { if (it) outside.invoke() } }
        registry.currentState = Lifecycle.State.RESUMED
    }

    /** Shows it, or moves it. [x] and [y] count from the edges that [gravity] names. [locked]: also over a call screen that stands before the lock. [secure]: not in screenshots, recordings and shared screens. */
    fun put(gravity: Int, x: Int, y: Int, width: Int = LayoutParams.WRAP_CONTENT, height: Int = LayoutParams.WRAP_CONTENT, locked: Boolean = false, secure: Boolean = false) {
        val p = LayoutParams(width, height, x, y, LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS or (if (outside != null) LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0) or (if (locked) @Suppress("DEPRECATION") LayoutParams.FLAG_SHOW_WHEN_LOCKED else 0) or (if (secure) LayoutParams.FLAG_SECURE else 0),
            PixelFormat.TRANSLUCENT)
        p.gravity = gravity
        // The place is counted from the edges of the screen, as the fields are.
        p.fitInsetsTypes = 0
        p.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        p.title = "Agent suggestion"
        if (up) manager.updateViewLayout(view, p) else { manager.addView(view, p); up = true; stir() }
    }

    /**
     * Asks Android to draw it for a moment, and until it was [seen]. On the Fold no frame can come by itself after one of Agent's own pages was
     * open, as in the assistant's card. Call it when what it shows has changed.
     */
    fun stir() = stir(++stirs, 0)

    private fun stir(call: Int, times: Int) {
        if (!up || call != stirs || times >= LEAST && seen > 0) return
        if (times >= MOST) { close(); blank(); return }
        view.requestLayout()
        view.invalidate()
        view.postDelayed({ stir(call, times + 1) }, STIR_MS)
    }

    fun close() {
        if (up) manager.removeViewImmediate(view)
        up = false
        registry.currentState = Lifecycle.State.DESTROYED
    }

    private companion object {
        const val STIR_MS = 50L
        const val LEAST = 12
        const val MOST = 60
    }
}
