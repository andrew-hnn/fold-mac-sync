package io.github.andrewhnn.agent

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.andrewhnn.models.speech.EngineStatus
import io.github.andrewhnn.models.speech.ModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { ProbeScreen() } }
    }
}

private const val RATE = 16_000

private const val AGENT_PROMPT = """You are a phone assistant. Listen to the user's spoken command (Vietnamese or English) and reply with ONLY one JSON object, no other text.
Schema: {"heard": "<what was said>", "action": one of ["set_timer","set_alarm","send_message","call","open_app","search","note","unknown"], "args": {...}}
Example: "set a timer for ten minutes" -> {"heard":"set a timer for ten minutes","action":"set_timer","args":{"minutes":10}}"""

/** Local agent probe: downloads Gemma 4 E2B, records 4 s, hands the audio straight to Gemma and times it. */
@Composable
private fun ProbeScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val whisperStore = remember { ModelStore(ctx) }
    var whisperLine by remember { mutableStateOf("") }
    fun refresh() { Gemma.finishDownload(ctx); status = Gemma.status(ctx) + "\nWhisper large-v3-turbo: " + whisperStore.status.toString() + whisperLine }
    androidx.compose.runtime.LaunchedEffect(Unit) { refresh() }

    val startRun = {
        scope.launch {
            busy = true
            val lines = mutableListOf("Say a short command such as 'set a timer for ten minutes' (recording 4 s)…")
            fun say(s: String) { lines += s; log = lines.joinToString("\n\n") }
            say("")
            try {
                val wav = withContext(Dispatchers.IO) { record(4) }
                say("Recorded ${wav.size / 1000} kB. Loading Gemma and answering (first run is slow)…")
                val r = Gemma.ask(ctx, wav, AGENT_PROMPT)
                say("Backend ${r.backend}. Load ${r.loadMs} ms, answer ${r.answerMs} ms.\n${r.text}")
            } catch (e: Throwable) { say("Failed: ${e.message ?: e}") }
            busy = false
        }
        Unit
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startRun() else log = "Microphone permission denied: the probe can't record without it."
    }
    Scaffold { pad ->
        Column(Modifier.padding(pad).padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Local agent probe", style = MaterialTheme.typography.headlineMedium)
            Text(status, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { Gemma.download(ctx); refresh() }, enabled = !Gemma.available(ctx)) { Text("Download Gemma 4 E2B (~2.6 GB)") }
            Button(onClick = {
                scope.launch {
                    try { whisperStore.download { whisperLine = " ($it%)"; status = Gemma.status(ctx) + "\nWhisper: downloading $it%" }; whisperLine = "" }
                    catch (e: Throwable) { whisperLine = " failed: ${e.message}" }
                    refresh()
                }
            }, enabled = whisperStore.status !is EngineStatus.Ready) { Text("Download Whisper (~1 GB, keep this screen open)") }
            Button(onClick = {
                refresh()
                if (!Gemma.available(ctx)) log = "Download Gemma first."
                else if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRun()
                else askMic.launch(Manifest.permission.RECORD_AUDIO)
            }, enabled = !busy) { Text(if (busy) "Working…" else "Record 4 s and run") }
            SelectionContainer { Text(log, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/** Records [seconds] of 16 kHz mono PCM and wraps it as a WAV file. */
@android.annotation.SuppressLint("MissingPermission")
private fun record(seconds: Int): ByteArray {
    val bufSize = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE * 2)
    val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize)
    val pcm = ByteArray(RATE * 2 * seconds)
    try {
        rec.startRecording()
        var off = 0
        while (off < pcm.size) {
            val n = rec.read(pcm, off, pcm.size - off)
            if (n <= 0) error("Recording failed ($n)")
            off += n
        }
    } finally { rec.release() }
    val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
    b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
    b.put("data".toByteArray()).putInt(pcm.size).put(pcm)
    return b.array()
}
