package io.github.andrewhnn.agent.assistant

import android.app.KeyguardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.os.PowerManager
import android.service.voice.VoiceInteractionSession
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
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
import io.github.andrewhnn.agent.Behind
import io.github.andrewhnn.agent.Front
import io.github.andrewhnn.agent.chat.Chat
import io.github.andrewhnn.agent.page.Page
import io.github.andrewhnn.agent.page.Opening
import io.github.andrewhnn.agent.page.Screenshots
import io.github.andrewhnn.agent.page.useful
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.andrewhnn.agent.ui.LocalBlurred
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
            behind = Behind(context, it).apply { begin() }
        }
        return View(context)
    }

    private var behind: Behind? = null

    private fun open() {
        shut()
        val view = ComposeView(context)
        card = view
        var seen = false
        view.setContent {
            LaunchedEffect(Unit) { repeat(2) { withFrameNanos {} }; seen = true }
            // In the colours that the phone has now.
            PhoneTheme { CompositionLocalProvider(LocalBlurred provides (behind?.blurred == true)) { AskSheet(remember { opening.talk }, null, web = false, ::hide, ::hide, askPermission = null, opening = remember { opening }) } }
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
        forget()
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

    private var opening = Opening(0, 0, false)
    private val assist = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var fallback: Pair<Page?, Boolean>? = null
    private var first = Int.MAX_VALUE
    private val received = mutableSetOf<Int>()
    private var expected = 0
    private var focused = false
    /** The app in front gave nothing. The one beside it must not answer for it. */
    private var blank = false

    private fun reads(current: Opening) = current === opening && !current.closed && AssistantService.screen(context) && !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private val screenshots = Screenshots()

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        val alone = screenshots.received()
        val current = opening
        if (!reads(current)) return
        assist.launch {
            val picture = withContext(Dispatchers.Default) { runCatching { screenshot?.takeIf { alone }?.useful() }.getOrNull() }
            if (reads(current)) current.screenshot(picture)
        }
    }

    override fun onHandleAssist(state: AssistState) {
        val current = opening
        if (!current.enabled || !reads(current)) return
        assist.launch {
            // One for the last card can still arrive, and must not take the place of the one for this card.
            val stale = withContext(Dispatchers.IO) { runCatching { state.stale(current.since) }.getOrNull() }
            if (stale == true || !reads(current)) return@launch
            val empty = stale == null
            val result = withContext(Dispatchers.IO) { runCatching { state.read(context) }.getOrDefault(null to false) }
            val dated = !empty && state.assistStructure?.acquisitionStartTime?.let { it > current.since } == true
            if (!reads(current)) return@launch
            // An empty one has no time, so it can be for the last card and doesn't count.
            if (!empty) received += state.index
            expected = state.count
            current.judge(state.index, state.count, result.first.takeIf { dated })
            if (focused) return@launch
            if (empty && state.isFocused) blank = true
            if (!empty && state.index < first) {
                first = state.index
                fallback = result
            }
            val front = if (state.isFocused && !empty) result else {
                if (received.size < state.count) return@launch
                // Leave an empty one from the app in front time to arrive.
                delay(300)
                if (focused || blank || !reads(current)) return@launch
                fallback ?: return@launch
            }
            focused = true
            fallback = null
            current.deliver(front.first, front.second)
        }
    }

    private fun forget() {
        fallback = null
        if (!opening.closed) {
            if (opening.talk != 0L) lastClose = SystemClock.uptimeMillis()
            opening.close()
            Chat.closed(context.applicationContext, opening.talk)
        }
    }

    // The app can start taking the structure before this session gets onShow.
    private var lastClose = 0L
    private var shown = 0L

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Shown again without a close: the app can already be taking the new structure. That's safe to use once the last card has all of its own, so none of them is still on its way.
        val live = !opening.closed && opening.talk != 0L && focused && received.size >= expected
        forget()
        if (live) lastClose = shown
        shown = SystemClock.uptimeMillis()
        received.clear()
        first = Int.MAX_VALUE
        focused = false
        blank = false
        val disabled = runCatching { userDisabledShowContext }.getOrNull()
        if (disabled != null) AssistantService.disabled(context, disabled)
        val on = AssistantService.screen(context)
        val blocked = AssistantService.blocked(context)
        opening = Opening(Chat.begin(), lastClose, on && !blocked)
        // The side key asks for one even when Agent's own switch is off.
        val asked = showFlags and SHOW_WITH_SCREENSHOT != 0 && (disabled == null || disabled and SHOW_WITH_SCREENSHOT == 0)
        val requested = on && asked && disabled != null
        screenshots.show(asked, shown, requested)
        if (!requested) opening.screenshot(null)
        if (!on) opening.missing = "Turn on “Use what’s on the screen” in Agent’s Setup."
        else if (blocked) opening.missing = "Turn on “Use text from screen” in Android’s assistant settings."
        else if (!requested) opening.missing = "This app didn’t give Agent any text. For a picture, turn on “Use screenshot” in Android’s assistant settings."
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

    /** Every end but the one that [Link] causes: the user's own, a dark screen or another page. */
    override fun hide() {
        Link.closed()
        super.hide()
    }

    /** Also when another app or the lock screen covers the card, so that it never listens unseen. */
    override fun onHide() {
        forget()
        super.onHide()
        Front.card = false
        registry.currentState = Lifecycle.State.CREATED
        shut()
    }

    override fun onDestroy() {
        shut()
        forget()
        assist.cancel()
        behind?.end()
        behind = null
        registry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
        Front.card = false
    }

    private companion object {
        const val AGAIN_MS = 50L
        const val LOOK_MS = 500L
        /** At least three seconds, far more than the first frame takes. */
        const val WAKES = 60
    }
}
