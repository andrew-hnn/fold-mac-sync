package io.github.andrewhnn.foldsync.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.airplay.AirPlayActivity
import io.github.andrewhnn.foldsync.airplay.AirPlayTileService
import io.github.andrewhnn.foldsync.airplay.AudioCastService
import io.github.andrewhnn.foldsync.airplay.CastStatus
import io.github.andrewhnn.foldsync.assistant.MacActions
import io.github.andrewhnn.foldsync.assistant.MacDisplayTileService
import io.github.andrewhnn.foldsync.call.CallMirror
import io.github.andrewhnn.foldsync.clip.ClipSendActivity
import io.github.andrewhnn.foldsync.data.PairingStore
import io.github.andrewhnn.foldsync.handoff.ContinueFromMacActivity
import io.github.andrewhnn.foldsync.handoff.MacHandoffInbox
import io.github.andrewhnn.foldsync.handoff.TaskbarHandoff
import io.github.andrewhnn.foldsync.notif.NotifListener
import io.github.andrewhnn.foldsync.notif.NotifPrefs
import io.github.andrewhnn.foldsync.notif.QuietNotices
import io.github.andrewhnn.foldsync.pods.NoiseMode
import io.github.andrewhnn.foldsync.pods.OtherHeadphones
import io.github.andrewhnn.foldsync.pods.PodsBattery
import io.github.andrewhnn.foldsync.pods.PodsPrefs
import io.github.andrewhnn.foldsync.pods.PodsService
import io.github.andrewhnn.foldsync.pods.PodsState
import io.github.andrewhnn.foldsync.protocol.PairingUri
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import io.github.andrewhnn.foldsync.screen.ControlCursor
import io.github.andrewhnn.foldsync.screen.ScreenSessions
import io.github.andrewhnn.foldsync.service.SyncService
import io.github.andrewhnn.foldsync.service.SyncState
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import io.github.andrewhnn.foldsync.ui.theme.FoldSyncTheme
import io.github.andrewhnn.foldsync.watch.WatchBattery
import io.github.andrewhnn.foldsync.watch.WatchLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

/** Reads what the pages show, and does what they ask for. The pages themselves are in BridgeScreen.kt and Tabs.kt. */
class MainActivity : ComponentActivity(), BridgeActions {
    private companion object {
        const val SHIZUKU_REQUEST_CODE = 7001
        /** Permissions, headphones and the like don't say when they change. */
        const val LOOK_MS = 5_000L
        const val WATCH_MS = 10_000L
        val CALL_PERMISSIONS = arrayOf(
            Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG,
            Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CONTACTS,
        )
    }

    /** Counts up to have everything read again. */
    private val look = MutableStateFlow(0)
    private fun again() = look.update { it + 1 }

