package io.github.andrewhnn.agent.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.task.Option
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Route
import io.github.andrewhnn.agent.task.Work

/** What the user can do with a task. */
interface TaskActions {
    fun stop()
    /** Brings the app that waits out of sight to the screen, or opens the app. */
    fun open(work: Work)
    /** The yes or no to [Work.ask]. */
    fun allow(yes: Boolean)
    /** Answers a [Outcome.Question]. Agent starts again with the answer. */
    fun answer(work: Work, answer: String, remember: Boolean)
    fun again(goal: String)
    /** Forgets the way that Agent took for [work], and does it again. */
    fun afresh(work: Work)
}

val Work.running get() = goal.isNotEmpty() && outcome == null
/** Nothing of it is left to do or to answer for Agent. */
val Work.over get() = outcome != null && ask == null && !parked

/** The outcome in the user's words: without what only code needs, and the button they have to tap themselves. */
fun Outcome.said() = text.removePrefix("I need you: ").removePrefix("Ready: ").removePrefix("Done: ").let { if (this is Outcome.HandOff) it.replace(LAST_TAP, "") else it }.trim()
private val LAST_TAP = Regex("\\s*Tap \"[^\"]*\" yourself\\.")

/** Run together for lists, because the first line of a long answer is often only its heading. */
fun Work.result(): String = outcome?.said().orEmpty().let { if (formatted) Markdown.plain(it) else it }.lines().map { it.trim().removePrefix("- ").removePrefix("• ") }.filter { it.isNotEmpty() }.joinToString(" · ").replace(": · ", ": ")

/** How a task stands. Without [live] it is an old one, and nothing waits for the user any more. */
@Composable
fun WorkCard(work: Work, on: TaskActions, modifier: Modifier = Modifier, live: Boolean = true, onClick: (() -> Unit)? = null) {
    Swap(work, modifier.semantics { liveRegion = LiveRegionMode.Polite }, { it.face(live) }) { Face(it, on, live, onClick) }
}

/** Which card [WorkCard] shows. Another one takes its place with a movement, and within one only the words change. */
private fun Work.face(live: Boolean) = when {
    ask != null -> 0
    outcome == null -> 1
    live && outcome is Outcome.HandOff && outcome.button.isNotEmpty() -> 2
    live && outcome is Outcome.Question -> 3
    else -> 4
}

@Composable
private fun Face(work: Work, on: TaskActions, live: Boolean, onClick: (() -> Unit)?) {
    val look = LocalLook.current
    val outcome = work.outcome
    val app = work.app.ifEmpty { "the app" }
    val ask = work.ask
    when {
        ask != null -> TurnCard("May I do this?", "Nothing happens until you say yes.") {
            Box(Modifier.fillMaxWidth().background(look.turnRow, RoundedCornerShape(16.dp)).padding(14.dp)) {
                SelectionContainer { Words(ask, Type.strong) }
            }
            Buttons {
                Pill("No", { on.allow(false) }, Modifier.weight(1f), Kind.GHOST)
                Pill("Yes", { on.allow(true) }, Modifier.weight(1f), Kind.TURN)
            }
        }
        outcome == null -> Card(onClick = onClick, onClickLabel = "Show the steps") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Mark(busy = true)
                Column(Modifier.weight(1f)) {
                    Words(when {
                        work.app.isEmpty() -> "Working"
                        work.route == Route.HIDDEN -> "Working in $app, out of sight"
                        else -> "Working in $app"
                    }, Type.strong)
                    Swap(work.plan.getOrNull(work.at - 1) ?: work.steps.lastOrNull() ?: "Starting") { Words(it, Type.small, look.soft) }
                }
                Pill("Stop", on::stop, kind = Kind.SOFT)
            }
            if (work.at > 0 && work.plan.isNotEmpty()) Progress(work.at, work.plan.size)
        }
        live && outcome is Outcome.HandOff && outcome.button.isNotEmpty() -> TurnCard("Your turn", outcome.said()) {
            Words("Check it in $app. The last tap is yours: “${outcome.button}”.", Type.body, look.onTurn)
            if (work.parked) Words("I keep it ready until you come back, for up to 2 hours.", Type.small, look.onTurn)
            Buttons {
                if (work.parked) Pill("Stop", on::stop, Modifier.weight(1f), Kind.GHOST)
                Pill("Open $app", { on.open(work) }, Modifier.weight(1f), Kind.TURN)
            }
        }
        live && outcome is Outcome.Question -> TurnCard("I need you", outcome.said()) {
            var answer by rememberSaveable(work.goal) { mutableStateOf("") }
            var remember by rememberSaveable(work.goal) { mutableStateOf(false) }
            Field(answer, { answer = it }, "Your answer", Modifier.fillMaxWidth(), look.card)
            Row(
                Modifier.fillMaxWidth().clickable { remember = !remember }.padding(vertical = 4.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Tick(remember)
                Words(outcome.place?.let { "Remember “$it” in About you" } ?: "Remember this in About you", modifier = Modifier.weight(1f))
            }
            Buttons {
                if (work.app.isNotEmpty()) Pill("Open $app", { on.open(work) }, Modifier.weight(1f), Kind.GHOST)
                Pill("Send", { on.answer(work, answer.trim(), remember) }, Modifier.weight(1f), Kind.TURN, enabled = answer.isNotBlank())
            }
        }
        else -> Card {
            if (work.formatted) {
                val browser = LocalUriHandler.current
                SelectionContainer { Answer(outcome.said(), look.pane) }
                // Without a browser there is nothing to open it with.
                Links(outcome.said(), look.pane) { runCatching { browser.openUri(it) } }
            } else SelectionContainer { Words(outcome.said()) }
            if (outcome is Outcome.HandOff && work.app.isNotEmpty()) Buttons {
                if (work.parked) Pill("Stop", on::stop, Modifier.weight(1f), Kind.PLAIN)
                Pill("Open $app", { on.open(work) }, Modifier.weight(1f))
            }
        }
    }
}

