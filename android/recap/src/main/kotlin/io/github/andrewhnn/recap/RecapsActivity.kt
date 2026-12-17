package io.github.andrewhnn.recap

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import io.github.andrewhnn.recap.ui.RecapTheme
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import android.util.Log
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

/** Lists recaps from the watch, newest first, and holds the Claude API key and transcription language. */
class RecapsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The on-device recogniser checks the caller's RECORD_AUDIO even when audio comes from a file.
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)
        val prefs = RecapProcessor.prefs(this)
        Background.ensure(this)
        // Stop playback when the app goes away.
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) Player.stop()
        })
        setContent {
            RecapTheme {
                val tick by RecapProcessor.changes.collectAsState()
                var recaps by remember { mutableStateOf(RecapStore.all(this)) }
                LaunchedEffect(tick) { recaps = RecapStore.all(this@RecapsActivity) }
                var key by remember { mutableStateOf(prefs.getString("anthropic_key", "").orEmpty()) }
                var lang by remember { mutableStateOf(prefs.getString("language", "").orEmpty()) }
                var schedule by remember { mutableStateOf(prefs.getString("schedule", "").orEmpty()) }
                var probe by remember { mutableStateOf(prefs.getInt("probeSec", 10).toString()) }
                var gap by remember { mutableStateOf((prefs.getInt("gapSec", 180) / 60).toString()) }
                val playing by Player.playing.collectAsState()
                var open by remember { mutableStateOf<String?>(null) }
                Scaffold { pad ->
                    LazyColumn(Modifier.fillMaxSize().padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item { Text("Recaps", style = MaterialTheme.typography.headlineMedium) }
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
                                    var g by remember { mutableStateOf(Gemma.also { it.finishDownload(this@RecapsActivity) }.status(this@RecapsActivity)) }
                                    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(3000); Gemma.finishDownload(this@RecapsActivity); g = Gemma.status(this@RecapsActivity) } }
                                    Text(g, style = MaterialTheme.typography.bodySmall)
                                    if (!Gemma.available(this@RecapsActivity) && !g.contains("downloading"))
                                        TextButton({ Gemma.download(this@RecapsActivity); g = Gemma.status(this@RecapsActivity) }) { Text("Download Gemma 4 (2.6 GB, listens to audio on the phone)") }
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
                        item {
                            OutlinedTextField(key, { key = it; prefs.edit().putString("anthropic_key", it.trim()).apply() },
                                label = { Text("Claude API key") }, singleLine = true,
                                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                        }
                        item {
                            OutlinedTextField(lang, { lang = it; prefs.edit().putString("language", it.trim().ifEmpty { null }).apply() },
                                label = { Text("Transcription language (blank = phone's, e.g. en-US, vi-VN)") }, singleLine = true,
                                modifier = Modifier.fillMaxWidth())
                        }
                        item {
                            OutlinedTextField(schedule, { schedule = it },
                                label = { Text("Schedule (e.g. Mon-Fri 09:00-10:00; Sat 20:00-21:30)") },
                                modifier = Modifier.fillMaxWidth())
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(probe, { probe = it.filter(Char::isDigit) }, label = { Text("Listen (s)") },
                                    singleLine = true, modifier = Modifier.weight(1f))
                                OutlinedTextField(gap, { gap = it.filter(Char::isDigit) }, label = { Text("Every (min)") },
                                    singleLine = true, modifier = Modifier.weight(1f))
                            }
                            Text("In a window the watch listens briefly at each check and keeps recording only while people talk.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton({
                                val probeSec = (probe.toIntOrNull() ?: 10).coerceIn(3, 60)
                                val gapSec = ((gap.toIntOrNull() ?: 3) * 60).coerceIn(60, 1800)
                                prefs.edit().putString("schedule", schedule.trim()).putInt("probeSec", probeSec).putInt("gapSec", gapSec).apply()
                                // Synced to the watch app, which arms the alarms. Blank clears the schedule.
                                val req = PutDataMapRequest.create("/recap/schedule").apply {
                                    dataMap.putString("spec", schedule.trim())
                                    dataMap.putInt("probeSec", probeSec)
                                    dataMap.putInt("gapSec", gapSec)
                                }.asPutDataRequest().setUrgent()
                                Wearable.getDataClient(this@RecapsActivity).putDataItem(req)
                            }) { Text("Send schedule to watch") }
                        }
                        if (recaps.isEmpty()) item { Text("Start a recap on your watch. It shows up here when you stop it.") }
                        items(recaps, key = { it.id }) { r ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.endedAt))} · ${r.minutes} min",
                                        style = MaterialTheme.typography.labelMedium)
                                    if (r.summary.isNotBlank()) Text(r.summary)
                                    r.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                    if (open == r.id) Text(r.transcript, style = MaterialTheme.typography.bodySmall)
                                    Row {
                                        val chunks = RecapStore.audio(this@RecapsActivity, r.id)
                                        if (chunks.isNotEmpty()) TextButton({ Player.toggle(r.id, chunks) }) {
                                            Text(if (playing == r.id) "Stop" else "Play recording")
                                        }
                                        TextButton({ open = if (open == r.id) null else r.id }) { Text(if (open == r.id) "Hide transcript" else "Transcript") }
                                        if (chunks.isNotEmpty()) TextButton({ RecapProcessor.process(this@RecapsActivity, r.id, chunks.size) }) { Text("Redo") }
                                        TextButton({ if (playing == r.id) Player.stop(); RecapStore.delete(this@RecapsActivity, r.id); recaps = RecapStore.all(this@RecapsActivity) }) { Text("Delete") }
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
