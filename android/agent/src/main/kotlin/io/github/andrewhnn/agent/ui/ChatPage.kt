package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.chat.Talk
import io.github.andrewhnn.agent.chat.Turn
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Work
import kotlinx.coroutines.delay

/** What the user can do with a turn of a chat. */
interface TurnActions : TaskActions {
    /** A message for this chat. Agent finds out who answers it, also when it is asked again: only then does a private one stay on the phone. With [web] it is a web search. */
    fun send(text: String, web: Boolean)
    fun signIn()
    fun link(address: String)
    /** Stops reading an answer aloud. */
    fun hush()
}

interface ChatActions : TurnActions {
    fun speak(web: Boolean)
    fun stopAsking()
    /** Shows the steps of a task. */
    fun steps(turn: Turn)
    /** Begins an empty chat. The one before stays on the first page. */
    fun new()
    /** Forgets this chat. */
    fun drop()
}

/** One chat, or an empty one without a [talk]. Under each answer it says whether Google had the question. [now] is the task that runs or ran last. [onBack] is null beside the list on the big screen. [text] is what the user has typed so far, and [heard] the turn that is read aloud. */
@Composable
fun ChatPage(talk: Talk?, now: Work, on: ChatActions, onBack: (() -> Unit)?, text: String, onText: (String) -> Unit, modifier: Modifier = Modifier, heard: Long? = null) {
    val turns = talk?.turns.orEmpty()
    val list = rememberLazyListState()
    // The newest is at the bottom. Someone who scrolled up to read stays there while Gemini writes.
    var newest by remember { mutableStateOf(turns.lastOrNull()?.id) }
    LaunchedEffect(turns.lastOrNull()?.id) { if (newest == null) list.scrollToItem(0) else list.animateScrollToItem(0); newest = turns.lastOrNull()?.id }
    var sure by rememberSaveable(talk?.id) { mutableStateOf(false) }
    Column(modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(16.dp)) {
        PageTitle(if (sure) "Remove it?" else if (turns.isEmpty()) "New chat" else "Chat", onBack) {
            if (sure) {
                Pill("Keep", { sure = false }, kind = Kind.PAGE)
                Pill("Remove", on::drop, kind = Kind.SOFT)
            } else if (turns.isNotEmpty()) {
                RoundButton(Icons.Bin, "Remove this chat", { sure = true })
                // The list beside it has this button too.
                if (onBack != null) RoundButton(Icons.New, "New chat", on::new)
            }
        }
        Swap(turns.isEmpty(), Modifier.weight(1f)) { empty -> if (empty) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) { Hello(onText) }
        else LazyColumn(Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp)), list, PaddingValues(vertical = 8.dp), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.Bottom)) {
            // An answer that grows pushes the others up at once, without a movement of its own.
            items(turns.asReversed(), key = { it.id }) { TurnRow(it, now, on, Modifier.animateItem(placementSpec = null), on::steps, it.id == heard) }
        } }
        Composer(text, onText, "Ask or tell Agent", talk?.waiting == true, on::send, on::speak, on::stopAsking)
    }
}

/** Where the user types, with one button beside it: to speak, to send, or to stop what they are [waiting] for. The globe makes the next message a web search, spoken or typed. */
@Composable
fun Composer(text: String, onText: (String) -> Unit, hint: String, waiting: Boolean, onSend: (String, Boolean) -> Unit, onSpeak: (Boolean) -> Unit, onStop: () -> Unit, modifier: Modifier = Modifier) {
    // A tap on Stop that comes just too late must not start the microphone, which takes its place.
    var web by rememberSaveable { mutableStateOf(false) }
    var ending by remember { mutableStateOf(false) }
    LaunchedEffect(waiting) { if (waiting) ending = true else { delay(1_000); ending = false } }
    val send = { if (text.isNotBlank() && !waiting) { onSend(text.trim(), web); onText(""); web = false } }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        RoundButton(Icons.Web, "Search the web", { web = !web }, 64.dp, on = web)
        Field(text, onText, if (web) "Search the web" else hint, Modifier.weight(1f).heightIn(min = 64.dp), LocalLook.current.card, onDone = send)
        val (icon, label, act) = when {
            waiting || ending && text.isBlank() -> Triple(Icons.Stop, "Stop", { if (waiting) onStop() })
            text.isBlank() -> Triple(Icons.Mic, "Speak", { onSpeak(web); web = false })
            else -> Triple(Icons.Send, "Send", send)
        }
        RoundButton(icon, label, act, 64.dp, main = true)
    }
}

