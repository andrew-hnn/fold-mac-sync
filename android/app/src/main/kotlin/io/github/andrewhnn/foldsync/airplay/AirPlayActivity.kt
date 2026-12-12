package io.github.andrewhnn.foldsync.airplay

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.henry.kite.airplay.discovery.AirPlayReceiver
import com.henry.kite.airplay.discovery.ReceiverDiscovery
import io.github.andrewhnn.foldsync.ui.theme.FoldSyncTheme
import kotlinx.coroutines.launch

/** FoldSync's AirPlay picker. The system asks for playback capture consent on selection. */
class AirPlayActivity : ComponentActivity() {
    private var receivers by mutableStateOf<List<AirPlayReceiver>>(emptyList())
    private var selected: AirPlayReceiver? = null
    private var selectedMode: String = AudioCastService.MODE_AUDIO
    private lateinit var discovery: ReceiverDiscovery

    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = selected ?: return@registerForActivityResult
        val data = result.data
        if (result.resultCode != Activity.RESULT_OK || data == null) return@registerForActivityResult
        val command = Intent(this, AudioCastService::class.java).apply {
            putExtra(AudioCastService.RECEIVER, ReceiverParcel.from(target))
            putExtra(AudioCastService.RESULT_CODE, result.resultCode)
            putExtra(AudioCastService.GRANT, data)
            putExtra(AudioCastService.MODE, selectedMode)
        }
        ContextCompat.startForegroundService(this, command)
    }

    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestProjection() else Toast.makeText(this, "Audio permission is required", Toast.LENGTH_LONG).show()
    }

    private val nearbyPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        discovery.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        discovery = ReceiverDiscovery(applicationContext)
        lifecycleScope.launch { discovery.receivers().collect { receivers = it } }
        setContent { FoldSyncTheme { Screen() } }
        val missing = listOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.BLUETOOTH_SCAN)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) nearbyPermission.launch(missing.toTypedArray())
    }

    private fun choose(receiver: AirPlayReceiver, mode: String) {
        selected = receiver
        selectedMode = mode
        if (mode != AudioCastService.MODE_VIDEO &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            audioPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else requestProjection()
    }

    private fun requestProjection() {
        if (selected == null) return
        projection.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }

    @Composable
    private fun Screen() {
        val casting by CastStatus.receiver.collectAsState()
        val error by CastStatus.message.collectAsState()
        val challenge by CastStatus.challenge.collectAsState()
        var answer by remember(challenge) { mutableStateOf("") }
        if (challenge != null) {
            AlertDialog(
                onDismissRequest = { CastStatus.answer(null) },
                title = { Text(if (challenge!!.password) "AirPlay password" else "AirPlay code") },
                text = {
                    Column {
                        Text("Enter the code shown by ${challenge!!.receiverName}.")
                        OutlinedTextField(
                            value = answer,
                            onValueChange = { answer = it },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (challenge!!.password) KeyboardType.Password else KeyboardType.NumberPassword,
                            ),
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { CastStatus.answer(answer.trim()) }, enabled = answer.isNotBlank()) {
                        Text("Connect")
                    }
                },
                dismissButton = { TextButton(onClick = { CastStatus.answer(null) }) { Text("Cancel") } },
            )
        }
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("AirPlay", style = MaterialTheme.typography.headlineSmall)
            Text("Choose a receiver for screen mirroring or app audio.")
            if (casting != null) Text("Casting to $casting")
            if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error)
            Button(onClick = { AudioCastService.stop(this@AirPlayActivity) }) { Text("Stop casting") }
            Spacer(Modifier.height(4.dp))
            if (receivers.isEmpty()) Text("Searching your Wi-Fi network…")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(receivers, key = { "${it.address.hostAddress}:${it.port}" }) { receiver ->
                    if (receiver.playsAudioOnly || receiver.supportsMirroring) {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(receiver.name, style = MaterialTheme.typography.titleMedium)
                                Text(receiver.model ?: "AirPlay receiver")
                                if (receiver.supportsMirroring) {
                                    Button(onClick = { choose(receiver, AudioCastService.MODE_AV) }) {
                                        Text("Mirror screen and audio")
                                    }
                                }
                                if (receiver.supportsMirroring) {
                                    OutlinedButton(onClick = { choose(receiver, AudioCastService.MODE_VIDEO) }) {
                                        Text("Mirror screen (silent)")
                                    }
                                }
                                if (receiver.playsAudioOnly || receiver.features.supportsAudio) {
                                    OutlinedButton(onClick = { choose(receiver, AudioCastService.MODE_AUDIO) }) {
                                        Text("Share app audio")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

}
