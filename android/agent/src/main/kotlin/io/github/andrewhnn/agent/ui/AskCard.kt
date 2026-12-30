package io.github.andrewhnn.agent.ui

import android.graphics.Bitmap
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.chat.Turn
import io.github.andrewhnn.agent.page.Viewed
import io.github.andrewhnn.agent.task.Purpose
import io.github.andrewhnn.agent.task.Work
import kotlinx.coroutines.launch

/** Where a spoken or typed request stands, before it becomes a task. */
sealed interface Asking {
    /** [level] is how loud it is now, from 0 to 1. */
    data class Listening(val level: Float = 0f) : Asking
    data object Thinking : Asking
    /** More than a simple command. [app] is the app it names, or null. [first] is true until a first task was given to Gemini. [here] is true when it stays on the phone, [local] when Gemma tries it there first, [calendar] when the answer is in the calendar, [photos] when it is in Google Photos, [memory] when it was on the screen, and [service] names the services that are asked. [choices] are the apps that can do it alike, when it names none. [simple] is true for a command that Agent does at once after the tap, and [kept] when it goes back to something that Gemini doesn't get. [search] is true when the web can be searched for it instead, [web] when that fits best, and [picked] when the user wanted that. */
    data class Task(val text: String, val app: String?, val watch: Boolean = false, val first: Boolean = false, val here: Boolean = false, val local: Boolean = false, val calendar: Boolean = false, val photos: Boolean = false, val checking: Boolean = false,
        val choices: Pair<Purpose, List<String>>? = null, val service: String? = null, val finder: Boolean = false, val memory: Boolean = false,
        val simple: Boolean = false, val kept: Boolean = false, val search: Boolean = false, val web: Boolean = false, val picked: Boolean = false, val page: Boolean = false, val picture: Boolean = false) : Asking
    /** Nothing is being asked. The chat above it shows what came of the last request, and the user can ask on. */
    data object Ready : Asking
    /** Something is missing. [fix] is the button that helps, and [text] can be corrected. */
    data class Trouble(val text: String, val title: String, val why: String, val fix: String, val kind: Missing) : Asking
}

/** What [Asking.Trouble] is about. */
enum class Missing { WORDS, SPEECH, MODEL, MIC, LINK, PERSON, SHIZUKU, PERMISSION, SIGN_IN, BUSY }

interface AskActions {
    @Composable fun PageChip() {}
    fun withoutPage() {}
    /** Takes back what is being asked, and closes the card when nothing else is on it. */
    fun close()
    /** Closes the card, and with it the chat. */
    fun quit()
    /** A message typed under the chat. With [web] it is a web search. */
    fun send(text: String, web: Boolean)
    /** Ends what the chat waits for. */
    fun stopAsking()
    /** Shows the chat on Agent's own page. */
    fun whole()
    /** The user has finished speaking. */
    fun enough()
    fun speak(web: Boolean)
    /** The words were corrected by hand. */
    fun edit(text: String)
    fun start()
    /** One of [Asking.Task.choices]. */
    fun choose(app: String)
    /** [shown] is what the card said when it was tapped. */
    fun askGemini(shown: Asking.Task)
    /** Gives it to Gemini as a web search. */
    fun searchWeb(shown: Asking.Task)
    fun fix(kind: Missing)
}

/** The card for a new request, at the bottom of whatever is on the screen. It grows and shrinks with what it asks. */
@Composable
fun AskCard(asking: Asking, on: AskActions, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Swap(asking, key = { it::class }) { Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp)) { Asked(it, on) } }
    }
}

/**
 * The chat over another app, from when the user calls Agent up until they close it. It begins as an [AskCard], and once there are [turns] the next
 * request stands under them. [now] is the task that runs or ran last, and [heard] the turn that is read aloud.
 */
@Composable
fun ChatCard(turns: List<Turn>, now: Work, asking: Asking, on: AskActions, turn: TurnActions, modifier: Modifier = Modifier, heard: Long? = null) {
    if (turns.isEmpty()) return AskCard(if (asking == Asking.Ready) Asking.Thinking else asking, on, modifier)
    val list = rememberLazyListState()
    LaunchedEffect(turns.last().id) { list.animateScrollToItem(0) }
    Column(modifier.fillMaxWidth().animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())) {
        Row(Modifier.align(Alignment.End).padding(bottom = 20.dp), Arrangement.spacedBy(8.dp)) {
            RoundButton(Icons.Whole, "Open this chat in Agent", on::whole)
            RoundButton(Icons.Close, "Close", on::quit)
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 460.dp).fading(), list, contentPadding = PaddingValues(vertical = EDGE), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.Bottom)) {
            items(turns.asReversed(), key = { it.id }) { TurnRow(it, now, turn, Modifier.animateItem(placementSpec = null), heard = it.id == heard) }
        }
        // With the free edge of the list this makes 24 dp.
        Swap(asking, Modifier.padding(top = 8.dp), key = { it::class }) { step ->
            if (step == Asking.Ready) {
                var text by rememberSaveable { mutableStateOf("") }
                Column { on.PageChip(); Composer(text, { text = it }, "Ask on", turns.any { !it.done && it.work == null }, on::send, on::speak, on::stopAsking) }
            } else AskCard(step, on)
        }
    }
}

