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
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.henry.kite.airplay.discovery.AirPlayReceiver
import com.henry.kite.airplay.discovery.ReceiverDiscovery
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.ui.theme.FoldSyncTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * FoldSync's AirPlay picker: what is casting now, then the AirPlay devices on this Wi-Fi.
 * Tapping a screen (Mac, Apple TV) opens a sheet with the ways to cast; tapping a speaker
 * starts audio right away. The system asks for capture consent after a choice.
 */
class AirPlayActivity : ComponentActivity() {
    private var receivers by mutableStateOf<List<AirPlayReceiver>>(emptyList())
    private var nearbyDenied by mutableStateOf(false)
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
        if (granted) {
            requestProjection()
        } else {
            Toast.makeText(this, "FoldSync needs the audio permission to send sound", Toast.LENGTH_LONG).show()
        }
    }

    private val nearbyPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        nearbyDenied = missingNearby().isNotEmpty()
        discovery.refresh()
    }

    private fun missingNearby() = listOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.BLUETOOTH_SCAN)
        .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        discovery = ReceiverDiscovery(applicationContext)
        lifecycleScope.launch { discovery.receivers().collect { receivers = it } }
        setContent { FoldSyncTheme { Screen() } }
        val missing = missingNearby()
        if (missing.isNotEmpty()) nearbyPermission.launch(missing.toTypedArray())
    }

    private fun choose(receiver: AirPlayReceiver, mode: String) {
        selected = receiver
        selectedMode = mode
        if (mode != AudioCastService.MODE_VIDEO &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            audioPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            requestProjection()
        }
    }

    private fun requestProjection() {
        if (selected == null) return
        projection.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }

    // --- Screen -----------------------------------------------------------------------------

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen() {
        val casting by CastStatus.receiver.collectAsState()
        val connecting by CastStatus.connecting.collectAsState()
        val mode by CastStatus.mode.collectAsState()
        val error by CastStatus.message.collectAsState()
        val challenge by CastStatus.challenge.collectAsState()
        var sheetFor by remember { mutableStateOf<AirPlayReceiver?>(null) }
        val busy = casting != null || connecting != null
        val visible = receivers.filter { it.playsAudioOnly || it.supportsMirroring }

        challenge?.let { CodeDialog(it) }

        sheetFor?.let { receiver ->
            ModesSheet(
                receiver = receiver,
                onDismiss = { sheetFor = null },
                onPick = { picked ->
                    sheetFor = null
                    choose(receiver, picked)
                },
            )
        }

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = { Text(getString(R.string.airplay_title)) },
                    navigationIcon = {
                        IconButton(onClick = { finish() }) {
                            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (busy) {
                    item(key = "now") {
                        NowCastingCard(
                            name = casting ?: connecting.orEmpty(),
                            connected = casting != null,
                            mode = mode,
                        )
                    }
                }
                error?.let { message ->
                    item(key = "error") { ErrorCard(message) }
                }
                if (nearbyDenied) {
                    item(key = "nearby") { NearbyCard() }
                }
                item(key = "header") {
                    Column(Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp)) {
                        Text(
                            "Devices on this Wi-Fi",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (busy) {
                            Text(
                                "Stop the current cast to switch devices.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (visible.isEmpty()) {
                    item(key = "searching") { SearchingCard() }
                } else {
                    items(visible, key = { "${it.address.hostAddress}:${it.port}" }) { receiver ->
                        ReceiverRow(
                            receiver = receiver,
                            active = receiver.name == casting || receiver.name == connecting,
                            enabled = !busy,
                            onClick = {
                                if (receiver.supportsMirroring) {
                                    sheetFor = receiver
                                } else {
                                    choose(receiver, AudioCastService.MODE_AUDIO)
                                }
                            },
                        )
                    }
                }
                item(key = "footer") {
                    Text(
                        "To show a YouTube video on a Mac or Apple TV, choose Mirror screen and audio here, " +
                            "then play it on the Fold. YouTube's own cast button only finds Google Cast devices.",
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    @Composable
    private fun NowCastingCard(name: String, connected: Boolean, mode: String?) {
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.elevatedCardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (connected) {
                        Icon(painterResource(R.drawable.ic_airplay), contentDescription = null)
                    } else {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (connected) "Casting to $name" else "Connecting to $name…",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(modeLabel(mode), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Button(
                    onClick = { AudioCastService.stop(this@AirPlayActivity) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (connected) "Stop casting" else "Cancel") }
            }
        }
    }

    @Composable
    private fun ErrorCard(message: String) {
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.elevatedCardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
        ) {
            Row(
                Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { CastStatus.message.value = null }) { Text("Dismiss") }
            }
        }
    }

    @Composable
    private fun NearbyCard() {
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Nearby devices permission is off", style = MaterialTheme.typography.titleMedium)
                Text(
                    "FoldSync needs it to find AirPlay devices on your Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = { nearbyPermission.launch(missingNearby().toTypedArray()) }) {
                    Text("Allow")
                }
            }
        }
    }

    @Composable
    private fun SearchingCard() {
        var slow by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            delay(8_000)
            slow = true
        }
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Looking for AirPlay devices…", style = MaterialTheme.typography.bodyLarge)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (slow) {
                    Text(
                        "Check that the Fold and the device are on the same Wi-Fi. On a Mac, turn on " +
                            "AirPlay Receiver in System Settings › General › AirDrop & Handoff.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    @Composable
    private fun ReceiverRow(receiver: AirPlayReceiver, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
        val kind = kindOf(receiver)
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            colors = if (active) {
                CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            } else {
                CardDefaults.elevatedCardColors()
            },
        ) {
            ListItem(
                modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                leadingContent = { IconBubble(kind.icon) },
                headlineContent = {
                    Text(receiver.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    Text(
                        if (active) "${kind.label} · in use" else "${kind.label} · ${kind.offer}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }

    @Composable
    private fun IconBubble(@DrawableRes icon: Int) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(22.dp))
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ModesSheet(receiver: AirPlayReceiver, onDismiss: () -> Unit, onPick: (String) -> Unit) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
                Text(
                    receiver.name,
                    modifier = Modifier.padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    kindOf(receiver).label,
                    modifier = Modifier.padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                ModeOption(
                    R.drawable.ic_airplay, "Mirror screen and audio",
                    "Everything on the Fold, with sound. Use this for videos.",
                ) { onPick(AudioCastService.MODE_AV) }
                ModeOption(
                    R.drawable.ic_volume_off, "Mirror screen only",
                    "The Fold's screen, while sound stays on the Fold.",
                ) { onPick(AudioCastService.MODE_VIDEO) }
                if (receiver.features.supportsAudio || receiver.hasAudioOnlyService) {
                    HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
                    ModeOption(
                        R.drawable.ic_music_note, "Audio only",
                        "Sound from apps on the Fold, with no picture.",
                    ) { onPick(AudioCastService.MODE_AUDIO) }
                }
            }
        }
    }

    @Composable
    private fun ModeOption(@DrawableRes icon: Int, title: String, detail: String, onClick: () -> Unit) {
        ListItem(
            modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { IconBubble(icon) },
            headlineContent = { Text(title) },
            supportingContent = { Text(detail) },
        )
    }

    @Composable
    private fun CodeDialog(challenge: CastStatus.Challenge) {
        var answer by remember(challenge) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { CastStatus.answer(null) },
            icon = { Icon(painterResource(R.drawable.ic_airplay), contentDescription = null) },
            title = { Text(if (challenge.password) "AirPlay password" else "AirPlay code") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (challenge.password) {
                            "Enter the AirPlay password for ${challenge.receiverName}."
                        } else {
                            "Enter the code shown on ${challenge.receiverName}."
                        },
                    )
                    OutlinedTextField(
                        value = answer,
                        onValueChange = { answer = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (challenge.password) KeyboardType.Password else KeyboardType.NumberPassword,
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

    // --- Labels -----------------------------------------------------------------------------

    private class Kind(@DrawableRes val icon: Int, val label: String, val offer: String)

    private fun kindOf(receiver: AirPlayReceiver): Kind {
        val model = receiver.model.orEmpty()
        val offer = if (receiver.supportsMirroring) "screen and audio" else "audio"
        return when {
            model.startsWith("Mac") -> Kind(R.drawable.ic_computer, "Mac", offer)
            model.startsWith("AppleTV") -> Kind(R.drawable.ic_tv, "Apple TV", offer)
            model.startsWith("AudioAccessory") -> Kind(R.drawable.ic_speaker, "HomePod", offer)
            model.startsWith("AirPort") -> Kind(R.drawable.ic_speaker, "AirPort Express", offer)
            receiver.supportsMirroring -> Kind(R.drawable.ic_tv, "Screen", offer)
            else -> Kind(R.drawable.ic_speaker, "Speaker", offer)
        }
    }

    private fun modeLabel(mode: String?) = when (mode) {
        AudioCastService.MODE_AV -> "Screen and audio"
        AudioCastService.MODE_VIDEO -> "Screen only, sound stays on the Fold"
        else -> "Audio only"
    }
}
