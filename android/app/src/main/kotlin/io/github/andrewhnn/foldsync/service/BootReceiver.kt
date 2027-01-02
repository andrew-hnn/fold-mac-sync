package io.github.andrewhnn.foldsync.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.andrewhnn.foldsync.pods.PodsService

/** After boot and after an APK update: starts SyncService if paired, and PodsService if AirPods are connected. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                SyncService.start(context)
                PodsService.startIfConnected(context)
            }
        }
    }
}
