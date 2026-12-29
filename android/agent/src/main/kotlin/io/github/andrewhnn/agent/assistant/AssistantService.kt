package io.github.andrewhnn.agent.assistant

import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import io.github.andrewhnn.agent.chat.Chat

/**
 * Android keeps this running while Agent is the assistant app, also after a restart of the phone. That is what lets [WakeService] use
 * the microphone without a page of Agent on the screen.
 */
class AssistantService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        running = this
        applyScreen()
        Chat.start(applicationContext)
        if (WakeService.wanted(this)) WakeService.start(this)
    }

    override fun onShutdown() {
        running = null
        WakeService.stop(this)
        super.onShutdown()
    }

    override fun onDestroy() {
        running = null
        super.onDestroy()
    }

    private fun applyScreen() = setDisabledShowContext(if (screen(this)) 0 else FLAGS)

    companion object {
        private const val FLAGS = VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("assistant", Context.MODE_PRIVATE)
        fun screen(ctx: Context) = prefs(ctx).getBoolean("screen", true)
        fun screen(ctx: Context, on: Boolean) {
            prefs(ctx).edit().putBoolean("screen", on).apply()
            running?.applyScreen()
        }
        fun disabled(ctx: Context, flags: Int) = prefs(ctx).edit().putInt("disabled", flags).apply()
        fun blocked(ctx: Context) = prefs(ctx).getInt("disabled", 0) and VoiceInteractionSession.SHOW_WITH_ASSIST != 0

        @Volatile private var running: AssistantService? = null

        /** Whether Agent is the assistant app, and Android has started it. */
        val ready get() = running != null

        /** Opens the card over the app in front. */
        fun show() { running?.let { it.showSession(Bundle(), if (screen(it)) FLAGS else 0) } }
    }
}

/** Makes the card when the side key is held or the wake words are heard. */
class OverlayService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = Overlay(this)
}
