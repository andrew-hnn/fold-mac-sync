package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

/** What is ready on this phone. Null means it isn't known yet. */
data class Setup(
    val mic: Boolean = false,
    val contacts: Boolean = false,
    val calendar: Boolean = false,
    val notifications: Boolean = false,
    val vietnamese: Boolean? = null,
    val english: Boolean? = null,
    /** The languages that the user speaks to Agent, such as "vi". */
    val speaks: Set<String> = emptySet(),
    /** What the download of Vietnamese says, empty when there is none. */
    val speechNews: String = "",
    /** Which of [ALOUD] the user chose. */
    val aloud: Int = 1,
    /** Which of [READERS] the user chose. */
    val reader: Int = 0,
    /** The volume is at zero, so a sample can't be heard. */
    val silent: Boolean = false,
    /** The apps that play music on request, and which of them is the usual one. */
    val players: List<String> = emptyList(),
    val player: Int = 0,
    val voice: Boolean? = null,
    /** How the download of the voice stands, empty when there is none. */
    val voiceNews: String = "",
    val voiceBusy: Boolean = false,
    val shizukuRuns: Boolean = false,
    val screenControl: Boolean = false,
    val hidden: Boolean = true,
    val gemini: Boolean = false,
    val geminiBusy: Boolean = false,
    val model: Boolean = false,
    val modelNews: String = "",
    val assistant: Boolean = false,
    val wake: Boolean = false,
    val history: Boolean = false,
    /** Whether the lock screen may name events. */
    val names: Boolean = false,
    /** The names of the services that are connected. */
    val services: List<String> = emptyList(),
)

interface SetupActions {
    fun mic()
    fun contacts()
    fun calendar()
    fun notifications()
    fun vietnamese()
    fun speaks(language: String, on: Boolean)
    fun words()
    fun aloud(choice: Int)
    fun reader(choice: Int)
    fun player(choice: Int)
    fun voice()
    fun screenControl()
    fun hidden(on: Boolean)
    fun gemini()
    fun model()
    fun assistant()
    fun wake(on: Boolean)
    fun names(on: Boolean)
    fun clearHistory()
    fun tests()
    fun services()
    fun suggest()
}

