package io.github.andrewhnn.foldsync.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.data.PairingStore
import io.github.andrewhnn.foldsync.protocol.PairingUri
import io.github.andrewhnn.foldsync.service.SyncService
import io.github.andrewhnn.foldsync.service.SyncState

class MainActivity : ComponentActivity() {
    /** Bumped on resume and after actions so non-observable state (permissions, battery) is re-read. */
    private val refresh = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val ctx = LocalContext.current
            val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
            MaterialTheme(colorScheme = scheme) {
                SettingsScreen(refresh.intValue, onChanged = { refresh.intValue++ })
            }
        }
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
                    "Fold → Mac: add the \"Send clipboard\" Quick Settings tile, or share text to FoldSync.\n" +
                        "Mac → Fold: clips from the Mac are written to the clipboard automatically.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
