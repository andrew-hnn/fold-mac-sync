package io.github.andrewhnn.agent.assistant

import android.app.KeyguardManager
import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.andrewhnn.agent.AskSheet
import io.github.andrewhnn.agent.ui.AgentTheme
import io.github.andrewhnn.agent.ui.BeVietnam

/**
 * The card in Android's own assistant window. It lies over the app in front without pausing it, unlike an activity. Android has no
 * lifecycle for such a window, and Compose needs one, so this is its own.
 */
class Overlay(ctx: Context) : VoiceInteractionSession(ctx), SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    /** Counts the times the card was opened, so that each one starts over. 0 while it is closed. */
    private val opened = mutableIntStateOf(0)
    private var times = 0

    override fun onCreate() {
        super.onCreate()
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
    }

    override fun onCreateContentView(): View {
        window.window?.decorView?.let { it.setViewTreeLifecycleOwner(this); it.setViewTreeSavedStateRegistryOwner(this) }
        return ComposeView(context).apply {
            setContent {
                AgentTheme(BeVietnam) {
                    val time = opened.intValue
                    if (time > 0) key(time) { AskSheet(null, ::hide, { hide() }, askPermission = null) }
                }
            }
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Someone else could be holding a locked phone.
        if (context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return hide()
        registry.currentState = Lifecycle.State.RESUMED
        opened.intValue = ++times
        window.window?.decorView?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    /** Also when another app or the lock screen covers the card, so that it never listens unseen. */
    override fun onHide() {
        super.onHide()
        opened.intValue = 0
        registry.currentState = Lifecycle.State.CREATED
    }

    override fun onDestroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }
}