@Composable
fun SetupPage(setup: Setup, on: SetupActions, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(16.dp)) {
        PageTitle("Setup", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp), Arrangement.spacedBy(18.dp)) {
            Group("Apps, timers and calls") {
                Line("Microphone", if (setup.wake) "Listens for “Okay Agent” while the phone is unlocked" else "Listens only when you ask") { State(setup.mic, "On", "Allow", on::mic) }
                Line("Vietnamese", setup.speechNews.ifEmpty { "Speech to text on this phone" }) { if (setup.vietnamese != false) Speaks("vi", setup, on) else State(false, "Ready", "Download", on::vietnamese) }
                Line("English", if (setup.english == false) "Download it in Android’s speech settings" else "Speech to text on this phone") { if (setup.english != false) Speaks("en", setup, on) }
                Line("Your words", "Your own names for the phone’s settings", onClick = on::words) { Icon(Icons.Next, null, Modifier.size(22.dp), tint = LocalLook.current.soft) }
                Line("Contacts", "So it knows who you mean. Names stay on this phone.") { State(setup.contacts, "On", "Allow", on::contacts) }
                Line("Calendar", "Answers questions about your day, and finds the place of an event. It’s only read, on this phone.") { State(setup.calendar, "On", "Allow", on::calendar) }
            }
            Group("Reading answers aloud") {
                Line("Voice", setup.voiceNews.ifEmpty { if (setup.voice == true) "Vietnamese and English, on this phone" else "Vietnamese and English, on this phone. About 144 MB." }) { State(setup.voice.takeIf { !setup.voiceBusy }, "Ready", "Download", on::voice) }
                if (setup.voice == true) ALOUD.forEachIndexed { i, (title, detail) ->
                    Line(title, detail, onClick = { on.aloud(i) }, selected = setup.aloud == i) { if (setup.aloud == i) Icon(Icons.Check, null, Modifier.size(22.dp), tint = LocalLook.current.main) }
                }
            }
            if (setup.voice == true) Group("Agent’s voice") {
                READERS.forEachIndexed { i, (title, detail) ->
                    Line(title, "$detail. " + if (setup.silent) "Turn the volume up to hear it." else "Tap to hear it.", onClick = { on.reader(i) }, selected = setup.reader == i) { if (setup.reader == i) Icon(Icons.Check, null, Modifier.size(22.dp), tint = LocalLook.current.main) }
                }
            }
            if (setup.players.size > 1) Group("Playing music") {
                setup.players.forEachIndexed { i, title ->
                    Line(title, if (setup.player == i) "Plays when you name no app" else "", onClick = { on.player(i) }, selected = setup.player == i) { if (setup.player == i) Icon(Icons.Check, null, Modifier.size(22.dp), tint = LocalLook.current.main) }
                }
            }
            Group("Working inside other apps") {
                Line("Screen control", if (setup.shizukuRuns) "Uses Shizuku" else "Start Shizuku first. A restart of the phone turns it off.") {
                    State(setup.screenControl, "On", if (setup.shizukuRuns) "Allow" else "Open", on::screenControl)
                }
                Line("Gemini", "Works in the app for you. Google gets the text on that app’s screens, which can include your address.") {
                    State(setup.gemini, "Signed in", if (setup.geminiBusy) "Continue" else "Sign in", on::gemini)
                }
                Line("Work out of sight", "Shows the app when it’s ready for you") { Toggle(setup.hidden, on::hidden) }
                Line("Notifications", "Show the steps and a Stop button") { State(setup.notifications, "On", "Allow", on::notifications) }
            }
            Group("While you use other apps") {
                Line("In other apps", "Suggestions in text fields, and “Ask Agent” on selected text", onClick = on::suggest) { Icon(Icons.Next, null, Modifier.size(22.dp), tint = LocalLook.current.soft) }
            }
            Group("Services") {
                Line("Services", setup.services.joinToString(", ").ifEmpty { "Ask Springboard, Notion and others directly, over MCP" }, onClick = on::services) { Icon(Icons.Next, null, Modifier.size(22.dp), tint = LocalLook.current.soft) }
            }
            Group("Optional") {
                Line("Assistant app", "Hold the side key to talk to Agent, over any app. It takes Gemini’s place there.") { State(setup.assistant, "On", "Choose", on::assistant) }
                Line("“Okay Agent”", if (setup.assistant) "Or “Hello Agent”. Listens while the phone is unlocked, with the green microphone dot, and uses some battery." else "Choose Agent as the assistant app first") {
                    if (setup.assistant) Toggle(setup.wake, on::wake)
                }
                Line("Gemma on this phone", setup.modelNews.ifEmpty { "3.5 GB. For recaps, and for watching an app without Gemini." }) { State(setup.model.takeIf { setup.modelNews.isEmpty() }, "Ready", "Download", on::model) }
            }
            Group("Lock screen") {
                Line("Show names and places", if (!setup.calendar) "For Agent’s “Next event” widget. Allow the calendar first." else if (setup.names) "Anyone who sees your lock screen can read them" else "“Next event” only says “Class”, “Meeting” or “Event”, and when") {
                    if (setup.calendar) Toggle(setup.names, on::names)
                }
            }
            Group("This phone") {
                var sure by remember { mutableStateOf(false) }
                if (setup.history) Line(if (sure) "Clear all chats?" else "Chats", if (sure) "This can’t be undone" else "Kept on this phone only. Clearing it also forgets the ways through apps that Agent learned.") {
                    if (sure) Pill("Keep", { sure = false }, kind = Kind.PLAIN)
                    Pill("Clear", { if (sure) on.clearHistory(); sure = !sure }, kind = Kind.SOFT)
                }
                Line("Model tests", "Saved clips, speed and memory", onClick = on::tests) { Icon(Icons.Next, null, Modifier.size(22.dp), tint = LocalLook.current.soft) }
            }
        }
    }
}

