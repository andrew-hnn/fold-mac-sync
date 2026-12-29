package io.github.andrewhnn.agent.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.chat.Talk
import io.github.andrewhnn.agent.chat.Turn
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Work
import io.github.andrewhnn.agent.task.watch.Watching
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What Agent's first page shows. */
data class Home(
    /** The task that runs or waits for the user, or null. */
    val work: Work? = null,
    /** A question that Gemini is answering. */
    val asking: Boolean = false,
    val watching: List<Watching> = emptyList(),
    /** The one used last first. Null while they load. */
    val chats: List<Talk>? = null,
    /** On the big screen the open chat is beside the list, and has the field for the next message. */
    val beside: Boolean = false,
    val selected: Long? = null,
)

interface HomeActions : TaskActions {
    /** A request that was typed. It begins a new chat. With [web] it is a web search. */
    fun ask(text: String, web: Boolean)
    /** Listens for the first request of a new chat. */
    fun speak(web: Boolean)
    /** Opens the chat with the task that runs. */
    fun showWork()
    /** Opens the chat that waits for Gemini. */
    fun showAsking()
    fun show(talk: Talk)
    fun new()
    fun openWatch(watch: Watching)
    fun stopWatching()
    /** Ends the answer that Gemini is writing, in whichever chat it is. */
    fun stopGemini()
    fun recall()
    fun about()
    fun setup()
}

/** The first page: what needs the user, a place to begin a new chat, and the chats before. */
@Composable
fun HomePage(home: Home, on: HomeActions, modifier: Modifier = Modifier, today: LocalDate = LocalDate.now()) {
    val look = LocalLook.current
    var text by rememberSaveable { mutableStateOf("") }
    Column(modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(16.dp)) {
        PageTitle("Chats") {
            RoundButton(Icons.Recall, "Memory", on::recall)
            RoundButton(Icons.Person, "About you", on::about)
            RoundButton(Icons.Setup, "Setup", on::setup)
            if (home.beside) RoundButton(Icons.New, "New chat", on::new)
        }
        LazyColumn(Modifier.weight(1f).clip(RoundedCornerShape(24.dp)), contentPadding = PaddingValues(bottom = 8.dp)) {
            home.work?.let { item("work") { WorkCard(it, on, Modifier.animateItem().padding(bottom = 16.dp), onClick = on::showWork) } }
            if (home.asking) item("asking") {
                Group(modifier = Modifier.animateItem().padding(bottom = 16.dp)) { Line("Asking Gemini", "The answer appears in the chat", onClick = on::showAsking) { Busy(); Pill("Stop", on::stopGemini, kind = Kind.SOFT) } }
            }
            if (home.watching.isNotEmpty()) item("watching") { Watches(home.watching, on, Modifier.animateItem()) }
            home.chats?.let { chats ->
                if (chats.isEmpty() && !home.beside) item("empty") { Examples(Modifier.animateItem().appear()) { text = it } }
                itemsIndexed(chats, key = { _, t -> t.id }) { i, talk ->
                    val day = talk.touched.day()
                    val first = i == 0 || chats[i - 1].touched.day() != day
                    val last = i == chats.lastIndex || chats[i + 1].touched.day() != day
                    Column(Modifier.animateItem().then(if (i < 12) Modifier.appear(i) else Modifier)) {
                        if (first) Words(day.name(today), Type.strong, look.soft, Modifier.padding(start = 16.dp, top = if (i == 0) 0.dp else 20.dp, bottom = 6.dp))
                        ChatRow(talk, talk.id == home.selected, first, last) { on.show(talk) }
                    }
                }
            }
        }
        if (!home.beside) Composer(text, { text = it }, "Ask or tell Agent", false, on::ask, on::speak, {})
    }
}

/** A chat by its first request, with what came of the last one. */
@Composable
private fun ChatRow(talk: Talk, selected: Boolean, first: Boolean, last: Boolean, onClick: () -> Unit) {
    val look = LocalLook.current
    val turn = talk.turns.last()
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val top = corner(first || selected || pressed)
    val bottom = corner(last || selected || pressed)
    val back by animateColorAsState(if (selected) look.tone else look.card, MaterialTheme.motionScheme.defaultEffectsSpec())
    Row(
        Modifier.padding(bottom = if (last) 0.dp else 2.dp).fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(back)
            .clickable(touch, LocalIndication.current, onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        val soft = if (selected) look.onTone else look.soft
        if (turn.done) Icon(turn.icon(), null, Modifier.size(22.dp), tint = when {
            turn.stopped -> soft
            turn.failed -> look.bad
            selected -> look.onTone
            else -> look.main
        }) else Busy(22.dp)
        Column(Modifier.weight(1f)) {
            Words(talk.turns.first().asked, Type.strong, maxLines = 2)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Words(turn.result(), Type.small, soft, Modifier.weight(1f), maxLines = 2)
                Words(TIME.format(Instant.ofEpochMilli(talk.touched).atZone(ZoneId.systemDefault())), Type.small, soft)
            }
            if (talk.turns.size > 1) Words("${talk.turns.size} requests", Type.small, soft)
        }
    }
}

private val Turn.stopped get() = work?.outcome == Outcome.STOPPED || trouble == Outcome.STOPPED.text
private val Turn.failed get() = work?.outcome is Outcome.Failed || work == null && trouble != null
private fun Turn.result() = when {
    work != null -> work.result().ifEmpty { "Working" }
    text.isNotEmpty() -> Markdown.plain(text).lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · ")
    else -> trouble ?: if (web && !reading) "Gemini is searching the web" else "Gemini is thinking"
}
private fun Turn.icon(): ImageVector = when {
    stopped -> Icons.Stop
    failed -> Icons.Alert
    work == null -> Icons.Chat
    work.outcome is Outcome.HandOff -> Icons.Pointer
    work.outcome is Outcome.Question -> Icons.Person
    else -> Icons.Check
}

/** The apps Agent looks at for the user. */
@Composable
private fun Watches(watching: List<Watching>, on: HomeActions, modifier: Modifier) = Group("Watching", modifier.padding(bottom = 16.dp)) {
    for (w in watching) {
        val until = TIME.format(Instant.ofEpochMilli(w.endsAt).atZone(ZoneId.systemDefault()))
        if (w.found) Line("Found it in ${w.app}", w.goal, Icons.Eye, LocalLook.current.tone) { Pill("Open", { on.openWatch(w) }) }
        else Line(w.goal, "${w.app}, until $until", Icons.Eye)
    }
    Line("Only while the screen is on", "It never taps anything") { Pill(if (watching.size > 1) "Stop all" else "Stop", on::stopWatching, kind = Kind.SOFT) }
}

/** Shown before anything was asked. A tap puts the example in the field. */
@Composable
private fun Examples(modifier: Modifier, use: (String) -> Unit) = Group("Try one of these", modifier) {
    for ((ask, what) in listOf(
        "mở Spotify" to "Opens an app",
        "hẹn giờ 20 phút" to "Sets a timer or an alarm",
        "find a normal bike to school on Grab" to "Works in the app, and leaves the last tap to you",
        "báo cho tôi khi xe máy về nhà trên Grab dưới 45k" to "Watches an app for a change",
    )) Line(ask, what, onClick = { use(ask) })
}

private val TIME = DateTimeFormatter.ofPattern("HH:mm")
private val DAY = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)
private fun Long.day(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDate()
private fun LocalDate.name(today: LocalDate) = if (this == today) "Today" else if (this == today.minusDays(1)) "Yesterday" else DAY.format(this)
