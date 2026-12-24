package io.github.andrewhnn.agent

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Debug
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.andrewhnn.agent.task.Functions
import io.github.andrewhnn.agent.task.Node
import io.github.andrewhnn.agent.task.Phone
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.Screen
import io.github.andrewhnn.agent.task.TaskService
import io.github.andrewhnn.agent.task.Walk
import io.github.andrewhnn.agent.task.Work
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MainActivity : ComponentActivity() {
    private val latest by lazy { mutableStateOf(intent) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { ProbeScreen(latest.value) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        latest.value = intent
    }
}

private const val RATE = 16_000

/** The system prompt for spoken commands. No sample commands: Gemma repeated them back when it misheard. */
private const val COMMAND_RULES = """You turn one spoken phone command into one JSON object. The user speaks Vietnamese or English, often with English app names inside Vietnamese.
First write down exactly what you hear, in the language it was said. Then choose the action from those words only.
Reply with the JSON object and nothing else:
{"heard": <the words you heard>, "action": <one action>, "args": <details that were said>}
Actions and their args:
- open_app: app. "mở", "vào", "open", "launch" plus an app name.
- set_timer: minutes, seconds. Only when a length of time is said.
- set_alarm: time as HH:MM, day. Only when a time of day is said.
- call: name. "gọi", "call".
- send_message: name, text. "nhắn", "text", "message".
- search: query. "tìm", "search".
- note: text. "ghi chú", "note".
- unknown: no args. When you can't hear the words clearly or nothing above fits.
Never fill in a detail that was not said."""

private const val AUDIO_PROMPT = "This is audio in consecutive clips of up to 30 seconds, in order. In 3 to 5 bullets, say what is being said and which languages are spoken. Do not invent anything you did not hear."

/** Test screen: Gemma 4 E4B on a spoken command or on saved clips, and agy started from inside Agent. */
@Composable
private fun ProbeScreen(intent: Intent) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    fun refresh() {
        Gemma.finishDownload(ctx)
        status = Gemma.status(ctx) + "\nagy: " + (if (Agy.installed(ctx)) "downloaded" else "not downloaded")
    }

    /** Runs one probe off the main thread and shows and logs each line it reports. */
    fun start(probe: suspend (say: (String) -> Unit) -> Unit) {
        if (busy) return
        busy = true
        log = ""
        scope.launch {
            val say = { line: String ->
                Log.i("AgentProbe", line)
                scope.launch { log = if (log.isEmpty()) line else log + "\n\n" + line }
                Unit
            }
            withContext(Dispatchers.IO) {
                try { probe(say) } catch (e: Throwable) { say("Failed: ${e.message ?: e}") }
            }
            say("Done.")
            busy = false
            refresh()
        }
    }

    val command = { start { say -> say("Say a short command (recording 4 s)"); gemma(ctx, { Gemma.open(ctx) }, say, "", COMMAND_RULES) { listOf(listOf(record(4))) } } }
    LaunchedEffect(intent) {
        refresh()
        // Lets adb start a fixed test: am start -n <package>/.MainActivity --es probe agy|audio|commands|speech [--ei tokens 8192] [--es backend npu] [--es model e2b]
        // audio: all saved clips in one question. commands: each saved clip as a spoken command.
        // speech: speech to text and simple matching on each saved clip, without acting on it.
        val tokens = intent.getIntExtra("tokens", Gemma.DEFAULT_TOKENS)
        val probe = intent.getStringExtra("probe")
        val npu = intent.getStringExtra("backend") == "npu"
        val small = intent.getStringExtra("model") == "e2b"
        val file = if (small) Gemma.small(ctx) else Gemma.model(ctx)
        val open = { if (npu) Gemma.openNpu(ctx, small) else Gemma.open(ctx, tokens, file) }
        intent.removeExtra("probe") // so a restarted screen doesn't run it twice
        when (probe) {
            "agy" -> start { agy(ctx, it) }
            "audio" -> start { say -> gemma(ctx, open, say, AUDIO_PROMPT) { listOf(savedClips(ctx)) } }
            // task: --es goal "..." works inside the app named in the goal, with E4B or --es model e2b, thinking up to --ei think N tokens per step. Takes --es backend npu.
            "task" -> TaskService.start(ctx, intent.getStringExtra("goal").orEmpty(), small, intent.getIntExtra("think", 0), npu)
            // gemini: the same task by Gemini. --es model takes a name from the models probe.
            "gemini" -> TaskService.startGemini(ctx, intent.getStringExtra("goal").orEmpty(), intent.getStringExtra("model").orEmpty())
            // screen: after --ei wait N seconds, saves what the app in front shows, for the walk probe. Stays on the phone.
            "screen" -> start { say ->
                delay(intent.getIntExtra("wait", 8) * 1_000L)
                val file = File(ctx.getExternalFilesDir("test/screens"), "${System.currentTimeMillis()}.json")
                Phone.use(ctx) { file.writeText(it.screen(0)) }
                say("Saved ${file.name}")
            }
            // walk: what Gemma would do for --es goal "..." on the saved screens, in their order, without touching any app.
            "walk" -> start { say -> walk(ctx, open, intent.getStringExtra("goal").orEmpty(), say) }
            // functions: what other apps offer and Agent allows. Runs nothing.
            "functions" -> start { say -> Phone.use(ctx) { p -> Functions(p.functions(), p::call).offer().forEach { say("${it.level} ${it.function.app} ${it.line}") } } }
            // hidden: opens --es app <package> on a hidden display, leaves it alone for --ei wait N seconds, and moves it to the real one. No taps.
            "hidden" -> start { say -> hidden(ctx, intent.getStringExtra("app").orEmpty(), intent.getIntExtra("wait", 10), say) }
            "models" -> start { say -> say(Agy.run(ctx, 60, "models").run { "$out $err" }) }
            "speech" -> start { speech(ctx, it) }
            "commands" -> start { say -> gemma(ctx, open, say, "", COMMAND_RULES) { savedClips(ctx).map { listOf(it) } } }
        }
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) command() else log = "Microphone permission denied, so the test can't record."
    }
    val askQuick = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        if (got[Manifest.permission.RECORD_AUDIO] == true) start { quick(ctx, it) } else log = "Agent needs the microphone to hear commands."
    }
    Scaffold { pad ->
        Column(Modifier.padding(pad).padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Agent", style = MaterialTheme.typography.headlineMedium)
            Gemini()
            Text("Commands", style = MaterialTheme.typography.titleLarge)
            Text("Opens apps, sets timers and alarms, turns the flashlight on, and finds a contact to call. In Vietnamese or English. Gemma only loads for commands this can't match.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { askQuick.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS)) }, enabled = !busy) { Text("Speak (4 s)") }
            var download by remember { mutableStateOf("") }
            TextButton(onClick = { Speech.download(ctx, Speech.VIETNAMESE) { download = it; Log.i("AgentProbe", "Speech download: $it") } }) { Text("Download Vietnamese speech to text") }
            if (download.isNotEmpty()) Text(download, style = MaterialTheme.typography.bodyMedium)
            AboutYou()
            Tasks()
            Text("Tests", style = MaterialTheme.typography.titleLarge)
            Text(status, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { Gemma.download(ctx); refresh() }, enabled = !Gemma.available(ctx)) { Text("Download Gemma 4 E4B (~3.5 GB)") }
            Button(onClick = {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) command()
                else askMic.launch(Manifest.permission.RECORD_AUDIO)
            }, enabled = !busy && Gemma.available(ctx)) { Text("Say a command to Gemma (4 s)") }
            Button(onClick = { start { agy(ctx, it) } }, enabled = !busy) { Text("Test agy (downloads ~90 MB once)") }
            if (busy) Text("Working…", style = MaterialTheme.typography.bodyMedium)
            SelectionContainer { Text(log, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

private suspend fun hidden(ctx: Context, app: String, seconds: Int, say: (String) -> Unit) = Phone.use(ctx) { phone ->
    val component = ctx.packageManager.getLaunchIntentForPackage(app)?.component ?: error("No app called $app")
    val display = phone.hide()
    say("hide: $display")
    if (display < 0) return@use
    try {
        say("launch: ${phone.launch(display, component.flattenToString())}")
        for (wait in listOf(3, seconds)) {
            delay(wait * 1_000L)
            val t0 = System.currentTimeMillis()
            val screen = runCatching { Screen.of(Node.parse(JSONObject(phone.screen(display)))) }
            say("After $wait s: ${screen.getOrNull()?.run { "${this.app}, ${items.size} lines" } ?: screen.exceptionOrNull()?.message}, read in ${System.currentTimeMillis() - t0} ms. changed: ${phone.changed(display, 1_000)}")
        }
        say("show: ${phone.show(display)}")
    } finally { phone.leave(display); say("left") }
}

private fun walk(ctx: Context, open: () -> Gemma.Loaded, goal: String, say: (String) -> Unit) {
    val files = ctx.getExternalFilesDir("test/screens")?.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
    val loaded = open()
    try {
        val think = { rules: String, situation: String -> Gemma.decide(loaded.engine, rules, situation) }
        val plan = Plan.make(goal, Actions.appIn(ctx, goal)?.first.orEmpty(), Profile.with(ctx, goal), think)
        say("${plan.kind}: ${plan.filled}")
        val walk = Walk(plan, think, say)
        for (f in files) {
            val t0 = System.currentTimeMillis()
            val move = walk.choose(Screen.of(Node.parse(JSONObject(f.readText()))))
            say("${f.name}: ${walk.name(move)}, ${System.currentTimeMillis() - t0} ms")
        }
    } finally { loaded.engine.close() }
}

/** Gemini through agy on the user's own plan: download, sign in, ask. */
@Composable
private fun Gemini() {
    val ctx = LocalContext.current
    val state by AgyService.state.collectAsState()
    var code by remember { mutableStateOf("") }
    var question by rememberSaveable { mutableStateOf("") }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { AgyService.signIn(ctx) }
    LaunchedEffect(Unit) { AgyService.refresh(ctx) }

    Text("Gemini", style = MaterialTheme.typography.titleLarge)
    val url = state.signInUrl
    when {
        url != null -> {
            Text("1. Sign in on Google's page. 2. Copy the code it shows. 3. Paste it here.")
            Button(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) { Text("Open Google's page") }
            OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), label = { Text("Code") }, singleLine = true)
            Button(onClick = { AgyService.submitCode(code); code = "" }, enabled = code.isNotBlank()) { Text("Finish sign-in") }
        }
        state.working != null -> {}
        !state.signedIn -> {
            Text("Sign in with your Google account so Agent can hand harder tasks to Gemini.")
            Button(onClick = { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                Text(if (state.installed) "Sign in" else "Download agy (~90 MB) and sign in")
            }
        }
        else -> {
            OutlinedTextField(question, { question = it }, Modifier.fillMaxWidth(), label = { Text("Ask Gemini") })
            Button(onClick = { AgyService.ask(ctx, question.trim()) }, enabled = question.isNotBlank()) { Text("Ask") }
        }
    }
    state.working?.let {
        Text("$it…")
        TextButton(onClick = { AgyService.stop(ctx) }) { Text("Stop") }
    }
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (state.answer.isNotEmpty()) SelectionContainer { Text(state.answer) }
}

/** The user's profile, shared by Gemma and Gemini. */
@Composable
private fun AboutYou() {
    val ctx = LocalContext.current
    var saved by remember { mutableStateOf(Profile.get(ctx)) }
    var text by rememberSaveable { mutableStateOf(saved) }
    Text("About you", style = MaterialTheme.typography.titleLarge)
    Text("Places, people and habits that Agent should know for your tasks. Gemini gets this too when you give it a task.", style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(text, { text = it.take(Profile.MAX) }, minLines = 3, modifier = Modifier.fillMaxWidth(),
        placeholder = { Text("Trường: tên và cơ sở\nXe máy: loại thường, trừ khi trời mưa\nCà phê: sữa đá, bạc xỉu cũng được") })
    Button(onClick = { Profile.set(ctx, text); saved = Profile.get(ctx); text = saved }, enabled = text.trim() != saved) { Text("Save") }
}

/** Gives Gemma a goal inside another app. It stops before ordering or paying. */
@Composable
private fun Tasks() {
    val ctx = LocalContext.current
    val state by TaskService.state.collectAsState()
    val work by Work.now.collectAsState()
    var goal by rememberSaveable { mutableStateOf("") }
    Text("Tasks", style = MaterialTheme.typography.titleLarge)
    Text("Gemma or Gemini works inside the app you name, for example \"đặt một ly cà phê sữa trên Grab\". You place the order yourself. With \"báo cho tôi khi…\" or \"tell me when…\", Agent keeps watching the app and tells you. It can only watch while the screen is on.", style = MaterialTheme.typography.bodyMedium)
    TextButton(onClick = { Phone.askPermission() }) { Text("Allow screen control") }
    var hidden by remember { mutableStateOf(TaskService.hidden(ctx)) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Switch(hidden, { hidden = it; TaskService.setHidden(ctx, it) })
        Text("Work out of sight, and show the app when it's ready", style = MaterialTheme.typography.bodyMedium)
    }
    OutlinedTextField(goal, { goal = it }, label = { Text("What should it do?") }, modifier = Modifier.fillMaxWidth())
    Button(onClick = { TaskService.start(ctx, goal.trim(), small = Gemma.npuReady(ctx) || Gemma.small(ctx).exists(), npu = Gemma.npuReady(ctx)) }, enabled = goal.isNotBlank()) { Text("Start with Gemma") }
    Button(onClick = { TaskService.startGemini(ctx, goal.trim()) }, enabled = goal.isNotBlank()) { Text("Start with Gemini") }
    Text("With Gemini, the text on each screen of that app goes to Google. That can include your address.", style = MaterialTheme.typography.bodySmall)
    work.ask?.let {
        Text("May I do this?", style = MaterialTheme.typography.titleMedium)
        SelectionContainer { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { TaskService.answer(ctx, true) }) { Text("Yes") }
            TextButton(onClick = { TaskService.answer(ctx, false) }) { Text("No") }
        }
    }
    if (work.steps.isNotEmpty()) Text(work.steps.joinToString("\n") { "• $it" }, style = MaterialTheme.typography.bodyMedium)
    if (work.options.isNotEmpty()) Text(work.options.joinToString("\n") { "${if (it.chosen) "✓" else "–"} ${it.name}  ${it.detail}" }, style = MaterialTheme.typography.bodyMedium)
    if (state.isNotEmpty()) SelectionContainer { Text(state, style = MaterialTheme.typography.bodyMedium) }
}

/** Loads Gemma, asks [prompt] once per group of clips, and reports time and free memory at each step. */
private fun gemma(ctx: Context, open: () -> Gemma.Loaded, say: (String) -> Unit, prompt: String, system: String = "", clips: () -> List<List<ByteArray>>) {
    val requests = clips()
    say("${requests.size} request(s). Before loading: ${memory(ctx)}")
    val loaded = open()
    try {
        say("Loaded on ${loaded.backend} in ${loaded.loadMs} ms. ${memory(ctx)}")
        requests.forEachIndexed { i, audio ->
            val t0 = System.currentTimeMillis()
            val text = Gemma.answer(loaded.engine, audio, prompt, system, steady = system.isNotEmpty())
            say("Request ${i + 1} answered in ${System.currentTimeMillis() - t0} ms. ${memory(ctx)}\n$text")
        }
    } finally { loaded.engine.close() }
}

/** The language that matched last, tried first next time. */
private var lastLanguage = Speech.VIETNAMESE

/** Speech to text, then simple matching, one language at a time until one matches. [all] tries every language, for tests. */
private suspend fun understand(ctx: Context, wav: ByteArray, apps: List<String>, hints: List<String>, voices: List<Speech.Voice>, say: (String) -> Unit, all: Boolean = false): Command? {
    var found: Command? = null
    for (voice in voices.sortedByDescending { it.language == lastLanguage }) {
        val t0 = System.currentTimeMillis()
        val heard = Speech.recognize(ctx, wav, voice, hints)
        val command = heard.firstNotNullOfOrNull { Commands.match(it, apps) }
        say("${voice.language} in ${System.currentTimeMillis() - t0} ms: ${heard.firstOrNull() ?: "nothing"} -> ${command ?: "no match"}")
        if (found == null && command != null) { found = command; lastLanguage = voice.language }
        if (found != null && !all) break
    }
    return found
}

/** What the recogniser should listen for: app and contact names, alone and in the usual phrases. They stay on the phone. */
private fun hints(ctx: Context, apps: List<String>): List<String> {
    val people = Actions.people(ctx)
    return apps + people + apps.flatMap { listOf("mở $it", "open $it") } + people.flatMap { listOf("gọi cho $it", "call $it") }
}

/** Speech to text and matching on each saved clip, without and with hints, without acting on the commands. */
private suspend fun speech(ctx: Context, say: (String) -> Unit) {
    val voices = Speech.voices(ctx, say).ifEmpty { return say("No speech language is on the phone.") }
    val apps = Actions.apps(ctx)
    val hints = hints(ctx, apps)
    say("Using $voices. ${apps.size} apps, ${hints.size} hints. ${memory(ctx)}")
    savedClips(ctx).forEachIndexed { i, wav ->
        for ((name, use) in listOf("no hints" to emptyList(), "hints" to hints)) try {
            understand(ctx, wav, apps, use, voices, { say("Clip ${i + 1}, $name, $it") }, all = true)
        } catch (e: Exception) { say("Clip ${i + 1}, $name: ${e.message ?: e}") }
    }
    say(memory(ctx))
}

/** Records a command and carries it out: simple matching first, then the small Gemma. */
private suspend fun quick(ctx: Context, say: (String) -> Unit) {
    val voices = Speech.voices(ctx) {}
    if (voices.none { it.language == Speech.VIETNAMESE }) say("Vietnamese speech to text isn't downloaded, so Vietnamese commands need Gemma.")
    say("Speak now")
    val wav = record(4)
    val apps = Actions.apps(ctx)
    val matched = try { understand(ctx, wav, apps, hints(ctx, apps), voices, say) } catch (e: Exception) { say("Speech to text failed: ${e.message ?: e}"); null }
    matched?.let { Actions.run(ctx, it) }?.let { return say(it) }

    if (!Gemma.small(ctx).exists()) return say("I didn't catch a simple command.")
    say("Asking Gemma")
    val loaded = Gemma.open(ctx, file = Gemma.small(ctx))
    val reply = try { Reply.parse(Gemma.answer(loaded.engine, listOf(wav), "", COMMAND_RULES, steady = true), apps) } finally { loaded.engine.close() }
    if (reply == null) return say("Gemma didn't understand that.")
    say("Heard: ${reply.heard}")
    say(reply.command?.let { Actions.run(ctx, it) } ?: "Agent can't do that yet (${reply.action}).")
}

/** Checks that agy starts from inside Agent, and what it does while signed out. Doesn't sign in. */
private fun agy(ctx: Context, say: (String) -> Unit) {
    if (!Agy.installed(ctx)) { say("Downloading agy from Google"); say("Installed agy ${Agy.install(ctx)}") }
    for (args in listOf(arrayOf("--version"), arrayOf("login", "--status"), arrayOf("-p", "Say hi", "--output-format", "json"))) {
        val r = Agy.run(ctx, 120, *args)
        say("agy ${args.joinToString(" ")}: exit ${r.code} in ${r.ms} ms\n${r.out.take(2000)}\n${r.err.take(2000)}".trim())
    }
}

/** WAV clips pushed to the app's files/test folder, in name order. */
private fun savedClips(ctx: Context): List<ByteArray> =
    File(ctx.getExternalFilesDir(null), "test").listFiles { f -> f.name.endsWith(".wav") }.orEmpty()
        .sortedBy { it.name }.map { it.readBytes() }.ifEmpty { error("No WAV files in the test folder") }

private fun memory(ctx: Context): String {
    val info = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
    return "Agent uses ${Debug.getPss() / 1024} MB, ${info.availMem / 1_048_576} MB free" + if (info.lowMemory) " (low)" else ""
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
