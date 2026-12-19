package io.github.andrewhnn.agent

import android.media.MediaRecorder
import android.os.Bundle
import androidx.activity.ComponentActivity
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.runtime.Composable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Local-agent probe : records a short spoken command, then times
 * speech-to-text (ML Kit basic speech) and Gemini Nano turning the text into a JSON action.
 * Nothing is saved as a recap. Nano only works while this screen is open (AICore blocks background use).
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { ProbeScreen() } }
    }
}

private const val AGENT_SYSTEM = """You are a phone assistant. Turn the user's spoken command into one JSON object and reply with ONLY that JSON, no other text.
Schema: {"action": one of ["set_timer","set_alarm","send_message","call","open_app","search","note","unknown"], "args": {...}}
Example: "set a timer for ten minutes" -> {"action":"set_timer","args":{"minutes":10}}"""

@Composable
private fun ProbeScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf("Tap the button, wait for the cue, then say a short command such as 'set a timer for ten minutes'. Keep the phone close, as you would for a voice assistant.") }
    var busy by remember { mutableStateOf(false) }
    val startRun = {
        scope.launch {
            busy = true
            val lines = mutableListOf<String>()
            suspend fun say(s: String) { lines += s; log = lines.joinToString("\n\n") }
            try { run(ctx, ::say) } catch (e: Exception) { say("Failed: ${e.message ?: e}") }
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
            Button(onClick = {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRun()
                else askMic.launch(Manifest.permission.RECORD_AUDIO)
            }, enabled = !busy) { Text(if (busy) "Working…" else "Record 4 s and run") }
            SelectionContainer { Text(log, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

private suspend fun run(ctx: android.content.Context, say: suspend (String) -> Unit) {
    val lang = Locale.getDefault().toLanguageTag()
    val file = File(ctx.cacheDir, "probe.ogg")
    say("Recording 4 s… speak now.")
    withContext(Dispatchers.IO) {
        val r = MediaRecorder(ctx).apply {
            setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            setOutputFormat(MediaRecorder.OutputFormat.OGG)
            setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            setAudioChannels(1); setAudioSamplingRate(16_000); setAudioEncodingBitRate(16_000)
            setOutputFile(file); prepare(); start()
        }
        delay(4_000)
        runCatching { r.stop() }; r.release()
    }
    suspend fun <T> timed(block: suspend () -> T): Pair<T?, Long> {
        val t0 = System.nanoTime()
        val v = runCatching { block() }.getOrNull()
        return v to (System.nanoTime() - t0) / 1_000_000
    }
    val (mlkit, msMl) = timed { OnDevice.transcribe(listOf(file), lang) }
    say("ML Kit basic speech: ${msMl} ms\n\"${mlkit.orEmpty()}\"")
    val text = mlkit.orEmpty()
    if (text.isBlank()) { say("No speech recognised, so nothing for Nano to act on."); return }
    val (nano, msN) = timed { if (OnDevice.nanoAvailable()) OnDevice.summarise(AGENT_SYSTEM, text) else null }
    say(if (nano == null) "Gemini Nano: not available right now (open this screen in the foreground; check Settings > On-device AI)."
        else "Gemini Nano (text to JSON action): ${msN} ms\n$nano")
    say("Backend: AICore doesn't report whether Nano runs on the NPU, GPU or CPU. Gemma 4 via LiteRT-LM comes next for comparison.")
}
