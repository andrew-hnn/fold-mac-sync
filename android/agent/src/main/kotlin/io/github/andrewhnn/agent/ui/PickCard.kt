package io.github.andrewhnn.agent.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A text that the user selected in another app, and what they can do with it. */
data class Picked(
    val text: String,
    /** The user is writing it themselves, so another wording can take its place. */
    val own: Boolean = false,
    /** The appointment and the address in it, or empty. */
    val event: String = "", val place: String = "",
    /** The ways to write it anew, and the one that was chosen. */
    val ways: List<String> = emptyList(), val way: String? = null,
    /** What was asked about it, or null. */
    val asked: String? = null,
    val answer: String = "", val working: Boolean = false, val looking: Boolean = false, val trouble: String? = null,
    /** Gemini takes no text as long as this. */
    val long: Boolean = false,
    /** It looks like a password, a code or a card, or comes from a private app. */
    val secret: Boolean = false,
)

interface PickActions {
    fun close()
    fun calendar()
    fun ride()
    fun ask(question: String)
    fun rewrite(way: String)
    fun stop()
    fun replace()
    fun copy()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PickCard(picked: Picked, on: PickActions, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    var question by rememberSaveable { mutableStateOf("") }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp)).background(look.card).animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Mark(36.dp)
            Words("“${picked.text.trim()}”", color = look.soft, maxLines = 2, modifier = Modifier.weight(1f))
            RoundButton(Icons.Close, "Close", on::close, back = look.pane)
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
            if (!picked.own && picked.asked == null) {
                if (picked.event.isNotEmpty()) Group { Line("Put it in the calendar", picked.event, Icons.Calendar, look.pane, on::calendar) }
                if (picked.place.isNotEmpty()) Group { Line("Find a ride there", picked.place, Icons.Bike, look.pane, on::ride) }
            }
            picked.asked?.let { Words(it, Type.strong, modifier = Modifier.padding(horizontal = 4.dp)) }
            if (picked.asked != null || picked.way != null) Column(Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                if (picked.answer.isNotEmpty()) SelectionContainer { if (picked.own) Words(picked.answer, Type.about) else Answer(picked.answer, look.pane) }
                else if (picked.working) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Busy()
                    Words(if (picked.looking) "Looking it up…" else if (picked.way != null) "Writing…" else "Thinking…", color = look.soft)
                }
                picked.trouble?.let { Words(it, color = look.bad) }
            }
        }
        if (picked.secret && picked.asked == null && picked.way == null) Words("Careful: this looks private, like a password, a code, a card or a banking app. Google gets it if you go on.", color = look.bad, modifier = Modifier.padding(horizontal = 4.dp))
        // They go to a second row when the user's font is large.
        if (picked.own) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (way in picked.ways) Pill(way, { on.rewrite(way) }, kind = if (way == picked.way) Kind.SOFT else Kind.PLAIN, enabled = !picked.working && !picked.long)
        } else if (picked.asked == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val send = { if (question.isNotBlank() && !picked.long) on.ask(question.trim()) }
            Field(question, { question = it }, "Ask about this text", Modifier.weight(1f), onDone = send)
            RoundButton(Icons.Send, "Ask", send, 56.dp, main = true)
        }
        Words(when {
            picked.long -> "This text is too long for Gemini. Select less of it."
            picked.asked != null || picked.way != null -> "By Gemini. Google gets only the text you selected" + if (picked.asked != null) " and your question." else "."
            picked.own -> "Gemini writes it. Google gets the text you selected, and nothing else on the page."
            else -> "When you ask, Google gets your question and the text you selected, and nothing else on the page."
        }, Type.small, look.soft, Modifier.padding(horizontal = 4.dp))
        if (picked.working) Pill("Stop", on::stop, Modifier.fillMaxWidth(), Kind.PLAIN)
        else if (picked.asked != null && picked.trouble != null) Pill("Ask again", { on.ask(picked.asked) }, Modifier.fillMaxWidth(), Kind.SOFT)
        else if (picked.answer.isNotEmpty() && picked.trouble == null) Buttons {
            Pill("Copy", on::copy, Modifier.weight(1f), if (picked.own) Kind.PLAIN else Kind.SOFT)
            if (picked.own) Pill("Replace", on::replace, Modifier.weight(1f))
        }
    }
}
