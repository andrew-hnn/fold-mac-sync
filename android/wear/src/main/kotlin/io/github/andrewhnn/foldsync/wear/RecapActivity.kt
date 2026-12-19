package io.github.andrewhnn.foldsync.wear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.dynamicColorScheme
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * Home: the record button, then the recaps the phone synced (newest first). Starting a recording from here
 * (the app is visible) is what lets the mic foreground service record.
 */
class RecapActivity : ComponentActivity() {
    private var running by mutableStateOf(false)
    private var showRestart by mutableStateOf(false)
    private var events by mutableStateOf(emptyList<String>())
    private var status by mutableStateOf(emptyList<String>())
    private var diagnostics by mutableStateOf(false)
    private var scheduled by mutableStateOf(false)
    private var lastProbe by mutableLongStateOf(0L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            // The system's (Material You) palette when the watch has one, the stock Wear palette otherwise.
            MaterialTheme(colorScheme = dynamicColorScheme(this@RecapActivity) ?: ColorScheme()) {
                AppScaffold {
                    BackHandler(diagnostics) { diagnostics = false }
                    val tick by WatchStore.changes.collectAsState()
                    var recaps by remember { mutableStateOf(WatchStore.all(this@RecapActivity)) }
                    LaunchedEffect(tick) { recaps = WatchStore.all(this@RecapActivity) }
                    LaunchedEffect(Unit) {
                        while (true) {
                            running = RecordService.running
                            val prefs = Scheduler.prefs(this@RecapActivity)
                            scheduled = !prefs.getString("spec", "").isNullOrBlank()
                            lastProbe = prefs.getLong("lastProbe", 0L)
                            showRestart = Scheduler.needsRestart(this@RecapActivity)
                            if (diagnostics) {
                                status = Scheduler.status(this@RecapActivity)
                                events = EventLog.latest(this@RecapActivity)
                            }
                            delay(1000)
                        }
                    }
                    val list = rememberScalingLazyListState()
                    LaunchedEffect(diagnostics) { list.scrollToItem(0) }
                    ScreenScaffold(scrollState = list) { pad ->
                        ScalingLazyColumn(state = list, contentPadding = pad, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (diagnostics) {
                                item { ListHeader { Text("Listening details") } }
                                item { Button(onClick = { diagnostics = false }, modifier = Modifier.fillMaxWidth(), label = { Text("Back to recaps") }) }
                                item {
                                    Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        status.forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                    }
                                }
                                item { Button(onClick = { Scheduler.resetStats(this@RecapActivity) }, modifier = Modifier.fillMaxWidth(), label = { Text("Reset mic statistics") }) }
                                if (events.isNotEmpty()) {
                                    item { ListHeader { Text("Recent events") } }
                                    for (event in events) item {
                                        Text(event, modifier = Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            } else {
                                item { ListHeader { Text(getString(R.string.app_name)) } }
                                item {
                                    Button(onClick = ::toggle, modifier = Modifier.fillMaxWidth(),
                                        label = { Text(getString(if (running) R.string.stop else R.string.start), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) },
                                        secondaryLabel = { Text(getString(if (running) R.string.recording_short else R.string.idle_short), style = MaterialTheme.typography.bodySmall) })
                                }
                                item {
                                    Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(if (scheduled) "Listening all day" else "Automatic listening off", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                        Text(if (lastProbe > 0L) "Last listened ${EventLog.time(lastProbe)}" else "Waiting for first check",
                                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                item { Button(onClick = { diagnostics = true }, modifier = Modifier.fillMaxWidth(), label = { Text("Listening details") }) }
                                if (showRestart) item {
                                    Button(onClick = ::restartListening, modifier = Modifier.fillMaxWidth(),
                                        label = { Text("Restart listening") })
                                }
                                if (ShizukuStarter.state() == ShizukuStarter.State.NO_PERMISSION) item {
                                    Button(onClick = { runCatching { rikka.shizuku.Shizuku.requestPermission(7) } }, modifier = Modifier.fillMaxWidth(),
                                        label = { Text("Allow Shizuku", fontWeight = FontWeight.SemiBold) },
                                        secondaryLabel = { Text("Needed to start scheduled recaps", style = MaterialTheme.typography.bodySmall) })
                                }
                                if (!Scheduler.ignoresBattery(this@RecapActivity)) item {
                                    Button(onClick = { Scheduler.requestBatteryExemption(this@RecapActivity) }, modifier = Modifier.fillMaxWidth(),
                                        label = { Text("Allow background running", fontWeight = FontWeight.SemiBold) },
                                        secondaryLabel = { Text("Battery is limiting Recap", style = MaterialTheme.typography.bodySmall) })
                                }
                                for ((index, r) in recaps.withIndex()) item(key = r.id) {
                                    val color = when (index % 3) {
                                        0 -> Color(0xFF49358D)
                                        1 -> Color(0xFF7C2852)
                                        else -> Color(0xFF145E55)
                                    }
                                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(color)
                                        .clickable { startActivity(Intent(this@RecapActivity, RecapDetailActivity::class.java).putExtra("id", r.id)) }
                                        .padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(r.title.ifBlank { if (r.error.isNotBlank()) "Needs attention" else "Recap" }, maxLines = 2,
                                            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                                        Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(r.endedAt)) + " · ${r.minutes} min",
                                            style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.84f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Scheduler.syncFromPhone(this)
        lifecycleScope.launch { withContext(Dispatchers.IO) { Scheduler.reschedule(applicationContext, catchUp = true) } }
        // Scheduled starts go through Shizuku; ask for its permission once while the app is on screen.
        runCatching {
            if (rikka.shizuku.Shizuku.pingBinder() && rikka.shizuku.Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED)
                rikka.shizuku.Shizuku.requestPermission(7)
        }
    }

    private fun restartListening() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                EventLog.add(applicationContext, "manual restart")
                LoopRestarts.reset(applicationContext)
                Scheduler.reschedule(applicationContext, catchUp = true)
            }
        }
    }

    private fun toggle() {
        if (RecordService.running) {
            startService(Intent(this, RecordService::class.java).setAction(RecordService.ACTION_STOP))
            return
        }
        val missing = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { askPermissions.launch(missing.toTypedArray()); return }
        startForegroundService(Intent(this, RecordService::class.java).setAction(RecordService.ACTION_START))
    }

    private val askPermissions = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) toggle()
    }
}
