package io.github.andrewhnn.agent.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.chat.Talk
import io.github.andrewhnn.agent.chat.Turn
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Work
import io.github.andrewhnn.agent.task.watch.Watching
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What Agent's first page and the list of chats show. */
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
    /** Shows the list of chats. */
    fun chats()
    fun openWatch(watch: Watching)
    fun stopWatching()
    /** Ends the answer that Gemini is writing, in whichever chat it is. */
    fun stopGemini()
    fun recall()
    fun about()
    fun setup()
}

/** The first page: a place to ask, with what needs the user or runs above it. The chats are one tap away. [hour] is the hour of the day. */
@Composable
fun HomePage(home: Home, on: HomeActions, modifier: Modifier = Modifier, hour: Int = LocalTime.now().hour) {
    var text by rememberSaveable { mutableStateOf("") }
    Column(modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            RoundButton(Icons.List, "Chats", on::chats)
            RoundButton(Icons.Setup, "Setup", on::setup)
        }
        Greeting(hour, { text = it }, Modifier.weight(1f)) { Now(home, on) }
        Composer(text, { text = it }, "Ask or tell Agent", false, on::ask, on::speak, {})
    }
}

/** Says hello at the top, and offers two examples at the bottom, under what is going on [now]. A tap puts an example in the field. With little room it scrolls. */
@Composable
fun Greeting(hour: Int, use: (String) -> Unit, modifier: Modifier = Modifier, now: @Composable () -> Unit = {}) {
    val look = LocalLook.current
    BoxWithConstraints(modifier) {
        val high = maxHeight
        Column(Modifier.scrolls().padding(vertical = EDGE).heightIn(min = (high - EDGE * 2).coerceAtLeast(0.dp)), Arrangement.SpaceBetween) {
            Column(Modifier.padding(start = 8.dp, top = high / 10, bottom = 32.dp).appear(), Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Pointer, null, Modifier.size(32.dp), tint = look.main)
                Words((if (hour in 5..11) "Good morning." else if (hour in 12..17) "Good afternoon." else "Good evening.") + "\nWhat do you need?", Type.greeting, modifier = Modifier.semantics { heading() })
                Words("General questions go to Gemini, so Google gets those. It doesn’t get your calendar, photos or mails.", Type.small, look.soft)
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                now()
                Example("ngày mai mình có lịch gì?", Icons.Calendar, 1, use)
                Example("find a normal bike to school on Grab", Icons.App, 2, use)
            }
        }
    }
}

@Composable
private fun Example(ask: String, icon: ImageVector, index: Int, use: (String) -> Unit) {
    val look = LocalLook.current
    Row(
        Modifier.appear(index).clip(RoundedCornerShape(24.dp)).background(look.glass).clickable { use(ask) }.heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 12.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = look.main)
        Words(ask)
    }
}

/** The task that runs, the question that Gemini has, and the apps Agent looks at. */
@Composable
private fun Now(home: Home, on: HomeActions) {
    home.work?.let { WorkCard(it, on, onClick = on::showWork) }
    if (home.asking) Group { Line("Asking Gemini", "The answer appears in the chat", onClick = on::showAsking) { Pill("Stop", on::stopGemini, kind = Kind.SOFT) } }
    if (home.watching.isNotEmpty()) Watches(home.watching, on)
}

/** All chats, the newest first, and the way to the other pages. Beside an open chat, on the big screen, it also shows what is going on, and has no [onBack]. */
@Composable
fun ChatsPage(home: Home, on: HomeActions, onBack: (() -> Unit)?, modifier: Modifier = Modifier, today: LocalDate = LocalDate.now()) {
    val look = LocalLook.current
    Column(modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        PageTitle("Chats", onBack) { RoundButton(Icons.New, "New chat", on::new) }
        LazyColumn(Modifier.weight(1f).fading(), contentPadding = PaddingValues(vertical = EDGE)) {
            if (home.beside && (home.work != null || home.asking || home.watching.isNotEmpty())) item("now") { Column(Modifier.animateItem().padding(bottom = 28.dp), Arrangement.spacedBy(16.dp)) { Now(home, on) } }
            home.chats?.let { chats ->
                if (chats.isEmpty()) item("empty") { Words("Your chats will be here. They stay on this phone.", color = look.soft, modifier = Modifier.animateItem().padding(horizontal = 20.dp, vertical = 12.dp)) }
                itemsIndexed(chats, key = { _, t -> t.id }) { i, talk ->
                    val day = talk.touched.day()
                    val first = i == 0 || chats[i - 1].touched.day() != day
                    val last = i == chats.lastIndex || chats[i + 1].touched.day() != day
                    Column(Modifier.animateItem().then(if (i < 12) Modifier.appear(i) else Modifier)) {
                        if (first) Words(day.name(today), Type.small.copy(fontWeight = FontWeight.SemiBold), look.soft, Modifier.padding(start = 20.dp, top = if (i == 0) 0.dp else 28.dp, bottom = 10.dp).semantics { heading() })
                        ChatRow(talk, talk.id == home.selected, first, last) { on.show(talk) }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
            Way("Memory", Icons.Recall, on::recall)
            Way("About you", Icons.Person, on::about)
            Way("Setup", Icons.Setup, on::setup)
        }
    }
}

/** The way to another page, one of three side by side. */
@Composable
private fun RowScope.Way(name: String, icon: ImageVector, onClick: () -> Unit) {
    val look = LocalLook.current
    Column(
        Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(24.dp)).background(look.glass).clickable(role = Role.Button, onClick = onClick).heightIn(min = 76.dp).padding(horizontal = 8.dp, vertical = 14.dp),
        Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = look.main)
        Words(name, Type.small.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center))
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
    val back by animateColorAsState(if (selected) look.tone else look.glass, MaterialTheme.motionScheme.defaultEffectsSpec())
    Row(
        Modifier.padding(bottom = if (last) 0.dp else 2.dp).fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(back)
            .clickable(touch, LocalIndication.current, onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp),
        Arrangement.spacedBy(16.dp),
    ) {
        val soft = if (selected) look.onTone else look.soft
        if (turn.done) Icon(turn.icon(), null, Modifier.size(22.dp), tint = when {
            turn.stopped -> soft
            turn.failed -> look.bad
            selected -> look.onTone
            else -> look.main
        }) else Busy(22.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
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
private fun Watches(watching: List<Watching>, on: HomeActions) = Group("Watching") {
    for (w in watching) {
        val until = TIME.format(Instant.ofEpochMilli(w.endsAt).atZone(ZoneId.systemDefault()))
        if (w.found) Line("Found it in ${w.app}", w.goal, Icons.Eye, LocalLook.current.tone) { Pill("Open", { on.openWatch(w) }) }
        else Line(w.goal, "${w.app}, until $until", Icons.Eye)
    }
    Line("Only while the screen is on", "It never taps anything") { Pill(if (watching.size > 1) "Stop all" else "Stop", on::stopWatching, kind = Kind.SOFT) }
}

private val TIME = DateTimeFormatter.ofPattern("HH:mm")
private val DAY = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)
private fun Long.day(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDate()
private fun LocalDate.name(today: LocalDate) = if (this == today) "Today" else if (this == today.minusDays(1)) "Yesterday" else DAY.format(this)
