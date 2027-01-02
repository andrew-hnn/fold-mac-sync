package io.github.andrewhnn.foldsync.watch

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.IntentCompat
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import io.github.andrewhnn.foldsync.pods.BatteryPlan
import io.github.andrewhnn.foldsync.pods.PodsBattery
import io.github.andrewhnn.foldsync.pods.PodsLink
import io.github.andrewhnn.foldsync.pods.PodsPrefs
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What Bridge on the watch (android/watch, BatterySend.kt) said last. [node] is the watch's Data Layer id, [at] its clock. */
data class WatchSample(val node: String, val level: Int, val charging: Boolean, val at: Long)

/** The watch sends at least every half hour; this also allows for a watch that dozes. */
const val WATCH_MAX_AGE_MS = 2 * 60 * 60_000L

/** How far ahead of the phone the watch's clock may be. */
private const val CLOCK_SLACK_MS = 5 * 60_000L

/**
 * The sample to show, or null. With more than one watch, in the samples or paired ([severalWatches]), it has to be
 * the one that is [nearby] now.
 */
fun pickWatchSample(samples: List<WatchSample>, now: Long, nearby: Set<String>, severalWatches: Boolean): WatchSample? {
    val fresh = samples.filter { it.level in 0..100 && now - it.at in -CLOCK_SLACK_MS..<WATCH_MAX_AGE_MS }
    return if (fresh.size == 1 && !severalWatches) fresh[0] else fresh.singleOrNull { it.node in nearby }
}

/**
 * Puts the watch's battery into the phone's Bluetooth record, where Google's battery widget reads it. Keeps no level:
 * the Data Layer still has the last one after a process death. Main thread.
 */
object WatchBattery {
    private const val PATH = "/bridge/battery"
    /** Until a removal that could not be written is tried again. */
    private const val RETRY_MS = 15 * 60_000L

    fun isOn(context: Context): Boolean = prefs(context).getBoolean("widget", false)

    fun setOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("widget", on).apply()
        refresh(context)
    }

    /** Writes or removes the watch's value, by what is true now. */
    fun refresh(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        if (!isOn(app)) {
            // Only if something of the watch may be left: otherwise this is none of the battery writer's business.
            if (mayBeLeft(app)) PodsBattery.clear(app, BatteryPlan.Of.WATCH)
            expire(app, if (mayBeLeft(app)) RETRY_MS else null)
            return done()
        }
        Wearable.getNodeClient(app).connectedNodes.addOnCompleteListener { nodes ->
            val nearby = if (nodes.isSuccessful) nodes.result.filter { it.isNearby }.map { it.id }.toSet() else emptySet()
            val uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(PATH).build()
            Wearable.getDataClient(app).getDataItems(uri).addOnCompleteListener { items ->
                var samples = emptyList<WatchSample>()
                if (items.isSuccessful) {
                    val buffer = items.result
                    samples = buffer.map { item ->
                        val map = DataMapItem.fromDataItem(item).dataMap
                        WatchSample(item.uri.host.orEmpty(), map.getInt("level", -1), map.getBoolean("charging"), map.getLong("at"))
                    }
                    buffer.release()
                }
                // It may have been switched off while the Data Layer answered.
                if (isOn(app)) apply(app, samples, nearby)
                done()
            }
        }
    }

    private fun apply(app: Context, samples: List<WatchSample>, nearby: Set<String>) {
        val watches = pairedWatches(app)
        val watch = watches.filter(PodsLink::isConnected).singleOrNull()
        val now = System.currentTimeMillis()
        val sample = pickWatchSample(samples, now, nearby, watches.size > 1)
        if (watch != null && sample != null) {
            prefs(app).edit().putString("address", watch.address).apply()
            PodsBattery.show(app, watch.address, sample.level, sample.charging, BatteryPlan.Of.WATCH)
            expire(app, sample.at + WATCH_MAX_AGE_MS - now)
        } else {
            PodsBattery.clear(app, BatteryPlan.Of.WATCH)
            expire(app, if (mayBeLeft(app)) RETRY_MS else null)
        }
    }

    private fun pairedWatches(context: Context): List<BluetoothDevice> =
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) emptyList()
        else context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty().filter(::isWatch)

    private fun isWatch(device: BluetoothDevice): Boolean = try {
        device.bluetoothClass?.deviceClass == BluetoothClass.Device.WEARABLE_WRIST_WATCH
    } catch (e: SecurityException) {
        false
    }

    private fun mayBeLeft(context: Context) = prefs(context).getString("address", null) in PodsPrefs(context).batteryLeft

    /** One alarm to look again, also after the process is gone. It need not be exact. Null: none. */
    private fun expire(context: Context, inMs: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val look = PendingIntent.getBroadcast(
            context, 0, Intent(context, Receiver::class.java).setAction(ACTION_LOOK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (inMs == null) alarms.cancel(look)
        else alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + inMs + 1_000, look)
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("watch", Context.MODE_PRIVATE)

    private const val ACTION_LOOK = "io.github.andrewhnn.foldsync.watch.BATTERY_LOOK"
    /** Writing goes through Shizuku, which needs this process awake a little longer. */
    private const val AWAKE_MS = 8_000L

    /** A watch connected or left, or the value got old. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_LOOK -> {}
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    if (device == null || !isWatch(device)) return
                }
                else -> return
            }
            if (!isOn(context) && !mayBeLeft(context)) return
            val pending = goAsync()
            refresh(context) { Handler(Looper.getMainLooper()).postDelayed({ pending.finish() }, AWAKE_MS) }
        }
    }

    /** The watch sent a new value. */
    class Listener : WearableListenerService() {
        override fun onDataChanged(events: DataEventBuffer) {
            if (!isOn(this)) return
            // This is a background thread. Returning lets the process be frozen, so wait for the write.
            val written = CountDownLatch(1)
            val main = Handler(Looper.getMainLooper())
            main.post { refresh(this) { main.postDelayed({ written.countDown() }, AWAKE_MS) } }
            written.await(AWAKE_MS * 2, TimeUnit.MILLISECONDS)
        }
    }
}
