package io.github.andrewhnn.recap

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * adb test hook (protected by DUMP, so only the shell can send it): reprocess a saved recording as if the watch
 * had just finished it, e.g. with the screen off:
 * adb shell am broadcast -n io.github.andrewhnn.recap/.DebugReceiver -a io.github.andrewhnn.recap.PROCESS --es session <id>
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val session = intent.getStringExtra("session") ?: return
        RecapProcessor.process(ctx.applicationContext, session, RecapStore.audio(ctx, session).size)
    }
}
