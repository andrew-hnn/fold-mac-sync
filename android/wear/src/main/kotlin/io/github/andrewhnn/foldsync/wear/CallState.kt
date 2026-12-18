package io.github.andrewhnn.foldsync.wear

import android.content.Context
import android.media.AudioManager

internal object CallState {
    enum class Route { IDLE, PRIVATE, SPEAKER }

    fun route(mode: Int, speakerphone: Boolean): Route = when {
        mode != AudioManager.MODE_IN_CALL && mode != AudioManager.MODE_IN_COMMUNICATION -> Route.IDLE
        speakerphone -> Route.SPEAKER
        else -> Route.PRIVATE
    }

    @Suppress("DEPRECATION")
    fun route(ctx: Context): Route {
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return Route.IDLE
        return route(audio.mode, audio.isSpeakerphoneOn)
    }
}