/** When answers are read aloud, in the order of `Aloud`. */
private val ALOUD = listOf(
    "Always" to "Also when you type",
    "When I speak" to "Only answers to what you asked by voice",
    "Never" to "Answers are only shown",
)

/** Who reads them, in the order of `Reader`. A tap also plays a short sample. */
private val READERS = listOf("An Hoàng" to "Male", "Bích Tịnh" to "Female")

/** The last language can't be turned off, or Agent would hear nothing. */
@Composable
private fun Speaks(language: String, setup: Setup, on: SetupActions) = Toggle(language in setup.speaks, { on.speaks(language, it) }, enabled = setup.speaks != setOf(language))

/** Shows that something is [done], or the button that does it. */
@Composable
private fun State(ready: Boolean?, done: String, button: String, onClick: () -> Unit) = Swap(ready) {
    when (it) {
        true -> Ready(done)
        false -> Pill(button, onClick, kind = Kind.SOFT)
        // It keeps its place, so nothing moves when it is known.
        null -> Ready(done, known = false)
    }
}

@Composable
private fun Ready(text: String, known: Boolean = true) = Row(if (known) Modifier else Modifier.alpha(0f).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(Icons.Check, null, Modifier.size(20.dp), tint = LocalLook.current.main)
    Words(text, Type.strong, LocalLook.current.main)
}

/** Where a sign-in to Gemini stands. */
data class SignIn(val signedIn: Boolean = false, val installed: Boolean = false, val working: Boolean = false, val hasPage: Boolean = false, val error: String = "")

/** Signs in to Gemini on the user's own Google plan: open Google's page, copy its code, paste it here. */
@Composable
fun SignInPage(state: SignIn, onStart: () -> Unit, onStop: () -> Unit, onPage: () -> Unit, onCode: (String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    var code by remember { mutableStateOf("") }
    Column(modifier.padding(horizontal = 12.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) {
        PageTitle("Gemini", onBack)
        Words("Uses your own Google plan. It gets a task only after you tap Start.", color = look.soft, modifier = Modifier.padding(horizontal = 8.dp))
        Swap(state, key = { if (it.signedIn) 0 else if (it.hasPage) 1 else if (it.working) 2 else 3 }) { state -> when {
            state.signedIn -> Card { Words("You’re signed in.", Type.strong); Pill("Done", onBack, Modifier.fillMaxWidth()) }
            state.hasPage -> Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Card {
                    Words("First, sign in with Google and copy the code it shows.", Type.strong)
                    Pill("Open Google’s page", onPage, Modifier.fillMaxWidth())
                }
                Card {
                    Words("Then paste the code here.", Type.strong)
                    Field(code, { code = it }, "Code from Google", Modifier.fillMaxWidth())
                    Pill("Finish", { onCode(code); code = "" }, Modifier.fillMaxWidth(), Kind.SOFT, enabled = code.isNotBlank())
                    Words("The code works for about 5 minutes.", Type.small, look.soft)
                }
            }
            state.working -> Card {
                Waiting(if (state.installed) "Getting Google’s page…" else "Downloading Gemini’s tool, about 90 MB…")
                Pill("Stop", onStop, Modifier.fillMaxWidth(), Kind.SOFT)
            }
            else -> Card {
                if (state.error.isNotEmpty()) Words(state.error, color = look.bad)
                Words(if (state.installed) "Sign in with your Google account." else "Agent first downloads Gemini’s tool from Google, about 90 MB.")
                Pill(if (state.installed) "Sign in" else "Download and sign in", onStart, Modifier.fillMaxWidth())
            }
        } }
    }
}

/** Says [what] is being waited for. */
@Composable
fun Waiting(what: String) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
    Busy()
    Words(what, Type.strong, modifier = Modifier.weight(1f))
}
