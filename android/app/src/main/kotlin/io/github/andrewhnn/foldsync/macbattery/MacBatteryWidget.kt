package io.github.andrewhnn.foldsync.macbattery

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.IntentCompat
import io.github.andrewhnn.foldsync.pods.MarkPlan
import io.github.andrewhnn.foldsync.pods.PodsBattery
import io.github.andrewhnn.foldsync.pods.PodsPrefs
import io.github.andrewhnn.foldsync.protocol.MacBatteryReport

/**
 * Puts the Mac's battery into the phone's Bluetooth record, where Google's battery widget reads it. The widget only
 * lists connected devices, so the Mac connects as a hands-free unit, once its type is marked so that it gets no calls
 * ([MarkPlan]). The mark comes off only while that link is down. Main thread.
 */
@SuppressLint("MissingPermission", "StaticFieldLeak") // checked in refresh; the plan holds the application context
object MacBatteryWidget {
    /** The Mac sends at least every half hour while it is awake. */
    private const val MAX_AGE_MS = 2 * 60 * 60_000L
    /** Until a removal that could not be done is tried again. */
    private const val RETRY_MS = 15 * 60_000L
    /** Writing goes through Shizuku, which needs this process awake a little longer. */
    private const val AWAKE_MS = 8_000L
    private const val ACTION_LOOK = "io.github.andrewhnn.foldsync.macbattery.LOOK"

    private var marks: MarkPlan? = null

    private class Saved(val report: MacBatteryReport, val at: Long)

    /** [report] null: switched off on the Mac. [answer] gets whether the mark is in place, else why not. */
    fun onReport(context: Context, report: MacBatteryReport?, answer: (Boolean, String?) -> Unit) {
        save(context, report)
        refresh(context, answer)
    }

    /** Writes or removes, by what is true now. */
    fun refresh(context: Context, answer: (Boolean, String?) -> Unit = { _, _ -> }) {
        val app = context.applicationContext
        val saved = load(app)
        if (saved == null && !mayBeLeft(app)) {
            expire(app, null)
            return answer(false, null)
        }
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
        // With Bluetooth off nothing is listed as paired.
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED ||
            adapter == null || !adapter.isEnabled
        ) {
            expire(app, RETRY_MS)
            return answer(false, "failed")
        }
        val bonded = adapter.bondedDevices.orEmpty()
        val now = System.currentTimeMillis()
        val fresh = saved?.takeIf { now - it.at in 0..<MAX_AGE_MS }
        val report = fresh?.report
        val device = report?.let { r -> bonded.firstOrNull { it.address == r.address } }
        val marks = marks(app)
        marks.ours
            .filter { it != device?.address || report?.mark == false }
            .forEach { takeOff(app, adapter, it, bonded) }
        if (fresh == null || report == null || device == null) {
            PodsBattery.clear(app, PodsBattery.Kind.MAC)
            expire(app, if (mayBeLeft(app)) RETRY_MS else null)
            return answer(false, if (report != null) "not_paired" else null)
        }
        expire(app, fresh.at + MAX_AGE_MS - now)
        val show = { PodsBattery.show(app, report.address, report.level, report.charging, PodsBattery.Kind.MAC) }
        if (!report.mark) {
            show()
            return answer(false, null)
        }
        // The mark first, then the level.
        val write = marks.mark(report.address)
        marks.starting(write)
        PodsBattery.setType(app, write) { result ->
            if (result.startsWith("ok")) {
                marks.done(write, result.removePrefix("ok").trim())
                // It may have been switched off meanwhile.
                if (load(app)?.report?.address == report.address) show()
                answer(true, null)
            } else {
                answer(false, if (result.startsWith("error no ")) "shizuku" else "failed")
            }
        }
    }

    private fun takeOff(app: Context, adapter: BluetoothAdapter, address: String, bonded: Set<BluetoothDevice>) {
        val device = bonded.firstOrNull { it.address == address } ?: return marks(app).forget(address)
        whenHandsFreeIsDown(app, adapter, device) {
            // A new report may have come meanwhile.
            val now = load(app)?.report
            if (now?.mark == true && now.address == address) return@whenHandsFreeIsDown
            val write = marks(app).unmark(address) ?: return@whenHandsFreeIsDown
            PodsBattery.setType(app, write) { if (it.startsWith("ok")) marks(app).done(write, it.removePrefix("ok").trim()) }
        }
    }

    private fun whenHandsFreeIsDown(app: Context, adapter: BluetoothAdapter, device: BluetoothDevice, then: () -> Unit) {
        adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                val down = proxy.getConnectionState(device) == BluetoothProfile.STATE_DISCONNECTED
                adapter.closeProfileProxy(profile, proxy)
                if (down) then()
            }

            override fun onServiceDisconnected(profile: Int) {}
        }, BluetoothProfile.HEADSET)
    }

    private fun marks(app: Context): MarkPlan = marks ?: run {
        val prefs = PodsPrefs(app)
        MarkPlan(prefs.macMarked, { prefs.macMarked = it }, prefs::typeBefore, prefs::setTypeBefore).also { marks = it }
    }

    private fun mayBeLeft(context: Context) = PodsPrefs(context).let { it.macLeft.isNotEmpty() || it.macMarked.isNotEmpty() }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("mac_battery", Context.MODE_PRIVATE)

    private fun save(context: Context, report: MacBatteryReport?) {
        val edit = prefs(context).edit().clear()
        if (report != null) {
            edit.putString("address", report.address).putInt("level", report.level)
                .putBoolean("charging", report.charging).putBoolean("mark", report.mark)
                .putLong("at", System.currentTimeMillis())
        }
        edit.apply()
    }

    private fun load(context: Context): Saved? {
        val p = prefs(context)
        val address = p.getString("address", null) ?: return null
        val report = MacBatteryReport(address, p.getInt("level", 0), p.getBoolean("charging", false), p.getBoolean("mark", true))
        return Saved(report, p.getLong("at", 0))
    }

    /** One alarm to look again, also after the process is gone. Null: none. */
    private fun expire(context: Context, inMs: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val look = PendingIntent.getBroadcast(
            context, 0, Intent(context, Receiver::class.java).setAction(ACTION_LOOK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (inMs == null) alarms.cancel(look)
        else alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + inMs + 1_000, look)
    }

    /** The hands-free link or the pairing went, or the report got old. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_LOOK) {
                val address = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    ?.address ?: return
                val reported = load(context)?.report?.address == address
                if (!reported && address !in PodsPrefs(context).macMarked) return
                when (intent.action) {
                    BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                        if (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_DISCONNECTED) return
                        val was = intent.getIntExtra(BluetoothProfile.EXTRA_PREVIOUS_STATE, -1)
                        // A link that was up is gone, not a failed attempt. The Mac reports again before the next one.
                        if (reported && was != BluetoothProfile.STATE_CONNECTING) save(context, null)
                    }
                    BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {}
                    else -> return
                }
            }
            val pending = goAsync()
            refresh(context)
            Handler(Looper.getMainLooper()).postDelayed({ pending.finish() }, AWAKE_MS)
        }
    }
}
