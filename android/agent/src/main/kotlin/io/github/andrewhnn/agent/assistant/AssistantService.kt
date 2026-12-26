package io.github.andrewhnn.agent.assistant

import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

/**
 * Android keeps this running while Agent is the assistant app, also after a restart of the phone. That is what lets [WakeService] use
 * the microphone without a page of Agent on the screen.
 */
class AssistantService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        running = this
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

    companion object {
        @Volatile private var running: AssistantService? = null

        /** Whether Agent is the assistant app, and Android has started it. */
        val ready get() = running != null

        /** Opens the card over the app in front. */
        fun show() { running?.showSession(Bundle(), 0) }
    }
}

/** Makes the card when the side key is held or the wake words are heard. */
class OverlayService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = Overlay(this)
}
