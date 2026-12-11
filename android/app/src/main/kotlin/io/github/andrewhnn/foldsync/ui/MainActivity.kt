package io.github.andrewhnn.foldsync.ui

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import io.github.andrewhnn.foldsync.handoff.MacHandoffInbox
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.call.CallMirror
import io.github.andrewhnn.foldsync.data.PairingStore
import io.github.andrewhnn.foldsync.notif.NotifListener
import io.github.andrewhnn.foldsync.notif.NotifPrefs
import io.github.andrewhnn.foldsync.protocol.PairingUri
import io.github.andrewhnn.foldsync.service.SyncService
import io.github.andrewhnn.foldsync.service.SyncState
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    private companion object {
        const val SHIZUKU_REQUEST_CODE = 7001
    }

    /** Bumped on resume and after actions so non-observable state (permissions, battery) is re-read. */
    private val refresh = mutableIntStateOf(0)

    private val shizukuBinderReceived = Shizuku.OnBinderReceivedListener { refresh.intValue++ }
    private val shizukuBinderDead = Shizuku.OnBinderDeadListener { refresh.intValue++ }
    private val shizukuPermissionResult = Shizuku.OnRequestPermissionResultListener { _, _ ->
        refresh.intValue++
        SyncService.refreshShizuku(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addBinderReceivedListener(shizukuBinderReceived)
        Shizuku.addBinderDeadListener(shizukuBinderDead)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionResult)
        enableEdgeToEdge()
        setContent {
            val ctx = LocalContext.current
            val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
            MaterialTheme(colorScheme = scheme) {
                SettingsScreen(refresh.intValue, onChanged = { refresh.intValue++ })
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
        refresh.intValue++
        SyncService.start(this) // no-op unless paired with permissions
    }

    @SuppressLint("BatteryLife") // sideloaded personal app: direct exemption request is intended
    private fun requestUnrestrictedBattery() {
        startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
        )
    }

    private fun startPairing(onChanged: () -> Unit) {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { barcode ->
                val pairing = barcode.rawValue?.let { PairingUri.parse(it) }
                if (pairing == null) {
                    Toast.makeText(this, R.string.toast_bad_qr, Toast.LENGTH_LONG).show()
                    return@addOnSuccessListener
                }
                PairingStore.get(this).save(pairing)
                Toast.makeText(this, getString(R.string.toast_paired, pairing.macName), Toast.LENGTH_SHORT).show()
                SyncService.start(this)
                SyncService.sendHello(this)
                onChanged()
            }
            .addOnFailureListener { e ->
                Toast.makeText(this, getString(R.string.toast_scan_failed, e.message), Toast.LENGTH_LONG).show()
            }
    }

    private fun requestShizukuPermission() {
        try {
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                // "Deny and don't ask again" was chosen: only the Shizuku app can change it now.
                Toast.makeText(this, R.string.toast_shizuku_denied, Toast.LENGTH_LONG).show()
            } else {
                Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
            }
        } catch (t: Throwable) {
            Toast.makeText(this, R.string.toast_shizuku_not_running, Toast.LENGTH_SHORT).show()
        }
    }

    @Composable
    private fun ShizukuCard(status: SyncState.Status, onChanged: () -> Unit) {
        val availability = ShizukuClipboard.availability(this)
        val enabled = ShizukuClipboard.isEnabled(this)
        val canToggle = availability == ShizukuClipboard.Availability.READY ||
            availability == ShizukuClipboard.Availability.OFF
        val state = when (availability) {
            ShizukuClipboard.Availability.NOT_INSTALLED -> "Shizuku not installed"
            ShizukuClipboard.Availability.NOT_RUNNING -> "Shizuku not running"
            ShizukuClipboard.Availability.UNSUPPORTED -> "Shizuku too old (needs v11+)"
            ShizukuClipboard.Availability.NEEDS_PERMISSION -> "Needs Shizuku permission"
            ShizukuClipboard.Availability.OFF -> "Off"
            ShizukuClipboard.Availability.READY -> when (status.shizuku) {
                ShizukuClipboard.Status.ACTIVE -> "Active"
                ShizukuClipboard.Status.ERROR -> "Error" + (status.shizukuDetail?.let { ": $it" } ?: "")
                ShizukuClipboard.Status.STARTING -> "Starting…"
                else -> if (status.serviceRunning) "Starting…" else "Ready (starts with the sync service)"
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Automatic clipboard (Shizuku)", style = MaterialTheme.typography.titleMedium)
                        Text("Status: $state", style = MaterialTheme.typography.bodyMedium)
                    }
                    Switch(
                        checked = enabled && canToggle,
                        enabled = canToggle,
                        onCheckedChange = {
                            ShizukuClipboard.setEnabled(this@MainActivity, it)
                            SyncService.refreshShizuku(this@MainActivity)
                            onChanged()
                        },
                    )
                }
                when (availability) {
                    ShizukuClipboard.Availability.NEEDS_PERMISSION -> Button(
                        onClick = { requestShizukuPermission() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Grant Shizuku permission") }
                    ShizukuClipboard.Availability.NOT_INSTALLED, ShizukuClipboard.Availability.NOT_RUNNING -> Text(
                        "Install Shizuku and start it (wireless debugging or adb), then come back. " +
                            "Until then use the tile or share sheet.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    else -> Text(
                        "Sends every text you copy to the Mac. Passwords marked sensitive are skipped.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (status.shizuku == ShizukuClipboard.Status.ACTIVE) {
                    status.shizukuDetail?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                }
            }
        }
    }

    private fun openListenerSettings() {
        val component = NotifListener.component(this).flattenToString()
        try {
            startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component),
            )
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    @Composable
    @Suppress("UNUSED_PARAMETER") // refreshKey only forces recomposition so the reads below re-run
    private fun NotificationsCard(refreshKey: Int, onChanged: () -> Unit) {
        val prefs = NotifPrefs.get(this)
        val granted = getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(NotifListener.component(this))
        val master = prefs.masterEnabled
        val apps = prefs.seenApps()
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Notifications", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Listener access: ${if (granted) "granted" else "not granted"}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (!granted) {
                    // Sideloaded apps hit "restricted settings"; adb works instead:
                    // adb shell cmd notification allow_listener io.github.andrewhnn.foldsync/io.github.andrewhnn.foldsync.notif.NotifListener
                    Button(onClick = { openListenerSettings() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Open notification access settings")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Mirror notifications", modifier = Modifier.weight(1f))
                    Switch(
                        checked = master,
                        onCheckedChange = { prefs.masterEnabled = it; onChanged() },
                    )
                }
                if (apps.isEmpty()) {
                    Text(
                        "Apps appear here after they post a notification.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    HorizontalDivider()
                    Text("Mirror to Mac", style = MaterialTheme.typography.labelLarge)
                    apps.forEach { (pkg, label) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.bodyMedium)
                                Text(pkg, style = MaterialTheme.typography.labelSmall)
                            }
                            Switch(
                                checked = prefs.isAppEnabled(pkg),
                                enabled = master,
                                onCheckedChange = { prefs.setAppEnabled(pkg, it); onChanged() },
                            )
                        }
                    }
                }
            }
        }
    }

    /** Call mirroring status only. No permission requests here: they are granted with `adb shell pm grant`. */
    @Composable
    @Suppress("UNUSED_PARAMETER") // refreshKey only forces recomposition so the reads below re-run
    private fun CallsCard(refreshKey: Int, status: SyncState.Status) {
        val p = CallMirror.permissions(this)
        val state = when {
            !p.phoneState -> "Inactive (READ_PHONE_STATE not granted)"
            !status.serviceRunning -> "Ready (starts with the sync service)"
            CallMirror.active -> "Active"
            else -> "Starting…"
        }
        fun mark(ok: Boolean) = if (ok) "granted" else "not granted"
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Calls", style = MaterialTheme.typography.titleMedium)
                Text("Status: $state", style = MaterialTheme.typography.bodyMedium)
                Text("Phone state: ${mark(p.phoneState)}", style = MaterialTheme.typography.bodySmall)
                Text("Number (call log): ${mark(p.callLog)}", style = MaterialTheme.typography.bodySmall)
                Text("Answer/hang up: ${mark(p.answer)}", style = MaterialTheme.typography.bodySmall)
                Text("Contact names: ${mark(p.contacts)}", style = MaterialTheme.typography.bodySmall)
                if (!(p.phoneState && p.callLog && p.answer && p.contacts)) {
                    Text(
                        "Grant over adb: adb shell pm grant $packageName android.permission.READ_PHONE_STATE " +
                            "(and READ_CALL_LOG, ANSWER_PHONE_CALLS, READ_CONTACTS), then reopen FoldSync.",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }

    @Composable
    @Suppress("UNUSED_PARAMETER") // refreshKey only forces recomposition so the reads below re-run
    private fun SettingsScreen(refreshKey: Int, onChanged: () -> Unit) {
        val status by SyncState.status.collectAsState()
        val store = PairingStore.get(this)
        val paired = store.isPaired
        val macName = store.macName.orEmpty()
        val missingPerms = SyncService.RUNTIME_PERMISSIONS.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        val batteryOk = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

        val permLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) {
            onChanged()
            SyncService.start(this)
        }

        Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(getString(R.string.app_name), style = MaterialTheme.typography.headlineMedium)

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(if (paired) "Paired with: ${macName.ifBlank { "Mac" }}" else "Not paired")
                        Text("Service: ${if (status.serviceRunning) "running" else "stopped"}")
                        Text("BLE: ${status.ble.name.lowercase().replace('_', ' ')}" +
                            (status.detail?.let { " ($it)" } ?: ""))
                        status.lastEvent?.let { Text("Last: $it") }
                    }
                }

                Button(onClick = { startPairing(onChanged) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (paired) "Re-pair (scan QR)" else "Pair (scan QR)")
                }

                if (missingPerms.isNotEmpty()) {
                    Button(
                        onClick = { permLauncher.launch(missingPerms.toTypedArray()) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Grant permissions (${missingPerms.size} missing)") }
                } else {
                    Text("Permissions: all granted")
                }

                ShizukuCard(status, onChanged)

                NotificationsCard(refreshKey, onChanged)

                if (paired && getSystemService(android.content.pm.ShortcutManager::class.java).isRequestPinShortcutSupported) {
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            if (!MacHandoffInbox.pinShortcut(this@MainActivity)) {
                                android.widget.Toast.makeText(this@MainActivity, R.string.mac_handoff_pin_unavailable,
                                    android.widget.Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) { Text(getString(R.string.mac_handoff_pin)) }
                }

                CallsCard(refreshKey, status)

                OutlinedButton(
                    onClick = { requestUnrestrictedBattery() },
                    enabled = !batteryOk,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (batteryOk) "Battery: unrestricted" else "Battery: set unrestricted") }

                if (status.serviceRunning) {
                    OutlinedButton(
                        onClick = { SyncService.stop(this@MainActivity); onChanged() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Stop sync service") }
                } else {
                    OutlinedButton(
                        onClick = { SyncService.start(this@MainActivity); onChanged() },
                        enabled = paired && SyncService.hasBlePermissions(this@MainActivity),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Start sync service") }
                }

                Text(
                    "Fold → Mac: automatic with Shizuku; otherwise add the \"Send clipboard\" Quick Settings " +
                        "tile, or share text to FoldSync.\n" +
                        "Mac → Fold: clips from the Mac are written to the clipboard automatically.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
