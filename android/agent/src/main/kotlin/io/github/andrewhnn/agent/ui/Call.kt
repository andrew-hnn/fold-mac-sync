package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.call.Fact

/** What Agent knows about the other side of a phone call. [hidden] on a locked phone: then it says nothing about them. Its top row moves it up and down: [onDrag] says how far since [onGrab], in pixels. A tap on it leaves only that row ([small]), or opens it again. */
@Composable
fun CallView(title: String, company: String, facts: List<Fact>, hidden: Boolean, small: Boolean, most: Dp, onSize: () -> Unit, onClose: () -> Unit, onGrab: () -> Unit, onDrag: (Float) -> Unit) {
    val look = LocalLook.current
    val view = LocalView.current
    Column(
        Modifier.pop().fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(look.card).border(1.dp, look.line, RoundedCornerShape(28.dp)).heightIn(max = most).padding(12.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().pointerInput(Unit) {
                // On the screen, because the window moves along under the finger.
                fun y(at: Offset) = IntArray(2).also(view::getLocationOnScreen)[1] + at.y
                var from = 0f
                detectVerticalDragGestures({ from = y(it); onGrab() }) { change, _ -> change.consume(); onDrag(y(change.position) - from) }
            }.then(if (hidden) Modifier else Modifier.clip(RoundedCornerShape(18.dp)).clickable(onClickLabel = if (small) "Show more" else "Show less", role = Role.Button, onClick = onSize)).padding(start = 6.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Mark(32.dp)
            Column(Modifier.weight(1f)) {
                Words(if (hidden) "Agent knows more about this call" else title, Type.strong, modifier = Modifier.semantics { heading() }, maxLines = 2)
                val below = if (hidden) "Unlock to see it" else if (small) "Tap for ${facts.size} ${if (facts.size == 1) "detail" else "details"}" else company
                if (below.isNotEmpty()) Words(below, Type.small, look.soft, maxLines = 1)
            }
            RoundButton(Icons.Close, "Close", onClose, back = look.pane)
        }
        if (!hidden && !small) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).verticalScroll(rememberScrollState()), Arrangement.spacedBy(2.dp)) {
            for (fact in facts) Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(look.pane).padding(horizontal = 14.dp, vertical = 10.dp),
                Arrangement.spacedBy(12.dp),
            ) {
                val icon = when (fact.kind) { Fact.Kind.NOTE -> Icons.Text; Fact.Kind.EVENT -> Icons.Calendar; Fact.Kind.PAGE -> Icons.Recall; Fact.Kind.CALL -> Icons.Phone }
                Icon(icon, null, Modifier.padding(top = 2.dp).size(18.dp), tint = look.soft)
                Column(Modifier.weight(1f)) {
                    Words(fact.text, maxLines = 3)
                    Words(fact.from, Type.small, look.soft, maxLines = 1)
                }
            }
        }
    }
}