    private val shizukuBinderReceived = Shizuku.OnBinderReceivedListener { again() }
    private val shizukuBinderDead = Shizuku.OnBinderDeadListener { again() }
    private val shizukuPermissionResult = Shizuku.OnRequestPermissionResultListener { _, _ ->
        again()
        SyncService.refreshShizuku(this)
        QuietNotices.apply(this)
    }

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        again()
        SyncService.start(this)
        PodsService.startIfConnected(this)
        // Android no longer asks, or doesn't for a sideloaded app. Its own page for Bridge is the way left.
        val stuck = result.any { (name, ok) -> !ok && name != Manifest.permission.POST_NOTIFICATIONS && !shouldShowRequestPermissionRationale(name) }
        if (stuck) open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private val prefs by lazy { getSharedPreferences("ui", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addBinderReceivedListener(shizukuBinderReceived)
        Shizuku.addBinderDeadListener(shizukuBinderDead)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionResult)
        enableEdgeToEdge()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { delay(LOOK_MS); again() } }
        }
        val states = combine(look, SyncState.status, PodsState.status, CastStatus.receiver, CastStatus.connecting) { _, _, _, _, _ -> }
            .combine(MacHandoffInbox.offer) { _, _ -> }
            .combine(PodsBattery.watchProblem) { _, _ -> }
            .conflate().map { read() }.flowOn(Dispatchers.Default)
            .combine(WatchLink.state) { state, watch -> state.copy(watch = watch) }
        val folds = WindowInfoTracker.getOrCreate(this).windowLayoutInfo(this)
            .map { info -> info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull() }
        val first = read()
        setContent {
            val state by states.collectAsState(first)
            val feature by folds.collectAsState(null)
            // The tab outlives folding, unfolding and closing the app.
            var tab by remember { mutableStateOf(Tab.entries.firstOrNull { it.name == prefs.getString("tab", null) } ?: Tab.DEVICE) }
            LaunchedEffect(tab) {
                if (tab == Tab.WATCH) repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    while (true) { WatchLink.refresh(this@MainActivity); delay(WATCH_MS) }
                }
            }
            FoldSyncTheme {
                BridgeScreen(
                    state, this, tab,
                    { tab = it; prefs.edit().putString("tab", it.name).apply() },
                    with(LocalDensity.current) {
                        feature?.let { f ->
                            val upright = f.orientation == FoldingFeature.Orientation.VERTICAL
                            Fold(
                                upright, (if (upright) f.bounds.left else f.bounds.top).toDp(), (if (upright) f.bounds.right else f.bounds.bottom).toDp(),
                                half = f.state == FoldingFeature.State.HALF_OPENED,
                            )
                        }
                    },
                )
            }
        }
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(shizukuBinderReceived)
        Shizuku.removeBinderDeadListener(shizukuBinderDead)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionResult)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        QuietNotices.postAgain.tryEmit(Unit) // one may have been switched on in Android's settings
        again()
        SyncService.start(this) // no-op unless paired with permissions
        PodsService.startIfConnected(this)
        WatchBattery.refresh(this)
    }

    // region What the pages show. Not on the main thread.

    private fun read(): Bridge {
        val sync = SyncState.status.value
        val watchWidget = WatchBattery.isOn(this)
        return Bridge(
            WatchLink.state.value, headphones(), device(sync), config(sync), watchWidget,
            when {
                !watchWidget -> null
                !ShizukuClipboard.usable() -> "Needs Shizuku or Curtain running"
                else -> PodsBattery.watchProblem.value
            },
        )
    }

    private fun headphones(): Headphones {
        val prefs = PodsPrefs(this)
        val s = PodsState.status.value
        val pods = if (!prefs.enabled || s.link == PodsState.Link.NONE || s.link == PodsState.Link.UNSUPPORTED) null else Headphones.Pods(
            s.name ?: "AirPods", PodsService.describe(s), s.link == PodsState.Link.READY, s.battery, s.charging, s.worn, s.asked ?: s.mode,
        )
        return Headphones(
            PodsService.hasAirPods(this), prefs.enabled, pods, OtherHeadphones.connected(this, if (pods != null) s.address else null),
            prefs.earPause, prefs.soundToPhone, prefs.widget, prefs.settingsPage, s.widgetProblem,
        )
    }

    private fun device(s: SyncState.Status): Device {
        val store = PairingStore.get(this)
        val on = s.ble == SyncState.Ble.SUBSCRIBED
        val (status, tone) = when {
            !store.isPaired -> "" to Tone.OFF
            !s.serviceRunning -> "Sync is off" to Tone.OFF
            else -> when (s.ble) {
                SyncState.Ble.SUBSCRIBED -> "Connected" to Tone.GOOD
                SyncState.Ble.CONNECTED -> "Connecting…" to Tone.WAITING
                SyncState.Ble.BLUETOOTH_OFF -> "Bluetooth is off" to Tone.OFF
                SyncState.Ble.ERROR -> (s.detail ?: "Bluetooth error") to Tone.WAITING
                else -> "Not in reach. Connects by itself when the Mac is near." to Tone.WAITING
            }
        }
        val notif = NotifPrefs.get(this)
        return Device(
            store.isPaired, store.macName?.takeIf { it.isNotBlank() } ?: "Mac", status, tone, s.lastEvent,
            handoff = MacHandoffInbox.offer.value?.app, screen = ScreenSessions.current != null,
            casting = CastStatus.receiver.value, connecting = CastStatus.connecting.value,
            clipboard = when {
                s.shizuku == ShizukuClipboard.Status.ACTIVE -> Line("Both ways, by itself", if (on) Tone.GOOD else Tone.WAITING)
                else -> Line("From the Mac by itself. To the Mac with the tile or Share.", if (on) Tone.GOOD else Tone.WAITING)
            },
            notifications = when {
                !listening() -> Line("Needs notification access, see Config", Tone.WAITING)
                !notif.masterEnabled -> Line("Off", Tone.OFF)
                else -> Line("Shown on the Mac", if (on) Tone.GOOD else Tone.WAITING)
            },
            calls = when {
                !CallMirror.permissions(this).phoneState -> Line("Need phone access, see Config", Tone.WAITING)
                CallMirror.active -> Line("Shown on the Mac", if (on) Tone.GOOD else Tone.WAITING)
                else -> Line("Start with sync", Tone.OFF)
            },
        )
    }

    private fun config(s: SyncState.Status): Config {
        val calls = CallMirror.permissions(this)
        val notif = NotifPrefs.get(this)
        return Config(
            bluetooth = SyncService.hasBlePermissions(this), paired = PairingStore.get(this).isPaired, syncing = s.serviceRunning, shizuku = shizuku(s),
            listener = listening(), battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
            callsMissing = listOfNotNull(
                "phone state".takeIf { !calls.phoneState }, "call log".takeIf { !calls.callLog },
                "answering".takeIf { !calls.answer }, "contacts".takeIf { !calls.contacts },
            ),
            notices = QuietNotices.Kind.entries.map { k ->
                val waiting = QuietNotices.isWaiting(this, k)
                Config.Notice(k.name, k.label, k.about, QuietNotices.isShown(this, k) && !waiting, waiting && !QuietNotices.works())
            },
            mirror = notif.masterEnabled, apps = notif.seenApps().let { seen ->
                seen.map { (pkg, label) -> Config.App(pkg, label, notif.isAppEnabled(pkg), pkg.takeIf { seen.count { it.second == label } > 1 }) }
            },
            pointers = listOf(R.string.uc_cursor_arrow, R.string.uc_cursor_dot, R.string.uc_cursor_ring).map(::getString),
            pointer = ControlCursor.style(this).ordinal,
            canPin = getSystemService(ShortcutManager::class.java).isRequestPinShortcutSupported, tiles = Build.VERSION.SDK_INT >= 33,
            taskbar = if (Build.VERSION.SDK_INT >= 37) TaskbarHandoff.isEnabled(this) else null,
            taskbarProblem = when {
                !s.serviceRunning -> "Needs sync"
                !ShizukuClipboard.usable() -> "Needs Shizuku"
                TaskbarHandoff.browser(this) == null -> NO_BROWSER
                else -> null
            },
        )
    }

    private fun shizuku(s: SyncState.Status): Config.Shizuku {
        val there = ShizukuClipboard.availability(this)
        val text = when (there) {
            ShizukuClipboard.Availability.NOT_INSTALLED -> "Needs Shizuku, which isn't installed"
            ShizukuClipboard.Availability.NOT_RUNNING -> "Shizuku isn't running"
            ShizukuClipboard.Availability.UNSUPPORTED -> "Shizuku is too old (needs 11 or later)"
            ShizukuClipboard.Availability.NEEDS_PERMISSION -> "Sends what you copy to the Mac"
            ShizukuClipboard.Availability.OFF -> "Off"
            ShizukuClipboard.Availability.READY -> when (s.shizuku) {
                ShizukuClipboard.Status.ACTIVE -> "Sends what you copy to the Mac, but no passwords marked sensitive"
                ShizukuClipboard.Status.ERROR -> "Error" + (s.shizukuDetail?.let { ": $it" } ?: "")
                else -> if (s.serviceRunning) "Starting…" else "Starts with sync"
            }
        }
        val ready = there == ShizukuClipboard.Availability.READY
        val tone = when {
            ready && s.shizuku == ShizukuClipboard.Status.ACTIVE -> Tone.GOOD
            there == ShizukuClipboard.Availability.OFF || (ready && s.shizuku != ShizukuClipboard.Status.ERROR) -> Tone.OFF
            else -> Tone.WAITING
        }
        val canSwitch = ready || there == ShizukuClipboard.Availability.OFF
        return Config.Shizuku(text, tone, canSwitch && ShizukuClipboard.isEnabled(this), canSwitch, there == ShizukuClipboard.Availability.NEEDS_PERMISSION)
    }

    private fun listening() = getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(NotifListener.component(this))

    // endregion
    // region Headphones

    override fun noise(mode: NoiseMode) = PodsService.setMode(this, mode)
    override fun pods(on: Boolean) = podsChanged { it.enabled = on }
    override fun earPause(on: Boolean) { PodsPrefs(this).earPause = on; again() }
    override fun soundToPhone(on: Boolean) {
        PodsPrefs(this).soundToPhone = on
        PodsService.soundChanged(this)
        again()
    }
    override fun widget(on: Boolean) = podsChanged { it.widget = on }
    override fun page(on: Boolean) = podsChanged { it.settingsPage = on }
    private fun podsChanged(change: (PodsPrefs) -> Unit) {
        change(PodsPrefs(this))
        PodsService.settingsChanged(this)
        again()
    }
    override fun bluetoothSettings() = open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))

    // endregion
    // region Watch

    override fun lockMac() {
        lifecycleScope.launch { if (!WatchLink.lockMac(this@MainActivity)) say("The watch didn't confirm it, so check whether the Mac is locked") }
    }
    override fun lookForWatch() { WatchLink.startOver(); lifecycleScope.launch { WatchLink.refresh(this@MainActivity) } }

    override fun watchWidget(on: Boolean) { WatchBattery.setOn(this, on); again() }

    // endregion
    // region The Mac

    override fun pair() {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { barcode ->
                val pairing = barcode.rawValue?.let { PairingUri.parse(it) }
                if (pairing == null) {
                    say(getString(R.string.toast_bad_qr))
                    return@addOnSuccessListener
                }
                PairingStore.get(this).save(pairing)
                say(getString(R.string.toast_paired, pairing.macName))
                SyncService.setWanted(this, true)
                SyncService.start(this)
                SyncService.sendHello(this)
                again()
            }
            .addOnFailureListener { e -> say(getString(R.string.toast_scan_failed, e.message)) }
    }

    override fun sendClipboard() = startActivity(Intent(this, ClipSendActivity::class.java))
    override fun useAsDisplay() = screen(ScreenProto.MODE_EXTEND)
    override fun mirrorScreen() = screen(ScreenProto.MODE_MIRROR)
    override fun stopScreen() = screen(ScreenProto.ASK_STOP)
    private fun screen(mode: String) { MacActions.askScreen(this, mode)?.let(::say) }
    override fun airPlay() = startActivity(Intent(this, AirPlayActivity::class.java))
    override fun stopAirPlay() = AudioCastService.stop(this)
    override fun continueFromMac() = startActivity(
        Intent(this, ContinueFromMacActivity::class.java).putExtra(MacHandoffInbox.EXTRA_OFFER, MacHandoffInbox.offer.value?.id?.toString()),
    )

    // endregion
    // region Config

    override fun allowBluetooth() = askPermissions.launch(SyncService.RUNTIME_PERMISSIONS)

    override fun sync(on: Boolean) {
        SyncService.setWanted(this, on)
        if (on) SyncService.start(this) else SyncService.stop(this)
        again()
    }

    override fun clipboard(on: Boolean) {
        ShizukuClipboard.setEnabled(this, on)
        SyncService.refreshShizuku(this)
        again()
    }

    override fun allowShizuku() {
        try {
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                // "Deny and don't ask again" was chosen: only the Shizuku app can change it now.
                say(getString(R.string.toast_shizuku_denied))
            } else {
                Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
            }
        } catch (t: Throwable) {
            say(getString(R.string.toast_shizuku_not_running))
        }
    }

    override fun listenerSettings() {
        // Sideloaded apps hit "restricted settings"; adb works instead (see AndroidManifest.xml).
        try {
            startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, NotifListener.component(this).flattenToString()),
            )
        } catch (e: ActivityNotFoundException) {
            open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    @SuppressLint("BatteryLife") // sideloaded personal app: direct exemption request is intended
    override fun batterySettings() = open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))

    override fun allowCalls() = askPermissions.launch(CALL_PERMISSIONS)

    override fun notice(id: String, show: Boolean) {
        val kind = QuietNotices.Kind.valueOf(id)
        QuietNotices.show(this, kind, show) { done ->
            again()
            if (done) return@show
            val settings = if (getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, kind.channel)
            } else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            open(settings.putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        again()
    }

    override fun mirror(on: Boolean) { NotifPrefs.get(this).masterEnabled = on; again() }
    override fun mirrorApp(id: String, on: Boolean) { NotifPrefs.get(this).setAppEnabled(id, on); again() }
    override fun pointer(index: Int) { ControlCursor.setStyle(this, ControlCursor.Style.entries[index]); again() }

    override fun airPlayTile() = tile(AirPlayTileService::class.java, R.string.airplay_tile_label, R.drawable.ic_airplay)
    override fun displayTile() = tile(MacDisplayTileService::class.java, R.string.mac_display_tile_label, R.drawable.ic_computer)
    private fun tile(service: Class<*>, label: Int, icon: Int) {
        if (Build.VERSION.SDK_INT < 33) return
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, service), getString(label), Icon.createWithResource(this, icon), mainExecutor,
        ) { result ->
            when {
                result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> say("The tile is already there")
                result >= StatusBarManager.TILE_ADD_REQUEST_ERROR_MISMATCHED_PACKAGE -> say("Add it from the edit page of Quick Settings")
            }
        }
    }

    override fun pinHandoff() { if (!MacHandoffInbox.pinShortcut(this)) say(getString(R.string.mac_handoff_pin_unavailable)) }

    override fun taskbar(on: Boolean) { TaskbarHandoff.setEnabled(this, on); again() }

    override fun copyKey() = getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText("Bridge automation key", MacActions.automationKey(this)))

    // endregion

    private fun open(intent: Intent) {
        try { startActivity(intent) } catch (e: ActivityNotFoundException) { say("This phone has no such settings page") }
    }

    private fun say(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}
