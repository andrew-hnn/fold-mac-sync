package io.github.andrewhnn.foldsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.foldsync.pods.NoiseMode
import io.github.andrewhnn.foldsync.pods.PodsPrefs
import io.github.andrewhnn.foldsync.pods.PodsService
import io.github.andrewhnn.foldsync.pods.PodsState

/** AirPods Max: noise control and the two automatic parts. Shown when AirPods are paired with the phone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PodsCard() {
    val context = LocalContext.current
    val prefs = remember { PodsPrefs(context) }
    val status by PodsState.status.collectAsState()
    var enabled by remember { mutableStateOf(prefs.enabled) }
    val earPauseChange by PodsPrefs.earPauseChanges.collectAsState()
    val earPause = earPauseChange ?: prefs.earPause
    var soundToPhone by remember { mutableStateOf(prefs.soundToPhone) }
    var widget by remember { mutableStateOf(prefs.widget) }
    var page by remember { mutableStateOf(prefs.settingsPage) }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SwitchRow(status.name ?: "AirPods", enabled, MaterialTheme.typography.titleMedium) {
                enabled = it
                prefs.enabled = it
                PodsService.settingsChanged(context)
            }
            if (!enabled) return@Column
            val battery = status.battery?.let { "$it%" + if (status.charging) ", charging" else "" }
            val worn = status.worn?.let { if (it) "on your head" else "off your head" }
            Text(
                listOfNotNull(PodsService.describe(status), battery, worn).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (status.link == PodsState.Link.READY) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (mode in NoiseMode.entries) {
                        FilterChip(
                            selected = (status.asked ?: status.mode) == mode,
                            onClick = { PodsService.setMode(context, mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }
            }
            SwitchRow("Pause when you take them off", earPause) {
                prefs.earPause = it
            }
            SwitchRow("Sound on the phone while they're off your head", soundToPhone) {
                soundToPhone = it
                prefs.soundToPhone = it
                PodsService.soundChanged(context)
            }
            SwitchRow("Battery in the phone's widget", widget) {
                widget = it
                prefs.widget = it
                PodsService.settingsChanged(context)
            }
            SwitchRow("Controls in Android's Bluetooth settings", page) {
                page = it
                prefs.settingsPage = it
                PodsService.settingsChanged(context)
            }
            val problem = status.widgetProblem
            if ((widget || page || soundToPhone) && problem != null) {
                Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SwitchRow(
    text: String,
    checked: Boolean,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
    onChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = style, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
