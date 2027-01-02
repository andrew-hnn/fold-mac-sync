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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
 * FoldSync's AirPlay picker, shown as a sheet over whatever is on screen (the Quick Settings
 * tile, the notification and the main screen all open it). It shows what is casting now and
 * the AirPlay devices on this Wi-Fi. Tapping a screen (Mac, Apple TV) unfolds the ways to cast
 * under it; tapping a speaker starts audio right away. The system asks for capture consent
 * after a choice.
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
            Toast.makeText(this, "Bridge needs the audio permission to send sound", Toast.LENGTH_LONG).show()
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
        setContent { FoldSyncTheme { Sheet() } }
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

    // --- Sheet ------------------------------------------------------------------------------

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Sheet() {
        val casting by CastStatus.receiver.collectAsState()
        val connecting by CastStatus.connecting.collectAsState()
        val mode by CastStatus.mode.collectAsState()
        val slider by CastStatus.slider.collectAsState()
        val error by CastStatus.message.collectAsState()
        val challenge by CastStatus.challenge.collectAsState()
        var expanded by remember { mutableStateOf<String?>(null) }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val scope = rememberCoroutineScope()
        val busy = casting != null || connecting != null
        val visible = receivers.filter { it.playsAudioOnly || it.supportsMirroring }
        val close: () -> Unit = {
            scope.launch { sheetState.hide() }.invokeOnCompletion { finish() }
        }

        challenge?.let { CodeDialog(it) }

        ModalBottomSheet(
            onDismissRequest = { finish() },
            sheetState = sheetState,
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                item(key = "title") { Header(casting, connecting, mode, onDone = close) }
                if (busy) {
                    item(key = "now") {
                        NowCasting(
                            name = casting ?: connecting.orEmpty(),
                            connected = casting != null,
                            mode = mode,
                        )
                    }
                }
                slider?.let { current -> item(key = "volume") { VolumeRow(current) } }
                error?.let { message -> item(key = "error") { ErrorNote(message) } }
                if (nearbyDenied) item(key = "nearby") { NearbyNote() }
                item(key = "section") {
                    SectionLabel(if (busy) "Stop the current cast to switch devices" else "Devices on this Wi-Fi")
                }
                if (visible.isEmpty()) {
                    item(key = "searching") { Searching() }
                } else {
                    items(visible, key = { "${it.address.hostAddress}:${it.port}" }) { receiver ->
                        val id = "${receiver.address.hostAddress}:${receiver.port}"
                        DeviceRow(
                            receiver = receiver,
                            active = receiver.name == casting || receiver.name == connecting,
                            enabled = !busy,
                            open = expanded == id,
                            onClick = {
                                if (receiver.supportsMirroring) {
                                    expanded = if (expanded == id) null else id
                                } else {
                                    choose(receiver, AudioCastService.MODE_AUDIO)
                                }
                            },
                            onPick = { picked ->
                                expanded = null
                                choose(receiver, picked)
                            },
                        )
                    }
                }
                item(key = "hint") {
                    Text(
                        "For YouTube on a Mac or Apple TV, pick Screen and audio. YouTube's own cast " +
                            "button only finds Google Cast devices.",
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    @Composable
    private fun Header(casting: String?, connecting: String?, mode: String?, onDone: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_airplay),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(getString(R.string.airplay_title), style = MaterialTheme.typography.titleLarge)
                Text(
                    when {
                        casting != null -> "${modeLabel(mode)} to $casting"
                        connecting != null -> "Connecting to $connecting…"
                        else -> "Choose where to play"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onDone) { Text("Done") }
        }
    }

    @Composable
    private fun NowCasting(name: String, connected: Boolean, mode: String?) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Row(
                Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    if (connected) {
                        Icon(painterResource(R.drawable.ic_airplay), contentDescription = null)
                    } else {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (connected) modeLabel(mode) else "Connecting…",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                FilledTonalButton(onClick = { AudioCastService.stop(this@AirPlayActivity) }) {
                    Text(if (connected) "Stop" else "Cancel")
                }
            }
        }
    }

    /** The receiver's volume; the phone's own media volume stays separate. */
    @Composable
    private fun VolumeRow(slider: ReceiverSlider) {
        val level by slider.level.collectAsState()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(if (level == 0) R.drawable.ic_volume_off else R.drawable.ic_speaker),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(16.dp))
            Slider(
                value = level.toFloat(),
                onValueChange = { slider.set(Math.round(it)) },
                valueRange = 0f..ReceiverSlider.STEPS.toFloat(),
                modifier = Modifier.weight(1f).semantics { contentDescription = "AirPlay volume" },
            )
        }
    }

    @Composable
    private fun ErrorNote(message: String) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ) {
            Row(
                Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { CastStatus.message.value = null }) { Text("Dismiss") }
            }
        }
    }

    @Composable
    private fun NearbyNote() {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text("Nearby devices permission is off") },
            supportingContent = { Text("Bridge needs it to find AirPlay devices on your Wi-Fi.") },
            trailingContent = {
                FilledTonalButton(onClick = { nearbyPermission.launch(missingNearby().toTypedArray()) }) {
                    Text("Allow")
                }
            },
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }

    @Composable
    private fun SectionLabel(text: String) {
        Text(
            text,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }

    @Composable
    private fun Searching() {
        var slow by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            delay(8_000)
            slow = true
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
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

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun DeviceRow(
        receiver: AirPlayReceiver,
        active: Boolean,
        enabled: Boolean,
        open: Boolean,
        onClick: () -> Unit,
        onPick: (String) -> Unit,
    ) {
        val kind = kindOf(receiver)
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp)
                .clip(MaterialTheme.shapes.large)
                .background(
                    if (open || active) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent,
                ),
        ) {
            ListItem(
                modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                leadingContent = { IconBubble(kind.icon, highlighted = active) },
                headlineContent = { Text(receiver.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = {
                    Text(if (active) "${kind.label} · playing" else kind.label, maxLines = 1)
                },
                trailingContent = when {
                    active -> {
                        { Icon(painterResource(R.drawable.ic_check), contentDescription = "In use") }
                    }
                    receiver.supportsMirroring -> {
                        {
                            Icon(
                                painterResource(R.drawable.ic_expand_more),
                                contentDescription = if (open) "Hide options" else "Show options",
                                modifier = Modifier.rotate(if (open) 180f else 0f),
                            )
                        }
                    }
                    else -> null
                },
            )
            AnimatedVisibility(visible = open && enabled) {
                FlowRow(
                    modifier = Modifier.padding(start = 72.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ModeChip(R.drawable.ic_airplay, "Screen and audio", primary = true) {
                        onPick(AudioCastService.MODE_AV)
                    }
                    ModeChip(R.drawable.ic_volume_off, "Screen only") { onPick(AudioCastService.MODE_VIDEO) }
                    if (receiver.features.supportsAudio || receiver.hasAudioOnlyService) {
                        ModeChip(R.drawable.ic_music_note, "Audio only") { onPick(AudioCastService.MODE_AUDIO) }
                    }
                }
            }
        }
    }

    @Composable
    private fun ModeChip(@DrawableRes icon: Int, label: String, primary: Boolean = false, onClick: () -> Unit) {
        val content: @Composable () -> Unit = {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label)
        }
        if (primary) {
            Button(onClick = onClick) { content() }
        } else {
            OutlinedButton(onClick = onClick) { content() }
        }
    }

    @Composable
    private fun IconBubble(@DrawableRes icon: Int, highlighted: Boolean = false) {
        Surface(
            shape = CircleShape,
            color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
            contentColor = if (highlighted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(22.dp))
            }
        }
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