/** A tick box on the dark card. */
@Composable
private fun Tick(on: Boolean) {
    val look = LocalLook.current
    Checkbox(on, null, colors = CheckboxDefaults.colors(checkedColor = look.onTurn, uncheckedColor = look.turnSoft, checkmarkColor = look.turn))
}

/** What there was to choose from, the chosen one first. With [onPick] a tap on one that can be picked chooses it. */
@Composable
fun Options(options: List<Option>, onPick: ((Option) -> Unit)? = null) = Group(if (onPick != null && options.any { it.pick.isNotEmpty() }) "Tap the one you want" else "What I found") {
    for (o in options.sortedByDescending { it.chosen }) Line(o.name, o.detail, back = if (o.chosen) LocalLook.current.tone else LocalLook.current.card, onClick = onPick?.takeIf { o.pick.isNotEmpty() }?.let { { it(o) } }) {
        if (o.chosen) Icon(Icons.Check, "Chosen", tint = LocalLook.current.onTone)
    }
}

/** What Agent did, then the plan it works by, joined by a line. While the task runs, the steps still to come are empty circles. */
@Composable
fun Steps(work: Work) {
    val look = LocalLook.current
    val now = work.now()
    val lines = work.lines()
    Column(Modifier.padding(horizontal = 8.dp)) {
        lines.forEachIndexed { i, step ->
            val last = i == lines.lastIndex
            Row(Modifier.appear(i).height(IntrinsicSize.Min), Arrangement.spacedBy(14.dp)) {
                Box(Modifier.width(28.dp).fillMaxHeight(), Alignment.TopCenter) {
                    val done by animateColorAsState(if (i < now) look.main else look.line, MaterialTheme.motionScheme.slowEffectsSpec())
                    if (!last) Box(Modifier.padding(top = 28.dp).width(2.dp).fillMaxHeight().background(done))
                    Swap(i > now) { coming ->
                        if (coming) Box(Modifier.size(28.dp).padding(2.dp).border(2.dp, look.line, CircleShape))
                        else (i == now && work.running).let { Mark(28.dp, turn = it, busy = it) }
                    }
                }
                Words(
                    step, if (i == now && work.running) Type.strong else Type.body, if (i > now) look.soft else look.ink,
                    Modifier.weight(1f).padding(top = 3.dp, bottom = if (last) 0.dp else 18.dp),
                )
            }
        }
    }
}

/** A task that has ended shows only the part of its plan that it reached. */
private fun Work.lines() = if (plan.isEmpty()) steps else steps.take(1) + if (running) plan else plan.take(at)
private fun Work.now() = if (plan.isEmpty()) steps.lastIndex else at

/** A wave as far as the step that runs. */
@Composable
private fun Progress(at: Int, of: Int) {
    val far by animateFloatAsState((at - .5f) / of, MaterialTheme.motionScheme.slowSpatialSpec())
    LinearWavyProgressIndicator({ far.coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), LocalLook.current.main, LocalLook.current.tone)
}
