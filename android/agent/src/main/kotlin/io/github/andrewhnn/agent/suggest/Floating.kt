package io.github.andrewhnn.agent.suggest

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.runtime.Composable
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

    /** The whole screen, in pixels. */
    val screen: Rect get() = manager.maximumWindowMetrics.bounds
    fun px(dp: Int) = (dp * window.resources.displayMetrics.density).toInt()

    fun dp(px: Int) = (px / window.resources.displayMetrics.density).toInt()

    init {
        saved.performRestore(null)
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        view.setContent { PhoneTheme { content() } }
        if (outside != null) view.setOnTouchListener { _, e -> (e.action == MotionEvent.ACTION_OUTSIDE).also { if (it) outside.invoke() } }
        registry.currentState = Lifecycle.State.RESUMED
    }

    /** Shows it, or moves it. [x] and [y] count from the edges that [gravity] names. */
    fun put(gravity: Int, x: Int, y: Int, width: Int = LayoutParams.WRAP_CONTENT, height: Int = LayoutParams.WRAP_CONTENT) {
        val p = LayoutParams(width, height, x, y, LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS or if (outside != null) LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0,
            PixelFormat.TRANSLUCENT)
        p.gravity = gravity
        // The place is counted from the edges of the screen, as the fields are.
        p.fitInsetsTypes = 0
        p.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        p.title = "Agent suggestion"
        if (up) manager.updateViewLayout(view, p) else { manager.addView(view, p); up = true }
    }

    fun close() {
        if (up) manager.removeViewImmediate(view)
        up = false
        registry.currentState = Lifecycle.State.DESTROYED
    }
}