/** What the user asked, and what came of it. With [onSteps] a task shows the way to its steps. While it is [heard], the voice can be stopped. */
@Composable
fun TurnRow(turn: Turn, now: Work, on: TurnActions, modifier: Modifier = Modifier, onSteps: ((Turn) -> Unit)? = null, heard: Boolean = false) {
    val look = LocalLook.current
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxWidth().padding(start = 48.dp), Alignment.CenterEnd) {
            Box(Modifier.clip(RoundedCornerShape(24.dp, 24.dp, 6.dp, 24.dp)).background(look.tone).padding(horizontal = 18.dp, vertical = 12.dp)) {
                SelectionContainer { Words(turn.asked, color = look.onTone) }
            }
        }
        val work = turn.work
        when {
            work == null -> Gemini(turn, on)
            // Something in an app has its own card, with the buttons that fit how it stands.
            work.app.isNotEmpty() || work.outcome == null || work.outcome is Outcome.Question -> {
                val steps = onSteps?.takeIf { work.steps.isNotEmpty() }?.let { { it(turn) } }
                WorkCard(work, on, live = work == now, onClick = steps)
                if (work.options.isNotEmpty()) Options(work.options, if (work == now && work.outcome is Outcome.Question) ({ on.answer(work, it.pick, false) }) else null)
                if (steps != null && work.over) Group { Line("How I did it", icon = Icons.Pointer, onClick = steps) { Icon(Icons.Next, null, Modifier.size(18.dp), tint = look.soft) } }
            }
            else -> Column(Modifier.padding(horizontal = 8.dp), Arrangement.spacedBy(10.dp)) {
                SelectionContainer { Words(work.outcome.said(), color = if (work.outcome is Outcome.Failed && work.outcome != Outcome.STOPPED) look.bad else look.ink) }
                From(Icons.Phone, "On this phone")
                // What Agent made of a follow-up, so that a wrong guess shows.
                if (work.goal != turn.asked) Words("I took it as “${work.goal}”", Type.small, look.soft)
            }
        }
        if (heard) Pill("Stop reading", on::hush, Modifier.padding(horizontal = 8.dp), Kind.SOFT)
    }
}

@Composable
private fun Gemini(turn: Turn, on: TurnActions) {
    val look = LocalLook.current
    Column(Modifier.padding(horizontal = 8.dp).semantics { if (turn.done) liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(10.dp)) {
        if (turn.text.isNotEmpty()) SelectionContainer { Answer(turn.text) }
        if (!turn.done) From(null, if (turn.reading) "Reading what you said before, on this phone" else if (turn.looking && turn.searched || turn.web && turn.text.isEmpty()) "Gemini is searching the web" else if (turn.looking) "Gemini is looking it up" else if (turn.text.isEmpty()) "Gemini is thinking" else "Gemini is writing")
        else {
            Links(turn.text, onClick = on::link)
            turn.trouble?.let { why ->
                Words(why, Type.strong, if (why == "Stopped.") look.soft else look.bad)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (why.startsWith("Sign in")) Pill("Sign in", on::signIn)
                    Pill("Ask again", { on.send(turn.asked, turn.web) }, kind = Kind.SOFT)
                }
            }
            if (turn.text.isNotEmpty()) From(if (turn.searched) Icons.Web else Icons.Cloud, if (turn.searched) "Gemini, with a web search" else if (turn.web) "Gemini. I saw no web search" else "Gemini")
        }
    }
}

private val Markdown.Link.host get() = address.substringAfter("://").substringBefore('/').removePrefix("www.")

/** Who answered, or is about to, without an [icon]. */
@Composable
private fun From(icon: ImageVector?, who: String) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    val look = LocalLook.current
    if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = look.soft) else Busy(24.dp)
    Swap(who) { Words(it, Type.small, look.soft) }
}

/** The web pages that Gemini's [text] names, in rows of the colour [back]. */
@Composable
fun Links(text: String, back: Color = LocalLook.current.card, onClick: (String) -> Unit) {
    val links = remember(text) { Markdown.links(text) }
    if (links.isNotEmpty()) Group { for (l in links) Line(l.name.ifEmpty { l.host }, if (l.name.isEmpty()) "" else l.host, back = back, onClick = { onClick(l.address) }) { Icon(Icons.Next, null, Modifier.size(18.dp), tint = LocalLook.current.soft) } }
}

/** What Gemini wrote, with its headings, lists and bold words. Code stands on the colour [back]. */
@Composable
fun Answer(text: String, back: Color = LocalLook.current.card) {
    val look = LocalLook.current
    val blocks = remember(text) { Markdown.blocks(text) }
    val font = LocalTextStyle.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (b in blocks) when (b.kind) {
            Block.Kind.TEXT -> Text(b.text, style = font.merge(Type.body))
            Block.Kind.HEADING -> Text(b.text, Modifier.padding(top = 4.dp).semantics { heading() }, style = font.merge(Type.strong))
            Block.Kind.ITEM -> Row(Modifier.padding(start = (b.level * 16).dp), Arrangement.spacedBy(8.dp)) {
                Words(b.mark, Type.body, look.soft, Modifier.widthIn(min = 12.dp))
                Text(b.text, Modifier.weight(1f), style = font.merge(Type.body))
            }
            Block.Kind.CODE -> Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(back).padding(14.dp)) {
                Text(b.text, style = font.merge(Type.small).copy(fontFamily = FontFamily.Monospace))
            }
        }
    }
}

/** An empty chat says who gets what, before anything is sent. */
@Composable
private fun Hello(use: (String) -> Unit) {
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
    Group("Try one of these") {
        for ((ask, what) in listOf(
            "why does the sky turn red at sunset?" to "Gemini answers, and you can ask on",
            "ngày mai mình có lịch gì?" to "Read from your calendar, on this phone",
            "find a normal bike to school on Grab" to "Works in the app, and leaves the last tap to you",
        )) Line(ask, what, onClick = { use(ask) })
    }
}
