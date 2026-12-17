package io.github.andrewhnn.foldsync.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
        val recap = WatchStore.get(this, id)
        val chunks = WatchStore.audio(this, id)
        WatchPlayer.load(chunks)
        setContent {
            MaterialTheme {
                AppScaffold {
                    val st by WatchPlayer.state.collectAsState()
                    val list = rememberScalingLazyListState()
                    ScreenScaffold(scrollState = list) { pad ->
                        ScalingLazyColumn(state = list, contentPadding = pad) {
                            if (recap == null) { item { Text("This recap was removed.") }; return@ScalingLazyColumn }
                            item { ListHeader { Text(recap.title.ifBlank { "Recap" }, maxLines = 3) } }
                            if (chunks.isNotEmpty()) {
                                item {
                                    Button(onClick = WatchPlayer::toggle, modifier = Modifier.fillMaxWidth(),
                                        label = { Text(if (st.playing) "Pause" else "Play") },
                                        secondaryLabel = { Text("${clock(st.posMs)} / ${clock(st.durMs)}") })
                                }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                        Button(onClick = { WatchPlayer.seekTo(st.posMs - 15_000) }, label = { Text("-15") })
                                        Button(onClick = { WatchPlayer.seekTo(st.posMs + 15_000) }, label = { Text("+15") })
                                    }
                                }
                            }
                            if (recap.summary.isNotBlank()) item { Text(recap.summary) }
                            if (recap.error.isNotBlank()) item { Text(recap.error) }
                            item { ListHeader { Text("Transcript") } }
                            item { Text(recap.transcript.ifBlank { "No transcript." }) }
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
