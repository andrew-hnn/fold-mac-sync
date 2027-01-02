package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
    /** The small model that Agent's own questions need. Null where the build for the NPU does them. */
    val small: Boolean? = null,
    val smallNews: String = "",
    val assistant: Boolean = false,
    val screenText: Boolean = true, val blockedText: Boolean = false,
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
    fun small()
    fun assistant()
    fun screenText(on: Boolean) {}
    fun wake(on: Boolean)
    fun names(on: Boolean)
    fun clearHistory()
    fun tests()
    fun services()
    fun suggest()
}

/** The parts of Setup that have their own page here. */
enum class SetupPart(val title: String) {
    SPEECH("Speaking and listening"), ACCESS("What Agent may use"), APPS("Working in apps"), KEY("Side key and “Okay Agent”"), PHONE("This phone")
}

/** The first thing still needed and the way to each setting. */
@Composable
fun SetupPage(setup: Setup, on: SetupActions, open: (SetupPart) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        PageTitle("Setup", onBack)
        Column(Modifier.weight(1f).scrolls().padding(vertical = EDGE), Arrangement.spacedBy(12.dp)) {
            val speechFirst = setup.mic && setup.vietnamese == false && setup.english == false
            when {
                !setup.mic -> AlmostReady("Allow the microphone so Agent can hear you.", "Allow microphone", on::mic)
                speechFirst -> AlmostReady("Download Vietnamese so Agent can turn your speech into text.", "Download Vietnamese", on::vietnamese, setup.speechNews)
                !setup.shizukuRuns -> AlmostReady("Start Shizuku so Agent can control the screen.", "Open Shizuku", on::screenControl)
                !setup.screenControl -> AlmostReady("Allow screen control so Agent can tap and type in apps for you.", "Allow screen control", on::screenControl)
                !setup.gemini -> AlmostReady("Sign in to Gemini so Agent can work in apps for you.", if (setup.geminiBusy) "Continue" else "Sign in", on::gemini)
                !setup.contacts -> AlmostReady("Allow contacts, so Agent knows who to call. Names stay on this phone.", "Allow contacts", on::contacts)
                !setup.calendar -> AlmostReady("Allow the calendar so Agent can answer questions about your day. It’s only read, on this phone.", "Allow calendar", on::calendar)
                !setup.notifications -> AlmostReady("Allow notifications so you can see Agent’s steps and stop it.", "Allow notifications", on::notifications)
            }
            Group {
                val speech = if (!speechFirst && setup.vietnamese != true && setup.speechNews.isNotEmpty()) setup.speechNews else setup.speechSummary()
                val allowed = listOfNotNull("microphone".takeIf { setup.mic }, "contacts".takeIf { setup.contacts }, "calendar".takeIf { setup.calendar }, "notifications".takeIf { setup.notifications })
                    .joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { "Nothing is allowed yet" }
                val control = if (!setup.shizukuRuns) "Shizuku off" else if (setup.screenControl) "Screen control on" else "Screen control off"
                val gemini = if (setup.gemini) "Gemini signed in" else "Gemini signed out"
                val key = when {
                    !setup.assistant -> "Agent isn’t the assistant"
                    !setup.mic -> "Side key on, microphone off"
                    setup.wake -> "Side key and wake words on"
                    else -> "Side key on, “Okay Agent” off"
                }
                val services = setup.services.joinToString(", ").ifEmpty { "Ask Springboard, Notion and others directly, over MCP" }
                val phone = if (setup.history) "Lock screen, Gemma, chats, tests" else "Lock screen, Gemma, tests"
                SetupLink(SetupPart.SPEECH.title, speech, Icons.Mic) { open(SetupPart.SPEECH) }
                SetupLink(SetupPart.ACCESS.title, allowed, Icons.Lock) { open(SetupPart.ACCESS) }
                SetupLink(SetupPart.APPS.title, "$control, $gemini", Icons.App) { open(SetupPart.APPS) }
                SetupLink(SetupPart.KEY.title, key, Icons.Side) { open(SetupPart.KEY) }
                SetupLink("In other apps", "Suggestions, call card, “Ask Agent” on text", Icons.Text, on::suggest)
                SetupLink("Services", services, Icons.Plug, on::services)
                SetupLink(SetupPart.PHONE.title, phone, Icons.Phone) { open(SetupPart.PHONE) }
            }
        }
    }
}

/** Only languages that are both chosen and available can be used. */
private fun Setup.speechSummary(): String {
    if (vietnamese == null || english == null) return "Checking languages…"
    if (!vietnamese && !english) return "Speech needs a download"
    val vi = vietnamese && "vi" in speaks
    val en = english && "en" in speaks
    val languages = when {
        vi && en -> "Vietnamese and English"
        vi -> "Vietnamese"
        en -> "English"
        else -> return "Choose a language"
    }
    return if (voice == true && !voiceBusy && !silent && aloud in 0..1) "$languages, read aloud" else languages
}

/** One step the user can take without opening a settings page. */
@Composable
private fun AlmostReady(why: String, button: String, onClick: () -> Unit, news: String = "") {
    val look = LocalLook.current
    Column(Modifier.fillMaxWidth().background(look.panel, RoundedCornerShape(28.dp)).padding(24.dp), Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Words("Almost ready", Type.heading, look.onGlow, Modifier.semantics { heading() })
            Words(why, color = look.onGlow)
            if (news.isNotEmpty()) Words(news, color = look.onGlow)
        }
        Pill(button, onClick, kind = Kind.PAGE)
    }
}

