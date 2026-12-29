package io.github.andrewhnn.agent.assistant

import android.app.KeyguardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.PowerManager
import android.service.voice.VoiceInteractionSession
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.andrewhnn.agent.Front
import io.github.andrewhnn.agent.AskSheet
import io.github.andrewhnn.agent.chat.Chat
import io.github.andrewhnn.agent.ui.LocalBlurred
import io.github.andrewhnn.agent.ui.PhoneTheme
import java.util.function.Consumer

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
            it.addFlags(LayoutParams.FLAG_BLUR_BEHIND)
        }
        // It is told at once how things stand, and again with each change.
        context.getSystemService(WindowManager::class.java).addCrossWindowBlurEnabledListener(blur)
        return View(context)
    }

    /** Whether Android blurs the app behind. It doesn't in battery saver, or when the user turned blurs off. */
    private var blurred by mutableStateOf(false)
    private val blur = Consumer<Boolean> { on ->
        blurred = on
        window.window?.let { it.attributes = it.attributes.apply { blurBehindRadius = if (on) (BLUR_DP * context.resources.displayMetrics.density).toInt() else 0 } }
    }

    private fun open() {
        shut()
        val view = ComposeView(context)
        card = view
        var seen = false
        view.setContent {
            LaunchedEffect(Unit) { repeat(2) { withFrameNanos {} }; seen = true }
            // In the colours that the phone has now.
            PhoneTheme { CompositionLocalProvider(LocalBlurred provides blurred) { AskSheet(remember { Chat.begin() }, null, web = false, ::hide, ::hide, askPermission = null) } }
        }
        setContentView(view)
        wake(view, WAKES) { seen }
        watch(view)
    }

    /**
     * Asks Android to draw [view] until it is [seen]. On the Fold no frame comes by itself when the card opens again after one of Agent's own
     * pages was open, and the window stays empty. A card that isn't there after [times] tries would only be in the way. Tries are counted, not
     * seconds, so that a phone that is only busy gets its time.
     */
    private fun wake(view: ComposeView, times: Int, seen: () -> Boolean) {
        if (card !== view || seen()) return
        if (times == 0) return close()
        window.window?.decorView?.run {
            requestLayout()
            invalidate()
            postDelayed({ wake(view, times - 1, seen) }, AGAIN_MS)
        }
    }

    /** Ends the card at once. Android takes the window away a little later. */
    private fun close() {
        shut()
        hide()
    }

    /**
     * Without a lock, or before it comes, Android leaves the card open on a dark screen, and the microphone on. Its broadcast and the display's
     * own signal came many seconds late or not at all, so the open card looks for itself.
     */
    private fun watch(view: ComposeView) {
        if (card !== view) return
        if (!context.getSystemService(PowerManager::class.java).isInteractive) return close()
        window.window?.decorView?.postDelayed({ watch(view) }, LOOK_MS)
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
        Front.card = true
        // Someone else could be holding a locked phone.
        if (context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return close()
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
        Front.card = false
        registry.currentState = Lifecycle.State.CREATED
        shut()
    }

    override fun onDestroy() {
        shut()
        context.getSystemService(WindowManager::class.java).removeCrossWindowBlurEnabledListener(blur)
        registry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
        Front.card = false
    }

    private companion object {
        const val AGAIN_MS = 50L
        const val LOOK_MS = 500L
        /** At least three seconds, far more than the first frame takes. */
        const val WAKES = 60
        /** Enough that the app behind is out of focus, and little enough to stay light work for the phone. */
        const val BLUR_DP = 10
    }
}