/** What the card says. It scrolls when there is little room, as over the keyboard, so that the buttons below it stay on the screen. */
@Composable
private fun ColumnScope.Told(scroll: ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.weight(1f, fill = false).verticalScroll(scroll), Arrangement.spacedBy(20.dp), content = content)

@Composable
private fun ColumnScope.Asked(asking: Asking, on: AskActions) {
    val look = LocalLook.current
    when (asking) {
        is Asking.Listening -> {
            Words("I’m listening", Type.lead.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center), modifier = Modifier.fillMaxWidth().semantics { heading() })
            on.PageChip()
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(Icons.Close, "Cancel", on::close, back = Color.Transparent)
                Squiggle(Modifier.weight(1f), asking.level)
                RoundButton(Icons.Check, "Send now", on::enough, 56.dp, main = true)
            }
        }
        Asking.Thinking -> {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Words("One moment", Type.heading, modifier = Modifier.semantics { heading() })
                Squiggle(Modifier.width(120.dp))
            }
            Pill("Cancel", on::close, Modifier.fillMaxWidth(), Kind.PAGE)
        }
        is Asking.Task -> {
            val choices = asking.choices
            val scroll = rememberScrollState()
            val scope = rememberCoroutineScope()
            // With little room the picture can reach below the edge. It only goes once the user could see all of it.
            var seen by remember(asking.picture) { mutableStateOf(!asking.picture) }
            val viewed = remember(asking.picture) { Viewed() }
            var end by remember { mutableIntStateOf(0) }
            Told(scroll) {
                Box(Modifier.onGloballyPositioned {
                    end = it.size.height
                    val shown = it.boundsInWindow()
                    val top = it.positionInWindow().y
                    if (viewed.show(shown.top - top, shown.bottom - top, end)) seen = true
                }) { on.PageChip() }
                Said(asking.text, on::edit)
                when {
                    asking.page || asking.picture -> Unit
                    choices != null -> {
                        Group(choices.first.question) { for (app in choices.second) Line(app, back = look.glass, onClick = { if (!asking.checking) on.choose(app) }) { Icon(Icons.Next, null, Modifier.size(18.dp), tint = look.soft) } }
                        Words(if (asking.here) "What the app shows stays on this phone." else if (asking.local) "I work in it on this phone first. Only if Gemini has to take over, Google gets the text on the app’s screens and your About you." else "Gemini works in it. Google gets the text on the app’s screens and your About you.", color = look.soft)
                    }
                    asking.simple -> Words("Is this what you mean? I do it on this phone when you tap Start.", color = look.soft)
                    asking.memory -> Words("I look through what I remember of your screen. It stays on this phone.", color = look.soft)
                    asking.service != null -> Words("I ask ${asking.service}. Gemma reads the answer on this phone." + if (asking.finder) " If no ready look-up fits, Google gets your question with the names taken out, never the answer." else "", color = look.soft)
                    asking.calendar -> Words("I look in your calendar. What it says stays on this phone.", color = look.soft)
                    asking.photos -> Words("I search in Google Photos and leave the results open for you. Google Photos gets the search, and nothing else goes to Google.", color = look.soft)
                    asking.app == null && asking.kept -> Words("This goes back to something I did or answered on your phone, and Gemini doesn’t get that. Add an app’s name to work in it, or ask it as a new question.", color = look.soft)
                    asking.app == null && asking.web -> Words("Gemini searches the web for this. Google gets this question.", color = look.soft)
                    asking.app == null -> Words("I don’t see an app in this. Add its name to work in it, ask Gemini, or search the web. Google then gets this question.", color = look.soft)
                    asking.here -> Words("Gemma does this one. What ${asking.app} shows stays on this phone." +
                        if (asking.watch) " Agent then watches ${asking.app} while the screen is on." else "", color = look.soft)
                    asking.first -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Words((if (asking.local) "I work in ${asking.app} on this phone first. If I can’t find the way, Gemini takes over" else "Gemini does this one in ${asking.app}. It taps and types for you") + ", and you still place every order. ${if (asking.local) "Google then gets" else "Google gets"}:", color = look.soft)
                        Group {
                            Line("What you asked", back = look.glass)
                            Line("The text on ${asking.app}’s screens", "This can include your address", back = look.glass)
                            Line("Your About you", back = look.glass)
                        }
                    }
                    else -> Words((if (asking.local) "I try this on the phone first. Only if Gemini has to take over, Google gets the text" else "Gemini does this one. Google gets the text") + " on ${asking.app}’s screens, which can include your address, and your About you." +
                        if (asking.watch) " Agent then watches ${asking.app} while the screen is on." else "", color = look.soft)
                }
            }
            // Neither the phone nor an app does it.
            val general = choices == null && asking.app == null && !asking.simple && !asking.calendar && !asking.memory && asking.service == null
            val ready = !asking.checking && asking.text.isNotBlank()
            val sends = ready && seen
            // The other way stands above the one that fits best.
            val searches = asking.search && (asking.picked || general && asking.web)
            if (asking.search && !general) Words("A web search gets the words above, and nothing from your phone.", Type.small, look.soft)
            if (asking.page || asking.picture) Pill(if (asking.picture) "Ask with just the question" else "Ask without the page", on::withoutPage, Modifier.fillMaxWidth(), Kind.SOFT, ready)
            if (searches) { if (general) Pill("Ask without a search", { on.askGemini(asking) }, Modifier.fillMaxWidth(), Kind.SOFT, sends) else if (choices == null) Pill("Start on this phone", on::start, Modifier.fillMaxWidth(), Kind.SOFT, ready) }
            else if (asking.search) Pill(if (general) "Search the web" else "Search the web instead", { on.searchWeb(asking) }, Modifier.fillMaxWidth(), Kind.SOFT, sends)
            Buttons {
                Pill("Cancel", on::close, Modifier.weight(1f), Kind.PAGE)
                // A tap on an app starts it.
                if (!seen) Pill("See the picture", { scope.launch { scroll.animateScrollTo(minOf(viewed.to.toInt(), end - scroll.viewportSize).coerceAtLeast(0)) } }, Modifier.weight(1f))
                else if (searches) Pill("Search the web", { on.searchWeb(asking) }, Modifier.weight(1f), enabled = ready)
                else if (choices != null) {} else if (general) Pill("Ask Gemini", { on.askGemini(asking) }, Modifier.weight(1f), enabled = ready && !asking.kept)
                else Pill(if (asking.checking) "Checking…" else "Start", on::start, Modifier.weight(1f), enabled = !asking.checking)
            }
        }
        // Only under a chat, where a field takes its place.
        Asking.Ready -> {}
        is Asking.Trouble -> {
            Told {
                if (asking.text.isNotEmpty()) Said(asking.text, on::edit)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Words(asking.title, Type.heading, modifier = Modifier.semantics { heading() })
                    Words(asking.why, color = look.soft)
                }
            }
            Buttons {
                Pill("Not now", on::close, Modifier.weight(1f), Kind.PAGE)
                Pill(asking.fix, { on.fix(asking.kind) }, Modifier.weight(1f))
            }
        }
    }
}