/** A summary that opens the page where the user can change it. */
@Composable
private fun SetupLink(title: String, detail: String, icon: ImageVector, onClick: () -> Unit) =
    Line(title, detail, icon, onClick = onClick) { Icon(Icons.Next, null, Modifier.size(22.dp), tint = LocalLook.current.soft) }

/** The settings for one part of Setup. */
@Composable
fun SetupPartPage(part: SetupPart, setup: Setup, on: SetupActions, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        PageTitle(part.title, onBack)
        Column(Modifier.weight(1f).scrolls().padding(vertical = EDGE), Arrangement.spacedBy(28.dp)) {
            when (part) {
                SetupPart.SPEECH -> {
                    Group {
                        Line("Vietnamese", setup.speechNews.ifEmpty { "Speech to text on this phone" }) { if (setup.vietnamese != false) Speaks("vi", setup, on) else State(false, "Ready", "Download", on::vietnamese) }
                        Line("English", if (setup.english == false) "Download it in Android’s speech settings" else "Speech to text on this phone") { if (setup.english != false) Speaks("en", setup, on) }
                        Line("Your words", "Your own names for the phone’s settings", onClick = on::words) { Icon(Icons.Next, null, Modifier.size(22.dp), tint = LocalLook.current.soft) }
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
                }
                SetupPart.ACCESS -> {
                    Group {
                        Line("Microphone", if (setup.wake) "Listens for “Okay Agent” while the phone is unlocked" else "Listens only when you ask") { State(setup.mic, "On", "Allow", on::mic) }
                        Line("Contacts", "So it knows who you mean. Names stay on this phone.") { State(setup.contacts, "On", "Allow", on::contacts) }
                        Line("Calendar", "Answers questions about your day, and finds the place of an event. It’s only read, on this phone.") { State(setup.calendar, "On", "Allow", on::calendar) }
                        Line("Notifications", "Show the steps and a Stop button") { State(setup.notifications, "On", "Allow", on::notifications) }
                    }
                    WhoGetsWhat()
                }
                SetupPart.APPS -> {
                    Group {
                        Line("Screen control", if (setup.shizukuRuns) "Uses Shizuku" else "Start Shizuku first. A restart of the phone turns it off.") {
                            State(setup.screenControl, "On", if (setup.shizukuRuns) "Allow" else "Open", on::screenControl)
                        }
                        Line("Gemini", "Works in the app for you. Google gets the text on that app’s screens, which can include your address.") {
                            State(setup.gemini, "Signed in", if (setup.geminiBusy) "Continue" else "Sign in", on::gemini)
                        }
                        Line("Work out of sight", "Shows the app when it’s ready for you") { Toggle(setup.hidden, on::hidden) }
                    }
                    if (setup.players.size > 1) Group("Playing music") {
                        setup.players.forEachIndexed { i, title ->
                            Line(title, if (setup.player == i) "Plays when you name no app" else "", onClick = { on.player(i) }, selected = setup.player == i) { if (setup.player == i) Icon(Icons.Check, null, Modifier.size(22.dp), tint = LocalLook.current.main) }
                        }
                    }
                }
                SetupPart.KEY -> Group {
                    Line("Assistant app", "Hold the side key to talk to Agent, over any app. It takes Gemini’s place there.") { State(setup.assistant, "On", "Choose", on::assistant) }
                    Line("Use what’s on the screen", "When you call up Agent, it can read the page. After a tap, Google can get the text and a picture of the screen. For pictures, turn on “Use screenshot” in Android’s assistant settings.") { Toggle(setup.screenText, on::screenText) }
                    if (setup.blockedText) Line("Use text from screen", "Android has this turned off.") { State(false, "On", "Settings", on::assistant) }
                    Line("“Okay Agent”", if (setup.assistant) "Or “Hello Agent”. Listens while the phone is unlocked, with the green microphone dot, and uses some battery." else "Choose Agent as the assistant app first") {
                        if (setup.assistant) Toggle(setup.wake, on::wake)
                    }
                }
                SetupPart.PHONE -> {
                    Group("Lock screen") {
                        Line("Show names and places", if (!setup.calendar) "For Agent’s “Next event” widget. Allow the calendar first." else if (setup.names) "Anyone who sees your lock screen can read them" else "“Next event” only says “Class”, “Meeting” or “Event”, and when") {
                            if (setup.calendar) Toggle(setup.names, on::names)
                        }
                    }
                    Group {
                        setup.small?.let { small ->
                            Line("Gemma for your questions", setup.smallNews.ifEmpty { "2.6 GB. Reads your mails, events and pages on this phone." }) { State(small.takeIf { setup.smallNews.isEmpty() }, "Ready", "Download", on::small) }
                        }
                        Line(if (setup.small == null) "Gemma on this phone" else "Gemma for recaps", setup.modelNews.ifEmpty { "3.5 GB. For recaps, and for watching an app without Gemini." }) { State(setup.model.takeIf { setup.modelNews.isEmpty() }, "Ready", "Download", on::model) }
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
    }
}

/** What stays on this phone and what goes to Google. */
@Composable
private fun WhoGetsWhat() {
    Card {
        for ((icon, what) in listOf(
            Icons.Cloud to "Gemini answers general questions, so Google gets those messages.",
            Icons.Web to "It searches the web for news, prices, the weather and opening hours. For anything else, tap the globe first.",
            Icons.Phone to "Agent itself does timers and calls, and looks in your calendar, photos and mails. Gemini doesn’t get those.",
            Icons.Chat to "Ask on with “and tomorrow?” or “turn it off again”. Each time you call Agent up, a new chat begins, and it lasts until you close it.",
        )) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, Modifier.size(22.dp), tint = LocalLook.current.main)
            Words(what, modifier = Modifier.weight(1f))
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
    Column(modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(20.dp)) {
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
