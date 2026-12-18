package io.github.andrewhnn.foldsync.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.dynamicColorScheme
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text

/** One recap: title, playback, summary, transcript. A separate Activity so swipe-to-dismiss goes back to the list. */
class RecapDetailActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("id").orEmpty()
        setContent {
            MaterialTheme(colorScheme = dynamicColorScheme(this@RecapDetailActivity) ?: ColorScheme()) {
                AppScaffold {
                    val tick by WatchStore.changes.collectAsState()
                    val recap = remember(tick) { WatchStore.get(this@RecapDetailActivity, id) }
                    val chunks = remember(tick) { WatchStore.audio(this@RecapDetailActivity, id) }
                    LaunchedEffect(tick) { WatchPlayer.load(chunks, recap?.partChunks.orEmpty()) }
                    val st by WatchPlayer.state.collectAsState()
                    val list = rememberScalingLazyListState()
                    val scope = rememberCoroutineScope()
                    var regen by remember { mutableStateOf<String?>(null) }
                    val side = Modifier.padding(horizontal = 8.dp)
                    ScreenScaffold(scrollState = list) { pad ->
                        ScalingLazyColumn(state = list, contentPadding = pad, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (recap == null) { item { Text("This recap was removed.") }; return@ScalingLazyColumn }
                            item { ListHeader { Text(recap.title.ifBlank { "Recap" }, maxLines = 3, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) } }
                            if (chunks.isEmpty() && recap != null) item {
                                Button(onClick = {
                                    regen = "Loading audio…"
                                    scope.launch {
                                        regen = if (RecapRegen.requestAudio(applicationContext, id))
                                            "Loading from your Fold" else "Fold not reachable"
                                    }
                                }, modifier = Modifier.fillMaxWidth(), label = { Text("Load audio from Fold") })
                            }
                            if (chunks.isNotEmpty()) {
                                item {
                                    Button(onClick = WatchPlayer::toggle, modifier = Modifier.fillMaxWidth(),
                                        label = { Text(if (st.playing) "Pause" else "Play", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) },
                                        secondaryLabel = { Text("${clock(st.posMs)} / ${clock(st.durMs)}", style = MaterialTheme.typography.labelMedium) })
                                }
                                if ((recap.partChunks.size) > 1) recap.partChunks.indices.forEach { index ->
                                    item {
                                        val whenAt = recap.partTimes.getOrNull(index)?.let {
                                            java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(it))
                                        }.orEmpty()
                                        Button(onClick = { WatchPlayer.seekTo(st.partStartsMs.getOrElse(index) { 0L }) },
                                            modifier = Modifier.fillMaxWidth(),
                                            label = { Text("Part ${index + 1} · $whenAt") })
                                    }
                                }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FilledTonalButton(onClick = { WatchPlayer.seekTo(st.posMs - 15_000) }, modifier = Modifier.weight(1f),
                                            label = { Text("-15 s", maxLines = 1) })
                                        FilledTonalButton(onClick = { WatchPlayer.seekTo(st.posMs + 15_000) }, modifier = Modifier.weight(1f),
                                            label = { Text("+15 s", maxLines = 1) })
                                    }
                                }
                            }
                            if (recap.summary.isNotBlank()) {
                                item { ListHeader { Text("Summary", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold) } }
                                item { Text(recap.summary, side, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface) }
                            }
                            if (recap.error.isNotBlank()) item { Text(recap.error, side, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                            if (chunks.isNotEmpty() && recap.partChunks.size <= 1) item {
                                FilledTonalButton(onClick = {
                                    regen = "Sending…"
                                    scope.launch { regen = if (RecapRegen.request(applicationContext, id, chunks.size)) "Sent to your Fold" else "Fold not reachable" }
                                }, modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Regenerate summary", maxLines = 2, fontWeight = FontWeight.SemiBold) },
                                    secondaryLabel = regen?.let { { Text(it, style = MaterialTheme.typography.labelSmall) } })
                            }
                            item { ListHeader { Text("Transcript", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold) } }
                            item { Text("For reading only. If Gemma made the summary, it came from the audio, not from this text.", side, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            item { Text(recap.transcript.ifBlank { "No transcript." }, side, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() { WatchPlayer.stop(); super.onDestroy() }
    override fun onStop() { WatchPlayer.stop(); super.onStop() }
    private fun clock(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)
}
