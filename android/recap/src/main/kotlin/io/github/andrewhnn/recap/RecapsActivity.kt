package io.github.andrewhnn.recap

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.recap.ui.RecapTheme
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** Recap list -> recap detail (summary and player); settings are behind the gear. */
class RecapsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Background.ensure(this)
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) Player.stop()
        })
        setContent {
            RecapTheme {
                val tick by RecapProcessor.changes.collectAsState()
                var recaps by remember { mutableStateOf(RecapStore.all(this)) }
                LaunchedEffect(tick) { recaps = RecapStore.all(this@RecapsActivity) }
                var openId by remember { mutableStateOf<String?>(null) }
                var settings by remember { mutableStateOf(false) }
                val current = recaps.firstOrNull { it.id == openId }
                BackHandler(settings || current != null) {
                    if (settings) settings = false else { Player.stop(); openId = null }
                }
                when {
                    settings -> SettingsScreen(onBack = { settings = false })
                    current != null -> DetailScreen(current, onBack = { Player.stop(); openId = null },
                        onDeleted = { Player.stop(); openId = null; recaps = RecapStore.all(this) })
                    else -> ListScreen(recaps, onOpen = { openId = it.id }, onSettings = { settings = true })
                }
            }
        }
    }
}

private fun whenText(r: Recap) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.endedAt))
private fun titleOf(r: Recap) = WatchSync.title(r).ifBlank { if (r.error != null) "Recap needs attention" else "Recap" }
private fun clock(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

private fun previewOf(r: Recap) = if (r.pending) (r.error ?: "Waiting for the phone to charge") else
    WatchSync.body(r).ifBlank { r.error.orEmpty() }.replace('\n', ' ')

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListScreen(recaps: List<Recap>, onOpen: (Recap) -> Unit, onSettings: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val waiting = recaps.count { it.pending }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Recaps") }, actions = {
            IconButton(onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
        })
    }) { pad ->
        if (recaps.isEmpty()) {
            Text("Start a recap on your watch. Summaries show up here when you stop it, and sync back to the watch.",
                Modifier.padding(pad).padding(24.dp), style = MaterialTheme.typography.bodyLarge)
        } else LazyColumn(Modifier.fillMaxSize().padding(pad), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (waiting > 0) item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("$waiting waiting for the phone to charge", style = MaterialTheme.typography.bodyMedium)
                    TextButton({ RecapProcessor.summariseNow(ctx) }) { Text("Summarise now") }
                }
            }
            items(recaps, key = { it.id }) { r ->
                Column(Modifier.fillMaxWidth().clickable { onOpen(r) }.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Text(titleOf(r), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val preview = previewOf(r)
                    if (preview.isNotBlank()) Text(preview, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${whenText(r)} · ${r.minutes} min", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailScreen(r: Recap, onBack: () -> Unit, onDeleted: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val chunks = remember(r.id, r.endedAt) { RecapStore.audio(ctx, r.id) }
    LaunchedEffect(r.id, r.endedAt) { if (chunks.isNotEmpty()) Player.load(r.id, chunks) }
    val st by Player.state.collectAsState()
    Scaffold(topBar = {
        TopAppBar(title = {}, navigationIcon = {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        }, actions = {
            if (chunks.isNotEmpty() && !r.pending) IconButton({ RecapProcessor.redo(ctx, r.id) }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Redo summary")
            }
            IconButton({ RecapStore.delete(ctx, r.id); onDeleted() }) { Icon(Icons.Filled.Delete, contentDescription = "Delete") }
        })
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text(titleOf(r), style = MaterialTheme.typography.headlineSmall)
                Text("${whenText(r)} · ${r.minutes} min", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (chunks.isNotEmpty()) item {
                val mine = st.id == r.id
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Slider(value = if (mine && st.durMs > 0) st.posMs.toFloat() / st.durMs else 0f,
                            onValueChange = { if (mine) Player.seekTo((it * st.durMs).toLong()) })
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(clock(if (mine) st.posMs else 0), style = MaterialTheme.typography.labelSmall)
                            Text(clock(if (mine) st.durMs else 0), style = MaterialTheme.typography.labelSmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton({ Player.seekTo(st.posMs - 15_000) }) { Text("-15 s") }
                            Button({ Player.toggle() }) { Text(if (mine && st.playing) "Pause" else "Play") }
                            TextButton({ Player.seekTo(st.posMs + 15_000) }) { Text("+15 s") }
                        }
                    }
                }
            }
            if (r.pending) item {
                Text("The audio is saved. It is summarised when the phone is charging and idle.", style = MaterialTheme.typography.bodyLarge)
                Button({ RecapProcessor.summariseNow(ctx, listOf(r.id)) }) { Text("Summarise now") }
            }
            val body = WatchSync.body(r)
            if (body.isNotBlank()) item { Text(body, style = MaterialTheme.typography.bodyLarge) }
            r.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            item { androidx.compose.foundation.layout.Spacer(Modifier.padding(24.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = RecapProcessor.prefs(ctx)
    var schedule by remember { mutableStateOf(prefs.getString("schedule", "").orEmpty()) }
    var probe by remember { mutableStateOf(prefs.getInt("probeSec", 10).toString()) }
    var gap by remember { mutableStateOf((prefs.getInt("gapSec", 180) / 60).toString()) }
    // The schedule syncs to the watch by itself shortly after it changes.
    LaunchedEffect(schedule, probe, gap) {
        delay(800)
        val probeSec = (probe.toIntOrNull() ?: 10).coerceIn(3, 60)
        val gapSec = ((gap.toIntOrNull() ?: 3) * 60).coerceIn(60, 1800)
        val changed = schedule.trim() != prefs.getString("schedule", "").orEmpty() ||
            probeSec != prefs.getInt("probeSec", 10) || gapSec != prefs.getInt("gapSec", 180)
        if (changed) {
            prefs.edit().putString("schedule", schedule.trim()).putInt("probeSec", probeSec).putInt("gapSec", gapSec).apply()
            WatchSync.pushSchedule(ctx, schedule.trim(), probeSec, gapSec)
        }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") }, navigationIcon = {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        })
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                OutlinedTextField(schedule, { schedule = it },
                    label = { Text("Schedule (e.g. Mon-Fri 09:00-10:00; Sat 20:00-21:30)") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(probe, { probe = it.filter(Char::isDigit) }, label = { Text("Listen (s)") },
                        singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(gap, { gap = it.filter(Char::isDigit) }, label = { Text("Every (min)") },
                        singleLine = true, modifier = Modifier.weight(1f))
                }
                Text("In a window the watch listens briefly at each check and keeps recording only while people talk. Changes sync to the watch automatically.",
                    style = MaterialTheme.typography.bodySmall)
            }
            item { ModesSection() }
            item {
                var model by remember { mutableStateOf("Checking Agent's model…") }
                LaunchedEffect(Unit) {
                    model = try {
                        val c = ModelClient.connect(ctx)
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { c.status() }.also { c.close() }
                    } catch (e: Exception) { e.message ?: e.toString() }
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Summaries", style = MaterialTheme.typography.titleSmall)
                        Text("Recaps are written from the audio by Gemma in the Agent app, while the phone is charging and idle, or when you tap Summarise now.",
                            style = MaterialTheme.typography.bodySmall)
                        Text(model, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item { TextButton({ WatchSync.pushAll(ctx) }) { Text("Resend all recaps to the watch") } }
        }
    }
}
