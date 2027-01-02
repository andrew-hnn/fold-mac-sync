package io.github.andrewhnn.foldsync.ui

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import io.github.andrewhnn.foldsync.handoff.MacHandoffInbox
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.assistant.MacActions
import io.github.andrewhnn.foldsync.assistant.MacDisplayTileService
import io.github.andrewhnn.foldsync.airplay.AirPlayActivity
import io.github.andrewhnn.foldsync.airplay.AirPlayTileService
import io.github.andrewhnn.foldsync.airplay.AudioCastService
import io.github.andrewhnn.foldsync.airplay.CastStatus
import io.github.andrewhnn.foldsync.call.CallMirror
import io.github.andrewhnn.foldsync.data.PairingStore
import io.github.andrewhnn.foldsync.notif.NotifListener
import io.github.andrewhnn.foldsync.notif.NotifPrefs
import io.github.andrewhnn.foldsync.pods.PodsService
import io.github.andrewhnn.foldsync.protocol.PairingUri
import io.github.andrewhnn.foldsync.screen.ControlCursor
import io.github.andrewhnn.foldsync.service.SyncService
import io.github.andrewhnn.foldsync.service.SyncState
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import io.github.andrewhnn.foldsync.ui.theme.FoldSyncTheme
import io.github.andrewhnn.foldsync.ui.theme.StatusIdle
import io.github.andrewhnn.foldsync.ui.theme.StatusOk
import io.github.andrewhnn.foldsync.ui.theme.StatusWarn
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
            FoldSyncTheme {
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
        PodsService.startIfConnected(this)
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

    // --- Small shared UI pieces -------------------------------------------------------------

    /** A filled status dot used to make connection / permission state scannable at a glance. */
    @Composable
    private fun StatusDot(color: Color) {
        Box(
            Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color),
        )
    }

    /** Section header text used at the top of each card. */
    @Composable
    private fun CardTitle(text: String) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }

    /** A labelled row with a leading status dot: "<label> — <value>". */
    @Composable
    private fun StatusLine(label: String, value: String, dot: Color) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(dot)
            Spacer(Modifier.width(10.dp))
            Text(
                "$label  ",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(value, style = MaterialTheme.typography.bodyMedium)
        }
    }

    /** AirPlay entry: what is casting now, plus the picker and the Quick Settings tile. */
    @Composable
    private fun AirPlayCard() {
        val casting by CastStatus.receiver.collectAsState()
        val connecting by CastStatus.connecting.collectAsState()
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CardTitle("AirPlay")
                when {
                    casting != null -> StatusLine("Casting", casting!!, StatusOk)
                    connecting != null -> StatusLine("Connecting", connecting!!, StatusWarn)
                    else -> Text(
                        "Mirror the Fold's screen or send its audio to a Mac, Apple TV or HomePod.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { startActivity(Intent(this@MainActivity, AirPlayActivity::class.java)) },
                        modifier = Modifier.weight(1f),
                    ) { Text(if (casting != null || connecting != null) "Manage" else "Choose device") }
                    if (casting != null || connecting != null) {
                        OutlinedButton(
                            onClick = { AudioCastService.stop(this@MainActivity) },
                            modifier = Modifier.weight(1f),
                        ) { Text("Stop") }
                    } else if (Build.VERSION.SDK_INT >= 33) {
                        OutlinedButton(
                            onClick = { addAirPlayTile() },
                            modifier = Modifier.weight(1f),
                        ) { Text("Add quick tile") }
                    }
                }
            }
        }
    }

    /** Shortcuts, the Mac display tile and the automation intents (assistant/MacActionActivity). */
    @Composable
    private fun AutomationCard() {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CardTitle("Shortcuts and automation")
                Text(
                    "Long-press the Bridge icon for Mac display, Mirror on Mac, Stop sharing and Clipboard to Mac. " +
                        "Tasker or Modes and Routines can start the activity " +
                        "io.github.andrewhnn.foldsync/.assistant.AutomationAction with the action " +
                        "io.github.andrewhnn.foldsync.action.USE_AS_MAC_DISPLAY, MIRROR_ON_MAC, STOP_SCREEN_SHARING, " +
                        "SEND_CLIPBOARD_TO_MAC or SEND_TEXT_TO_MAC (text in android.intent.extra.TEXT), " +
                        "and the extra \"key\" set to your automation key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            val clip = android.content.ClipData.newPlainText("Bridge automation key",
                                MacActions.automationKey(this@MainActivity))
                            getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Copy key") }
                    if (Build.VERSION.SDK_INT >= 33) {
                        OutlinedButton(
                            onClick = { addMacDisplayTile() },
                            modifier = Modifier.weight(1f),
                        ) { Text("Add Mac display tile") }
                    }
                }
            }
        }
    }

    @androidx.annotation.RequiresApi(33)
    private fun addMacDisplayTile() {
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, MacDisplayTileService::class.java),
            getString(R.string.mac_display_tile_label),
            Icon.createWithResource(this, R.drawable.ic_computer),
            mainExecutor,
        ) { }
    }

    @androidx.annotation.RequiresApi(33)
    private fun addAirPlayTile() {
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, AirPlayTileService::class.java),
            getString(R.string.airplay_tile_label),
            Icon.createWithResource(this, R.drawable.ic_airplay),
            mainExecutor,
        ) { result ->
            // Negative results are errors; "already added" is a positive result and needs no toast.
            if (result < 0) {
                Toast.makeText(
                    this,
                    "Add Bridge AirPlay from the Quick Settings edit screen",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    @Composable
    private fun ShizukuCard(status: SyncState.Status, onChanged: () -> Unit) {
        val availability = ShizukuClipboard.availability(this)
        val enabled = ShizukuClipboard.isEnabled(this)
        val canToggle = availability == ShizukuClipboard.Availability.READY ||
            availability == ShizukuClipboard.Availability.OFF
        val active = availability == ShizukuClipboard.Availability.READY &&
            status.shizuku == ShizukuClipboard.Status.ACTIVE
        val needsAttention = availability == ShizukuClipboard.Availability.NEEDS_PERMISSION ||
            availability == ShizukuClipboard.Availability.NOT_INSTALLED ||
            availability == ShizukuClipboard.Availability.NOT_RUNNING ||
            availability == ShizukuClipboard.Availability.UNSUPPORTED ||
            (availability == ShizukuClipboard.Availability.READY && status.shizuku == ShizukuClipboard.Status.ERROR)
        val dot = when {
            active -> StatusOk
            needsAttention -> StatusWarn
            else -> StatusIdle
        }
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
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        CardTitle("Automatic clipboard (Shizuku)")
                        Spacer(Modifier.size(2.dp))
                        StatusLine("Status", state, dot)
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
                    ShizukuClipboard.Availability.NEEDS_PERMISSION -> FilledTonalButton(
                        onClick = { requestShizukuPermission() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Grant Shizuku permission") }
                    ShizukuClipboard.Availability.NOT_INSTALLED, ShizukuClipboard.Availability.NOT_RUNNING -> Text(
                        "Install Shizuku and start it (wireless debugging or adb), then come back. " +
                            "Until then use the tile or share sheet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> Text(
                        "Sends every text you copy to the Mac. Passwords marked sensitive are skipped.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (status.shizuku == ShizukuClipboard.Status.ACTIVE) {
                    status.shizukuDetail?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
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
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CardTitle("Notifications")
                StatusLine(
                    "Listener access",
                    if (granted) "granted" else "not granted",
                    if (granted) StatusOk else StatusWarn,
                )
                if (!granted) {
                    // Sideloaded apps hit "restricted settings"; adb works instead:
                    // adb shell cmd notification allow_listener io.github.andrewhnn.foldsync/io.github.andrewhnn.foldsync.notif.NotifListener
                    FilledTonalButton(
                        onClick = { openListenerSettings() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Open notification access settings") }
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    HorizontalDivider()
                    Text(
                        "Mirror to Mac",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    apps.forEach { (pkg, label) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    pkg,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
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
        val allGranted = p.phoneState && p.callLog && p.answer && p.contacts
        val state = when {
            !p.phoneState -> "Inactive (READ_PHONE_STATE not granted)"
            !status.serviceRunning -> "Ready (starts with the sync service)"
            CallMirror.active -> "Active"
            else -> "Starting…"
        }
        val dot = when {
            CallMirror.active -> StatusOk
            !p.phoneState -> StatusWarn
            else -> StatusIdle
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CardTitle("Calls")
                StatusLine("Status", state, dot)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PermRow("Phone state", p.phoneState)
                    PermRow("Number (call log)", p.callLog)
                    PermRow("Answer / hang up", p.answer)
                    PermRow("Contact names", p.contacts)
                }
                if (!allGranted) {
                    Text(
                        "Grant over adb: adb shell pm grant $packageName android.permission.READ_PHONE_STATE " +
                            "(and READ_CALL_LOG, ANSWER_PHONE_CALLS, READ_CONTACTS), then reopen Bridge.",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    /** A single "<permission> — granted / not granted" row with a leading dot. */
    @Composable
    private fun PermRow(label: String, granted: Boolean) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(if (granted) StatusOk else StatusIdle)
            Spacer(Modifier.width(10.dp))
            Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Text(
                if (granted) "granted" else "not granted",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    @Composable
    private fun CursorStyleCard() {
        var current by remember { mutableStateOf(ControlCursor.style(this)) }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(getString(R.string.uc_cursor_title), style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((style, label) in listOf(
                        ControlCursor.Style.ARROW to R.string.uc_cursor_arrow,
                        ControlCursor.Style.DOT to R.string.uc_cursor_dot,
                        ControlCursor.Style.RING to R.string.uc_cursor_ring,
                    )) {
                        FilterChip(
                            selected = current == style,
                            onClick = {
                                current = style
                                ControlCursor.setStyle(this@MainActivity, style)
                            },
                            label = { Text(getString(label)) },
                        )
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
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
            PodsService.startIfConnected(this)
        }

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = { CenterAlignedTopAppBar(title = { Text(getString(R.string.app_name)) }) },
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // --- Connection hero ---
                val connected = status.serviceRunning && paired
                val heroDot = when {
                    connected -> StatusOk
                    paired -> StatusWarn
                    else -> StatusIdle
                }
                val heroHeadline = when {
                    connected -> "Connected"
                    paired -> "Paired · service stopped"
                    else -> "Not paired"
                }
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = if (connected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                    ),
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(heroDot)
                            Spacer(Modifier.width(10.dp))
                            Text(heroHeadline, style = MaterialTheme.typography.titleLarge)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                if (paired) "Paired with ${macName.ifBlank { "Mac" }}" else "Scan the Mac's QR to pair",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                "Service: ${if (status.serviceRunning) "running" else "stopped"}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                "BLE: ${status.ble.name.lowercase().replace('_', ' ')}" +
                                    (status.detail?.let { " ($it)" } ?: ""),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            status.lastEvent?.let {
                                Text(
                                    "Last: $it",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                Button(onClick = { startPairing(onChanged) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (paired) "Re-pair (scan QR)" else "Pair (scan QR)")
                }

                AirPlayCard()

                if (PodsService.hasAirPods(this@MainActivity)) PodsCard()

                if (missingPerms.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = { permLauncher.launch(missingPerms.toTypedArray()) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Grant permissions (${missingPerms.size} missing)") }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    ) {
                        StatusDot(StatusOk)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Permissions — all granted",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                ShizukuCard(status, onChanged)

                if (paired) CursorStyleCard()

                NotificationsCard(refreshKey, onChanged)

                if (paired) AutomationCard()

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
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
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
                        "tile, or share text to Bridge.\n" +
                        "Mac → Fold: clips from the Mac are written to the clipboard automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.size(8.dp))
            }
        }
    }
}
