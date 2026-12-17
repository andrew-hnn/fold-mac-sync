package io.github.andrewhnn.recap

import android.Manifest
import android.os.Bundle
import android.util.Log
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.recap.ui.RecapTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Recap list -> recap detail (summary, player, transcript); settings are behind the gear. */
class RecapsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The on-device recogniser checks the caller's RECORD_AUDIO even when audio comes from a file.
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListScreen(recaps: List<Recap>, onOpen: (Recap) -> Unit, onSettings: () -> Unit) {
    Scaffold(topBar = {
        TopAppBar(title = { Text("Recaps") }, actions = {
            IconButton(onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
        })
    }) { pad ->
        if (recaps.isEmpty()) {
            Text("Start a recap on your watch. Summaries show up here when you stop it, and sync back to the watch.",
                Modifier.padding(pad).padding(24.dp), style = MaterialTheme.typography.bodyLarge)
        } else LazyColumn(Modifier.fillMaxSize().padding(pad), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(recaps, key = { it.id }) { r ->
                Column(Modifier.fillMaxWidth().clickable { onOpen(r) }.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Text(titleOf(r), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val preview = WatchSync.body(r).ifBlank { r.error.orEmpty() }.replace('\n', ' ')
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
    var transcriptOpen by remember { mutableStateOf(false) }
    Scaffold(topBar = {
        TopAppBar(title = {}, navigationIcon = {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        }, actions = {
            if (chunks.isNotEmpty()) IconButton({ RecapProcessor.process(ctx, r.id, chunks.size) }) {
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
            val body = WatchSync.body(r)
            if (body.isNotBlank()) item { Text(body, style = MaterialTheme.typography.bodyLarge) }
            r.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            item {
                TextButton({ transcriptOpen = !transcriptOpen }) { Text(if (transcriptOpen) "Hide transcript" else "Show transcript") }
                if (transcriptOpen) Text(r.transcript.ifBlank { "No transcript." }, style = MaterialTheme.typography.bodyMedium)
            }
            item { androidx.compose.foundation.layout.Spacer(Modifier.padding(24.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = RecapProcessor.prefs(ctx)
    var key by remember { mutableStateOf(prefs.getString("anthropic_key", "").orEmpty()) }
    var lang by remember { mutableStateOf(prefs.getString("language", "").orEmpty()) }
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
                OutlinedTextField(lang, { lang = it; prefs.edit().putString("language", it.trim().ifEmpty { null }).apply() },
                    label = { Text("Transcription language (blank = phone's, e.g. en-US, vi-VN)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
            }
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
                OutlinedTextField(key, { key = it; prefs.edit().putString("anthropic_key", it.trim()).apply() },
                    label = { Text("Claude API key (fallback summaries)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            }
            item {
                var ai by remember { mutableStateOf("Checking on-device AI…") }
                val scope = rememberCoroutineScope()
                LaunchedEffect(lang) {
                    ai = OnDevice.status(lang.ifBlank { Locale.getDefault().toLanguageTag() })
                    Log.i("RecapOnDevice", ai.replace('\n', ';'))
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("On-device AI", style = MaterialTheme.typography.titleSmall)
                        Text(ai, style = MaterialTheme.typography.bodySmall)
                        var g by remember { mutableStateOf(Gemma.also { it.finishDownload(ctx) }.status(ctx)) }
                        LaunchedEffect(Unit) { while (true) { delay(3000); Gemma.finishDownload(ctx); g = Gemma.status(ctx) } }
                        Text(g, style = MaterialTheme.typography.bodySmall)
                        if (!Gemma.available(ctx) && !g.contains("downloading"))
                            TextButton({ Gemma.download(ctx); g = Gemma.status(ctx) }) { Text("Download Gemma 4 (2.6 GB, listens to audio on the phone)") }
                        TextButton({
                            scope.launch {
                                val l = lang.ifBlank { Locale.getDefault().toLanguageTag() }
                                ai = "Downloading…"
                                val log = OnDevice.download(l)
                                Log.i("RecapOnDevice", log.replace('\n', ';'))
                                ai = OnDevice.status(l) + "\n" + log.lineSequence().lastOrNull { it.isNotBlank() }.orEmpty()
                            }
                        }) { Text("Download ML Kit models") }
                    }
                }
            }
            item { TextButton({ WatchSync.pushAll(ctx) }) { Text("Resend all recaps to the watch") } }
        }
    }
}
