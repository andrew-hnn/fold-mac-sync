package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Text in one of the [Type] sizes, in Agent's font. */
@Composable
fun Words(text: String, style: TextStyle = Type.body, color: Color = Color.Unspecified, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) =
    Text(text, modifier, color, style = LocalTextStyle.current.merge(style), maxLines = maxLines, overflow = TextOverflow.Ellipsis)

/** How a button looks. [PLAIN] belongs on a light card and [PAGE] outside one. [TURN] and [GHOST] belong on the dark "Your turn" card. */
enum class Kind { MAIN, SOFT, PLAIN, PAGE, TURN, GHOST }

@Composable
fun Pill(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: Kind = Kind.MAIN, enabled: Boolean = true) {
    val look = LocalLook.current
    val (back, ink) = when (kind) {
        Kind.MAIN -> look.main to look.onMain
        Kind.SOFT -> look.mint to look.onMint
        Kind.PLAIN -> look.pane to look.ink
        Kind.PAGE -> look.card to look.ink
        Kind.TURN -> look.onTurn to look.turn
        Kind.GHOST -> Color.Transparent to look.onTurn
    }
    Box(
        modifier.alpha(if (enabled) 1f else .45f).clip(CircleShape).background(back)
            .then(if (kind == Kind.GHOST) Modifier.border(1.5.dp, look.turnSoft, CircleShape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 18.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = ink, style = LocalTextStyle.current.merge(Type.strong), textAlign = TextAlign.Center) }
}

@Composable
fun RoundButton(icon: ImageVector, label: String, onClick: () -> Unit, size: Dp = 48.dp, main: Boolean = false) {
    val look = LocalLook.current
    Box(
        Modifier.size(size).clip(CircleShape).background(if (main) look.main else look.card).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(if (size > 56.dp) 26.dp else 22.dp), tint = if (main) look.onMain else look.ink) }
}

/** The title row of a page. */
@Composable
fun PageTitle(title: String, onBack: (() -> Unit)? = null, end: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (onBack != null) RoundButton(Icons.Back, "Back", onBack)
        Words(title, Type.page, modifier = Modifier.weight(1f).padding(start = if (onBack != null) 4.dp else 0.dp).semantics { heading() })
        end()
    }
}

/** Rows that belong together, with a thin gap between them. */
@Composable
fun Group(title: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        title?.let { Words(it, Type.strong, LocalLook.current.soft, Modifier.padding(horizontal = 16.dp).semantics { heading() }) }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)), Arrangement.spacedBy(2.dp), content = content)
    }
}

/** One row of a [Group]. */
@Composable
fun Line(title: String, detail: String = "", icon: ImageVector? = null, back: Color = LocalLook.current.card, onClick: (() -> Unit)? = null, end: @Composable RowScope.() -> Unit = {}) {
    val look = LocalLook.current
    Row(
        Modifier.fillMaxWidth().background(back).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, Modifier.size(22.dp), tint = look.main) }
        Column(Modifier.weight(1f)) {
            Words(title, Type.strong)
            if (detail.isNotEmpty()) Words(detail, Type.small, look.soft)
        }
        end()
    }
}

/** The light card: Agent works, or has something to say. */
@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(LocalLook.current.card).padding(20.dp), Arrangement.spacedBy(16.dp), content = content)

/** The dark card: the user has to do something. */
@Composable
fun TurnCard(title: String, text: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit = {}) {
    val look = LocalLook.current
    CompositionLocalProvider(LocalContentColor provides look.onTurn) {
        Column(modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(look.turn).padding(20.dp), Arrangement.spacedBy(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Words(title, Type.heading, modifier = Modifier.semantics { heading() })
                if (text.isNotEmpty()) Words(text)
            }
            content()
        }
    }
}

/** Buttons side by side, all as wide. */
@Composable
fun Buttons(content: @Composable RowScope.() -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), content = content)

/** A rounded text field. [onDone] is the keyboard's own send key, for fields of one line. */
@Composable
fun Field(text: String, onText: (String) -> Unit, hint: String, modifier: Modifier = Modifier, back: Color = LocalLook.current.pane, style: TextStyle = Type.body, lines: Int = 1, onDone: (() -> Unit)? = null) {
    val look = LocalLook.current
    val font = LocalTextStyle.current.merge(style)
    BasicTextField(
        text, onText, modifier.clip(RoundedCornerShape(28.dp)).background(back),
        textStyle = font.copy(color = look.ink), cursorBrush = SolidColor(look.main),
        singleLine = onDone != null, minLines = lines,
        keyboardOptions = if (onDone != null) KeyboardOptions(imeAction = ImeAction.Send) else KeyboardOptions.Default,
        keyboardActions = KeyboardActions(onSend = { onDone?.invoke() }),
        decorationBox = { inner ->
            Box(Modifier.heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 14.dp), Alignment.CenterStart) {
                if (text.isEmpty()) Text(hint, color = look.soft, style = font)
                inner()
            }
        },
    )
}

/** The arrow from Agent's icon in a circle: Agent did this, or is doing it. */
@Composable
fun Mark(size: Dp = 44.dp, turn: Boolean = false) {
    val look = LocalLook.current
    Box(Modifier.size(size).clip(CircleShape).background(if (turn) look.turn else look.mint), Alignment.Center) {
        Icon(Icons.Pointer, null, Modifier.size(size / 2), tint = if (turn) look.onTurn else look.onMint)
    }
}
