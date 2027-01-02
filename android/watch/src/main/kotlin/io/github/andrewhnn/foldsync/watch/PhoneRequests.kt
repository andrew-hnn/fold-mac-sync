package io.github.andrewhnn.foldsync.watch

import android.content.Context
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.WearableListenerService
import io.github.andrewhnn.foldsync.watch.unlock.PairedMac
import io.github.andrewhnn.foldsync.watch.unlock.UnlockService
import org.json.JSONObject

/**
 * Answers the Watch tab of Bridge on the phone (android/app, watch/WatchLink.kt): how the watch is doing, and "lock the Mac".
 * There is no request to unlock, because that takes a tap on the watch.
 */
class PhoneRequests : WearableListenerService() {
    override fun onRequest(nodeId: String, path: String, data: ByteArray): Task<ByteArray>? = when (path) {
        "/bridge/state" -> Tasks.forResult(state())
        "/bridge/lock" -> {
            val answer = TaskCompletionSource<ByteArray>()
            // The unlock service lives on the main thread.
            Handler(Looper.getMainLooper()).post { answer.setResult(state(locked = UnlockService.instance?.lockMac() == true)) }
            answer.task
        }
        else -> null
    }

    private fun state(locked: Boolean = false): ByteArray {
        val battery = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val now = UnlockService.current.value
        return JSONObject()
            .put("battery", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).put("charging", battery.isCharging)
            .put("running", now.running).put("paired", now.paired || PairedMac(this).key != null)
            .put("asking", now.asking).put("canLock", now.canLock).put("locked", locked)
            .toString().toByteArray()
    }
}
