package io.github.andrewhnn.foldsync.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Starts or stops a recap from the background, with no UI: the path a schedule, a place or the phone will use.
 * Only callers holding DUMP (adb shell) can send it, e.g.
 *   adb shell am broadcast -a io.github.andrewhnn.foldsync.recap.START -n io.github.andrewhnn.recap/io.github.andrewhnn.foldsync.wear.RemoteStartReceiver
 * Works only after the adb setup in docs/recap.md (battery allowlist + RECORD_AUDIO app op "allow").
 */
class RemoteStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // adb test hook: --es spec "daily 11:50-11:55" [--ei probeSec 10 --ei gapSec 60]
        if (intent.action?.endsWith("SET_SCHEDULE") == true) {
            Scheduler.prefs(context).edit()
                .putInt("probeSec", intent.getIntExtra("probeSec", 10))
                .putInt("gapSec", intent.getIntExtra("gapSec", 180))
                .apply()
            Scheduler.setSpec(context, intent.getStringExtra("spec").orEmpty())
            return
        }
        val action = if (intent.action?.endsWith("STOP") == true) RecordService.ACTION_STOP else RecordService.ACTION_START
        val svc = Intent(context, RecordService::class.java).setAction(action)
        runCatching {
            if (action == RecordService.ACTION_START) context.startForegroundService(svc) else context.startService(svc)
        }.onFailure { Log.w("RecapRemote", "background $action refused", it) }
    }
}