/** The request as Agent heard it. A tap puts the cursor in it, to correct a word. */
@Composable
private fun Said(text: String, onText: (String) -> Unit) {
    val look = LocalLook.current
    BasicTextField(
        text, onText, Modifier.fillMaxWidth().semantics { contentDescription = "What I heard. Edit to correct it." },
        textStyle = LocalTextStyle.current.merge(Type.said).copy(color = look.ink), cursorBrush = SolidColor(look.main), maxLines = 6,
    )
}

@Composable
fun PageChip(label: String?, web: Boolean, phone: Boolean, chosen: Boolean, image: Bitmap?, selected: Boolean, togglePicture: () -> Unit, tap: () -> Unit) {
    val what = if (web) "page" else "screen"
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (label != null && !(phone && selected)) {
                val description = if (chosen) "Leave this page out" else "$label · Ask about this $what"
                Pill((if (image == null) "$label · Ask about this $what" else "Page text") + if (chosen) "  ×" else "",
                    tap, Modifier.semantics { contentDescription = description }, if (chosen) Kind.MAIN else Kind.SOFT)
            }
            if (image != null) Pill(if (selected) "Picture  ×" else "Picture", togglePicture, kind = if (selected) Kind.MAIN else Kind.SOFT)
        }
        if (image != null && selected) {
            Words(if (chosen) "Google gets your question, the page text and this picture." else "Google gets your question and this picture.", Type.small)
            Image(image.asImageBitmap(), "Picture of your screen", Modifier.fillMaxWidth().heightIn(max = 220.dp))
        } else if (label != null) {
            Words(if (phone) "The text stays on this phone." else if (chosen) "Google gets the page with your question." else "Tap to include the text of this page for Gemini.", Type.small)
        }
    }
}
