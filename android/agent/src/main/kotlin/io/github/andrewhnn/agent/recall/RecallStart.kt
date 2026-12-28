package io.github.andrewhnn.agent.recall

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Starts [RecallService] again after a restart of the phone or an update of Agent. Its notification says when Shizuku has to be started first. */
class RecallStart : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        try { RecallService.start(ctx) } catch (e: IllegalStateException) { Log.w("AgentRecall", "Can't start: ${e.javaClass.simpleName}") }
    }
}
