package io.github.andrewhnn.foldsync.pods

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.andrewhnn.foldsync.BuildConfig
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/**
 * Keeps the phone's own battery display in step with the AirPods and the watch (watch/WatchBattery.kt), through Shizuku. Binds [PodsUserService] only to
 * write, and lets it go soon after. Without Shizuku nothing is written; once Shizuku is back the newest value is.
 * Lives as long as the process, so a value can still be removed after [PodsService] ended. [BatteryPlan] remembers
 * across processes what may still be there. Main thread.
 */
@SuppressLint("StaticFieldLeak") // application context
object PodsBattery {
    private const val TAG = "BridgePods"
    private const val BIND_TIMEOUT_MS = 10_000L
    private const val IDLE_MS = 15_000L
    private const val HOLD_MS = EarPause.RESUME_WITHIN_MS

    /** After a failed write. A new value, Bluetooth or Shizuku coming back tries at once. */
    private val RETRY_S = intArrayOf(30, 120, 600)

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "pods-battery") }
    private var app: Context? = null
    private var plan: BatteryPlan? = null
    private var failures = 0
    private var pages: PagePlan? = null

    /** One kind of write failed and waits for the retry; the other kind goes on. */
    private var batteryFailed = false
    private var pageFailed = false
    private var writing = false

    private class Sound(val address: String, val toAirPods: Boolean, val done: (String) -> Unit)

    /** Waits for the shell. Goes before the other writes: someone is listening. */
    private var sound: Sound? = null

    /** Shizuku is there again. */
    var onShizuku: (() -> Unit)? = null

    /** The sound is to come back soon, so the shell stays. */
    private var hold = false
    private var bound = false
    private var shell: IPodsShell? = null

    fun show(context: Context, address: String, level: Int, charging: Boolean, of: BatteryPlan.Of = BatteryPlan.Of.PODS) {
        plan(context).show(BatteryPlan.Entry(address, level, charging), of)
        again()
    }

    /** Moves the phone's sound. [done] gets the answer of [IPodsShell.setSound]; without Shizuku an error, at once. */
    fun moveSound(context: Context, address: String, toAirPods: Boolean, done: (String) -> Unit) {
        plan(context)
        failSound("error replaced")
        hold = !toAirPods
        sound = Sound(address, toAirPods, done)
        again()
    }

    private fun failSound(why: String) {
        val s = sound ?: return
        sound = null
        s.done(why)
    }

    private fun writeSound(svc: IPodsShell, s: Sound) {
        sound = null
        writing = true
        io.execute {
            val result = runCatching { svc.setSound(s.address, s.toAirPods) }.getOrElse { "error ${it.javaClass.simpleName}" }
            main.post {
                writing = false
                Log.i(TAG, "sound: toAirPods=${s.toAirPods} $result")
                if (!result.startsWith("error") && !batteryFailed && !pageFailed) problem(null)
                s.done(result)
                letGoSoon()
                sync()
            }
        }
    }

    /** Removes the value of [of], and every one from an earlier process that nobody has shown again. */
    fun clear(context: Context, of: BatteryPlan.Of = BatteryPlan.Of.PODS) {
        if (of == BatteryPlan.Of.PODS) hold = false
        plan(context).clear(of)
        again()
    }

    /** Puts Bridge behind the AirPods' page in Bluetooth settings. Others write there too, so call it again at times. */
    fun takePage(context: Context, address: String) {
        pages(context).take(address)
        again()
    }

    /** Puts back what was there before Bridge, for all AirPods and also later, if it can't be done now. */
    fun giveBackPage(context: Context, connected: String?) {
        pages(context).giveBack(connected)
        again()
    }

    private fun pages(context: Context): PagePlan = pages ?: run {
        plan(context)
        val prefs = PodsPrefs(context)
        PagePlan(prefs.pagesOurs) { prefs.pagesOurs = it }.also { pages = it }
    }

    private fun writePage(svc: IPodsShell, pages: PagePlan, job: PagePlan.Job) {
        val prefs = PodsPrefs(app ?: return)
        val ours = SettingsPageService.ENTRY
        // Without a saved entry the record becomes empty, and Google Play services fills it at the next connection.
        val value = if (job.take) ours else prefs.pageBefore(job.address).orEmpty()
        writing = true
        pages.starting(job)
        io.execute {
            val result = runCatching { svc.setPage(job.address, value, if (job.take) null else ours) }
                .getOrElse { "error ${it.javaClass.simpleName}" }
            main.post {
                writing = false
                if (result.startsWith("ok")) {
                    pages.done(job)
                    val before = result.removePrefix("ok").trim()
                    if (!job.take) prefs.setPageBefore(job.address, null)
                    else if (before != ours) prefs.setPageBefore(job.address, before)
                    Log.i(TAG, "settings page: take=${job.take} was ours=${before == ours}")
                    if (!batteryFailed) problem(null)
                } else {
                    Log.w(TAG, "settings page: $result")
                    pageFailed = true
                    failed("The phone refused the change to its Bluetooth settings")
                }
                letGoSoon()
                sync()
            }
        }
    }

    private fun letGoSoon() {
        main.removeCallbacks(letGo)
        main.postDelayed(letGo, if (hold) HOLD_MS else IDLE_MS)
    }

    private fun plan(context: Context): BatteryPlan = plan ?: run {
        val c = context.applicationContext
        app = c
        val prefs = PodsPrefs(c)
        BatteryPlan(prefs.batteryLeft) { prefs.batteryLeft = it }.also {
            plan = it
            Shizuku.addBinderReceivedListener({
                again()
                onShizuku?.invoke()
            }, main)
            Shizuku.addBinderDeadListener({ drop() }, main)
            ContextCompat.registerReceiver(
                c, bluetoothOn, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
            )
        }
    }

    private val bluetoothOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) == BluetoothAdapter.STATE_ON) again()
        }
    }

    private fun again() {
        failures = 0
        retry.run()
    }

    private fun sync() {
        val plan = plan ?: return
        if (writing) return
        val entry = if (batteryFailed) null else plan.next()
        val pages = pages
        val job = if (pageFailed) null else pages?.next()
        if (entry == null && job == null && sound == null) return
        if (!ShizukuClipboard.usable()) {
            problem("Needs Shizuku or Curtain running")
            failSound("error no Shizuku")
            return
        }
        main.removeCallbacks(letGo)
        val svc = shell
        if (svc == null) {
            bind()
            return
        }
        sound?.let {
            writeSound(svc, it)
            return
        }
        if (entry == null) {
            if (pages != null && job != null) writePage(svc, pages, job)
            return
        }
        writing = true
        plan.starting(entry)
        io.execute {
            val result = runCatching { svc.setBattery(entry.address, entry.level, entry.charging) }
                .getOrElse { "error ${it.javaClass.simpleName}" }
            main.post {
                writing = false
                if (result == "ok") {
                    plan.done(entry)
                    if (!pageFailed) problem(null)
                    refreshWidget()
                } else {
                    Log.w(TAG, "battery: $result")
                    batteryFailed = true
                    failed("The phone refused the battery value")
                }
                letGoSoon()
                sync()
            }
        }
    }

    private val retry = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            batteryFailed = false
            pageFailed = false
            sync()
        }
    }

    private fun failed(text: String) {
        problem(text)
        main.removeCallbacks(retry)
        RETRY_S.getOrNull(failures++)?.let { main.postDelayed(retry, it * 1_000L) }
    }

    /** The widget doesn't watch these values; this is its own "read again", and it is open to every app. */
    private fun refreshWidget() {
        val pkg = "com.google.android.settings.intelligence"
        runCatching {
            app?.sendBroadcast(
                Intent("batterywidget.impl.action.update_bluetooth_data")
                    .setComponent(ComponentName(pkg, "$pkg.modules.batterywidget.impl.BatteryWidgetUpdateReceiver")),
            )
        }
    }

    private fun problem(text: String?) = PodsState.update { it.copy(widgetProblem = text) }

    private fun args(context: Context) = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, PodsUserService::class.java.name),
    ).daemon(false).processNameSuffix("pods").debuggable(BuildConfig.DEBUG)
        // A new number per install, so an older build's process is not reused (see ShizukuClipboard).
        .version(
            (context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime / 1000L).toInt() and Int.MAX_VALUE,
        )

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            main.removeCallbacks(giveUp)
            if (binder == null || !binder.pingBinder()) {
                release()
                return
            }
            shell = IPodsShell.Stub.asInterface(binder)
            sync()
            if (!writing) letGoSoon()
        }

        override fun onServiceDisconnected(name: ComponentName?) = drop()
    }

    private val giveUp = Runnable {
        Log.w(TAG, "battery: shell service did not start")
        release()
        failed("Shizuku did not start the helper")
    }
    private val letGo = Runnable { release() }

    private fun bind() {
        if (bound) return
        val context = app ?: return
        try {
            Shizuku.bindUserService(args(context), connection)
            bound = true
            main.postDelayed(giveUp, BIND_TIMEOUT_MS)
        } catch (t: Throwable) {
            Log.w(TAG, "battery: bind failed", t)
            failed("Shizuku did not start the helper")
            failSound("error no helper")
        }
    }

    private fun release() {
        main.removeCallbacks(giveUp)
        main.removeCallbacks(letGo)
        val context = app
        if (bound && context != null) runCatching { Shizuku.unbindUserService(args(context), connection, true) }
        drop()
    }

    private fun drop() {
        main.removeCallbacks(giveUp)
        bound = false
        shell = null
        failSound("error no helper")
    }
}
