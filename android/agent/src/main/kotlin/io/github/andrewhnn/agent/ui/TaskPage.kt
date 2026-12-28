package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Work

/**
 * One task: what was asked, how it stands, what there was to choose from and the steps. [onRemove] is null while the task is
 * the current one. [onBack] is null beside the list on the big screen, and [onChat], which goes on in its session, when that is gone.
 */
@Composable
fun TaskPage(work: Work, on: TaskActions, onBack: (() -> Unit)?, onRemove: (() -> Unit)?, onChat: (() -> Unit)?, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Column(modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(16.dp)) {
        if (onBack != null) Row { RoundButton(Icons.Back, "Back", onBack) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(20.dp)) {
            Column(Modifier.padding(horizontal = 8.dp), Arrangement.spacedBy(6.dp)) {
                SelectionContainer { Words(work.goal, Type.said, modifier = Modifier.semantics { heading() }) }
                if (work.app.isNotEmpty()) Words(work.app, color = look.soft)
            }
            WorkCard(work, on, live = onRemove == null)
            if (work.options.isNotEmpty()) Box(Modifier.appear()) { Options(work.options, if (onRemove == null && work.outcome is Outcome.Question) ({ on.answer(work, it.pick, false) }) else null) }
            if (work.steps.isNotEmpty()) Steps(work)
        }
        if (work.over && work.trail.isNotEmpty()) Group { Line("Is this wrong?", "Agent remembers how it got here, and goes the same way next time") { Pill("Find another way", { on.afresh(work) }, kind = Kind.SOFT) } }
        if (work.over && onChat != null) Group { Line("Ask on", "The chat knows what you asked before and after this", Icons.Chat, onClick = onChat) }
        if (work.over) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            onRemove?.let { Pill("Remove", it, Modifier.weight(1f), Kind.PAGE) }
            if (onRemove != null || work.outcome !is Outcome.Question) Pill("Do it again", { on.again(work) }, Modifier.weight(1f), Kind.SOFT)
        }
    }
}
