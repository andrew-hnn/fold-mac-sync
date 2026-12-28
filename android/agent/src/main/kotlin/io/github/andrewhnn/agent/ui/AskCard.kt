package io.github.andrewhnn.agent.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.task.Purpose
import kotlin.math.PI
import kotlin.math.sin

/** Where a spoken or typed request stands, before it becomes a task. */
sealed interface Asking {
    /** [level] is how loud it is now, from 0 to 1. */
    data class Listening(val level: Float = 0f) : Asking
    data object Thinking : Asking
    /** More than a simple command. [app] is the app it names, or null. [first] is true until a first task was given to Gemini. [here] is true when it stays on the phone, [local] when Gemma tries it there first, [calendar] when the answer is in the calendar, [photos] when it is in Google Photos, [memory] when it was on the screen, and [service] names the services that are asked. [choices] are the apps that can do it alike, when it names none. [simple] is true for a command that Agent does at once after the tap, and [kept] when it goes back to something that Gemini doesn't get. */
    data class Task(val text: String, val app: String?, val watch: Boolean = false, val first: Boolean = false, val here: Boolean = false, val local: Boolean = false, val calendar: Boolean = false, val photos: Boolean = false, val checking: Boolean = false,
        val choices: Pair<Purpose, List<String>>? = null, val service: String? = null, val finder: Boolean = false, val memory: Boolean = false,
        val simple: Boolean = false, val kept: Boolean = false) : Asking
    data class Done(val text: String, val did: String) : Asking
    /** Something is missing. [fix] is the button that helps, and [text] can be corrected. */
    data class Trouble(val text: String, val title: String, val why: String, val fix: String, val kind: Missing) : Asking
}

/** What [Asking.Trouble] is about. */
enum class Missing { WORDS, SPEECH, MIC, PERSON, SHIZUKU, PERMISSION, SIGN_IN }

interface AskActions {
    fun close()
    /** The user has finished speaking. */
    fun enough()
    fun speak()
    /** The words were corrected by hand. */
    fun edit(text: String)
    fun start()
    /** One of [Asking.Task.choices]. */
    fun choose(app: String)
    fun askGemini()
    fun fix(kind: Missing)
}

/** The card for a new request, at the bottom of whatever is on the screen. It grows and shrinks with what it asks. */
@Composable
fun AskCard(asking: Asking, on: AskActions, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp)).background(LocalLook.current.card).padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 20.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        Swap(asking, key = { it::class }) { Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(18.dp)) { Asked(it, on) } }
    }
}

