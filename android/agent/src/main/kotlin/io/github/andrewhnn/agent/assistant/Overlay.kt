package io.github.andrewhnn.agent.assistant

import android.app.KeyguardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.service.voice.VoiceInteractionSession
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.andrewhnn.agent.AskSheet
import io.github.andrewhnn.agent.chat.Chat
import io.github.andrewhnn.agent.ui.PhoneTheme

/**
 * The card in Android's own assistant window. Each time it opens a new chat begins, which ends when it closes. It lies over the app in front without pausing it, unlike an activity. Android has no
 * lifecycle for such a window and no back gesture that Compose knows, so these are its own.
 */
class Overlay(ctx: Context) : VoiceInteractionSession(ctx), SavedStateRegistryOwner, OnBackPressedDispatcherOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val onBackPressedDispatcher = OnBackPressedDispatcher { hide() }

    /** The card, while it is open. Each opening gets a view of its own and starts from nothing. */
    private var card: ComposeView? = null

    override fun onCreate() {
        super.onCreate()
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
    }

    override fun onCreateContentView(): View {
        window.window?.let {
            it.decorView.setViewTreeLifecycleOwner(this)
            it.decorView.setViewTreeSavedStateRegistryOwner(this)
            it.decorView.setViewTreeOnBackPressedDispatcherOwner(this)
            onBackPressedDispatcher.setOnBackInvokedDispatcher(it.onBackInvokedDispatcher)
            seeThrough(it)
        }
        return View(context)
    }

    private fun open() {
        shut()
        card = ComposeView(context).also {
            // In the colours that the phone has now.
            var seen = false
            it.setContent {
                LaunchedEffect(Unit) { repeat(2) { withFrameNanos {} }; seen = true }
                PhoneTheme { AskSheet(remember { Chat.begin() }, null, ::hide, ::hide, askPermission = null) }
            }
            setContentView(it)
            wake(it, SystemClock.uptimeMillis() + DRAWN_MS) { seen }
        }
    }

    /**
     * Asks Android to draw [view] until it is [seen]. On the Fold no frame comes by itself when the card opens again after one of Agent's own
     * pages was open, and the window stays empty. A card that isn't there after all [until] then would only be in the way.
     */
    private fun wake(view: ComposeView, until: Long, seen: () -> Boolean) {
        if (card !== view || seen()) return
        if (SystemClock.uptimeMillis() > until) return hide()
        window.window?.decorView?.run {
            requestLayout()
            invalidate()
            postDelayed({ wake(view, until, seen) }, AGAIN_MS)
        }
    }

    private fun shut() {
        card?.disposeComposition() ?: return
        card = null
        // Left in the window, it would start again by itself the next time Android lays the window out, and listen unseen.
        setContentView(View(context))
    }

    /** Agent draws behind the status and navigation bars. Without the flag Android paints both black, and with its own colours it paints a strip. */
    @Suppress("DEPRECATION")
    private fun seeThrough(w: Window) {
        w.addFlags(LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        w.clearFlags(LayoutParams.FLAG_TRANSLUCENT_NAVIGATION or LayoutParams.FLAG_TRANSLUCENT_STATUS)
        w.setDecorFitsSystemWindows(false)
        w.navigationBarColor = Color.TRANSPARENT
        w.navigationBarDividerColor = Color.TRANSPARENT
        w.statusBarColor = Color.TRANSPARENT
        w.isNavigationBarContrastEnforced = false
        w.isStatusBarContrastEnforced = false
        w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
    }

    /** Dark clock and icons in light mode. Android's own are white, which can hardly be read on a light app behind the card. */
    private fun readable(w: Window) {
        val bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        w.insetsController?.setSystemBarsAppearance(if (context.resources.configuration.isNightModeActive) 0 else bars, bars)
    }

    /** Only for a back that isn't a gesture. */
    override fun onBackPressed() = onBackPressedDispatcher.onBackPressed()

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Someone else could be holding a locked phone.
        if (context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) { shut(); return hide() }
        registry.currentState = Lifecycle.State.RESUMED
        window.window?.let(::readable)
        open()
        window.window?.decorView?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (card != null) window.window?.let(::readable)
    }

    /** Also when another app or the lock screen covers the card, so that it never listens unseen. */
    override fun onHide() {
        super.onHide()
        registry.currentState = Lifecycle.State.CREATED
        shut()
    }

    override fun onDestroy() {
        shut()
        registry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    private companion object {
        /** Far more than the first frame takes. */
        const val DRAWN_MS = 3_000L
        const val AGAIN_MS = 50L
    }
}
