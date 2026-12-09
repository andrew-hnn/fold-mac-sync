package io.github.andrewhnn.foldsync.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts SyncService after boot (and after an APK update) if paired. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> SyncService.start(context)
        }
    }
}