@Composable
private fun Asked(asking: Asking, on: AskActions) {
    val look = LocalLook.current
    when (asking) {
        is Asking.Listening -> {
            Words("I’m listening", Type.heading, modifier = Modifier.semantics { heading() })
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RoundButton(Icons.Close, "Cancel", on::close, back = look.pane)
                Bars(asking.level, Modifier.weight(1f))
                RoundButton(Icons.Check, "Send now", on::enough, 56.dp, main = true)
            }
        }
        Asking.Thinking -> {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Busy(40.dp)
                Words("One moment", Type.heading, modifier = Modifier.semantics { heading() })
            }
            Pill("Cancel", on::close, Modifier.fillMaxWidth(), Kind.PLAIN)
        }
        is Asking.Task -> {
            Said(asking.text, on::edit)
            val choices = asking.choices
            when {
                choices != null -> {
                    Group(choices.first.question) { for (app in choices.second) Line(app, back = look.pane, onClick = { if (!asking.checking) on.choose(app) }) { Icon(Icons.Next, null, Modifier.size(18.dp), tint = look.soft) } }
                    Words(if (asking.here) "What the app shows stays on this phone." else if (asking.local) "I work in it on this phone first. Only if Gemini has to take over, Google gets the text on the app’s screens and your About you." else "Gemini works in it. Google gets the text on the app’s screens and your About you.", color = look.soft)
                }
                asking.simple -> Words("Is this what you mean? I do it on this phone when you tap Start.", color = look.soft)
                asking.memory -> Words("I look through what I remember of your screen. It stays on this phone.", color = look.soft)
                asking.service != null -> Words("I ask ${asking.service}. Gemma reads the answer on this phone." + if (asking.finder) " If no ready look-up fits, Google gets your question with the names taken out, never the answer." else "", color = look.soft)
                asking.calendar -> Words("I look in your calendar. What it says stays on this phone.", color = look.soft)
                asking.photos -> Words("I search in Google Photos and leave the results open for you. Google Photos gets the search, and nothing else goes to Google.", color = look.soft)
                asking.app == null && asking.kept -> Words("This goes back to something I did or answered on your phone, and Gemini doesn’t get that. Add an app’s name to work in it, or ask it as a new question.", color = look.soft)
                asking.app == null -> Words("I don’t see an app in this. Add its name to work in it, or ask Gemini. Google then gets this question.", color = look.soft)
                asking.here -> Words("Gemma does this one. What ${asking.app} shows stays on this phone." +
                    if (asking.watch) " Agent then watches ${asking.app} while the screen is on." else "", color = look.soft)
                asking.first -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Words((if (asking.local) "I work in ${asking.app} on this phone first. If I can’t find the way, Gemini takes over" else "Gemini does this one in ${asking.app}. It taps and types for you") + ", and you still place every order. ${if (asking.local) "Google then gets" else "Google gets"}:", color = look.soft)
                    Group {
                        Line("What you asked", back = look.pane)
                        Line("The text on ${asking.app}’s screens", "This can include your address", back = look.pane)
                        Line("Your About you", back = look.pane)
                    }
                }
                else -> Words((if (asking.local) "I try this on the phone first. Only if Gemini has to take over, Google gets the text" else "Gemini does this one. Google gets the text") + " on ${asking.app}’s screens, which can include your address, and your About you." +
                    if (asking.watch) " Agent then watches ${asking.app} while the screen is on." else "", color = look.soft)
            }
            Buttons {
                Pill("Cancel", on::close, Modifier.weight(1f), Kind.PLAIN)
                // A tap on an app starts it.
                if (choices != null) {} else if (asking.app == null && !asking.simple && !asking.calendar && !asking.memory && asking.service == null) Pill("Ask Gemini", on::askGemini, Modifier.weight(1f), enabled = !asking.checking && !asking.kept && asking.text.isNotBlank())
                else Pill(if (asking.checking) "Checking…" else "Start", on::start, Modifier.weight(1f), enabled = !asking.checking)
            }
        }
        is Asking.Done -> {
            Words(asking.text, Type.said)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Mark(36.dp)
                Words(asking.did, Type.strong, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill("Close", on::close, Modifier.weight(1f), Kind.PLAIN)
                RoundButton(Icons.Mic, "Say something else", on::speak, main = true)
            }
        }
        is Asking.Trouble -> {
            if (asking.text.isNotEmpty()) Said(asking.text, on::edit)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Words(asking.title, Type.heading, modifier = Modifier.semantics { heading() })
                Words(asking.why, color = look.soft)
            }
            Buttons {
                Pill("Not now", on::close, Modifier.weight(1f), Kind.PLAIN)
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

/** Moves with the user's voice, so they see that they are heard. A slow wave goes through it while nobody speaks. */
@Composable
private fun Bars(level: Float, modifier: Modifier) {
    val now by animateFloatAsState(level, MaterialTheme.motionScheme.fastSpatialSpec())
    val wave by round(1_600)
    val color = LocalLook.current.main
    Canvas(modifier.height(48.dp)) {
        val wide = 5.dp.toPx()
        val step = wide + 4.dp.toPx()
        val left = (size.width - step * BARS.size + 4.dp.toPx()) / 2
        BARS.forEachIndexed { i, tall ->
            val calm = (1 + sin(2 * PI * (wave - i / BARS.size.toFloat())).toFloat()) / 2
            val high = (6 + 6 * calm + 34 * tall * now.coerceIn(0f, 1f)).dp.toPx()
            drawRoundRect(color, Offset(left + i * step, (size.height - high) / 2), Size(wide, high), CornerRadius(wide / 2))
        }
    }
}

private val BARS = listOf(.3f, .5f, .8f, .6f, 1f, .75f, .45f, .9f, .65f, .35f, .55f, .8f, .4f, .25f)
