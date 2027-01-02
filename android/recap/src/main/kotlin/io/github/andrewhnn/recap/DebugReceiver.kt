package io.github.andrewhnn.recap

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * adb test hook (protected by DUMP, so only the shell can send it): summarise a saved recording now, e.g. with the
 * screen off:
 * adb shell am broadcast -n io.github.andrewhnn.recap/.DebugReceiver -a io.github.andrewhnn.recap.PROCESS --es session <id>
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val session = intent.getStringExtra("session") ?: return
        val app = ctx.applicationContext
        if (RecapStore.get(app, session) == null) RecapProcessor.onSessionEnded(app, session, RecapStore.audio(app, session).size)
        RecapProcessor.redo(app, session)
    }
}
