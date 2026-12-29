package io.github.andrewhnn.agent.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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
        Kind.SOFT -> look.tone to look.onTone
        Kind.PLAIN -> look.pane to look.ink
        Kind.PAGE -> look.glass to look.ink
        Kind.TURN -> look.onTurn to look.turn
        Kind.GHOST -> Color.Transparent to look.onTurn
    }
    Button(
        onClick, ButtonDefaults.shapes(), modifier.alpha(if (enabled) 1f else .45f).heightIn(min = 48.dp), enabled, ButtonDefaults.buttonColors(back, ink, back, ink),
        border = if (kind == Kind.GHOST) BorderStroke(1.5.dp, look.turnSoft) else null, contentPadding = PaddingValues(18.dp, 8.dp),
    ) { Text(label, style = LocalTextStyle.current.merge(Type.strong), textAlign = TextAlign.Center) }
}

/** A round button that gets square corners while it is pressed. Another [icon] grows in the place of the one before. With [on] it stays pressed in, or not. */
@Composable
fun RoundButton(icon: ImageVector, label: String, onClick: () -> Unit, size: Dp = 48.dp, main: Boolean = false, back: Color = LocalLook.current.glass, on: Boolean? = null) {
    val look = LocalLook.current
    val fill = if (main) Color.Transparent else if (on == true) look.tone else back
    val ink = if (main) look.onMain else if (on == true) look.onTone else look.ink
    FilledIconButton(onClick, IconButtonDefaults.shapes(), Modifier.size(size).semantics { if (on != null) toggleableState = ToggleableState(on) }, colors = IconButtonDefaults.filledIconButtonColors(fill, ink)) {
        Box(if (main) Modifier.fillMaxSize().background(look.send) else Modifier, Alignment.Center) { Swap(icon to label) { (icon, label) -> Icon(icon, label, Modifier.size(22.dp)) } }
    }
}

@Composable
fun Toggle(on: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) = Switch(on, onChange, enabled = enabled, thumbContent = if (on) ({ Icon(Icons.Check, null, Modifier.size(SwitchDefaults.IconSize)) }) else null)

/** The title row of a page, with its name between the buttons. Beside another page it has no [onBack], and the name stands at the left. */
@Composable
fun PageTitle(title: String, onBack: (() -> Unit)? = null, back: ImageVector = Icons.Back, label: String = "Back", end: (@Composable RowScope.() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (onBack != null) RoundButton(back, label, onBack)
        Words(title, Type.page.copy(textAlign = if (onBack != null) TextAlign.Center else TextAlign.Start), modifier = Modifier.weight(1f).padding(start = if (onBack != null) 0.dp else 16.dp).semantics { heading() })
        if (end != null) end() else if (onBack != null) Spacer(Modifier.size(48.dp))
    }
}

/** Rows that belong together, with a thin gap between them. */
@Composable
fun Group(title: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier, Arrangement.spacedBy(10.dp)) {
        title?.let { Words(it, Type.small.copy(fontWeight = FontWeight.SemiBold), LocalLook.current.soft, Modifier.padding(horizontal = 20.dp).semantics { heading() }) }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()), Arrangement.spacedBy(2.dp), content = content)
    }
}

/** The corners of a row between others: small, and round while [round] is true. */
@Composable
fun corner(round: Boolean): Dp = animateDpAsState(if (round) 24.dp else 4.dp, MaterialTheme.motionScheme.fastSpatialSpec()).value.coerceAtLeast(0.dp)

/** One row of a [Group]. It gets round while it is pressed. [selected] is for one of several to choose from. */
@Composable
fun Line(title: String, detail: String = "", icon: ImageVector? = null, back: Color = LocalLook.current.glass, onClick: (() -> Unit)? = null, selected: Boolean? = null, end: @Composable RowScope.() -> Unit = {}) {
    val look = LocalLook.current
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(corner(pressed))).background(back)
            .then(if (onClick == null) Modifier else if (selected != null) Modifier.selectable(selected, touch, LocalIndication.current, role = Role.RadioButton, onClick = onClick) else Modifier.clickable(touch, LocalIndication.current, onClick = onClick))
            .heightIn(min = 68.dp).padding(horizontal = 20.dp, vertical = 14.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        icon?.let { Tile(it) }
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Words(title, Type.strong)
            if (detail.isNotEmpty()) Words(detail, Type.small, look.soft)
        }
        end()
    }
}

/** An icon on a small gradient. */
@Composable
private fun Tile(icon: ImageVector) = Box(Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(LocalLook.current.said), Alignment.Center) { Icon(icon, null, Modifier.size(20.dp), tint = LocalLook.current.onGlow) }

/** The light card: Agent works, or has something to say. */
@Composable
fun Card(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, onClickLabel: String? = null, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(LocalLook.current.glass)
        .then(if (onClick != null) Modifier.clickable(onClickLabel = onClickLabel, onClick = onClick) else Modifier).padding(24.dp), Arrangement.spacedBy(20.dp), content = content)

/** The dark card: the user has to do something. */
@Composable
fun TurnCard(title: String, text: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit = {}) {
    val look = LocalLook.current
    CompositionLocalProvider(LocalContentColor provides look.onTurn) {
        Column(modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(look.turn).padding(24.dp), Arrangement.spacedBy(20.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
    var writing by remember { mutableStateOf(false) }
    val corner by animateDpAsState(if (writing) 18.dp else 28.dp, MaterialTheme.motionScheme.defaultSpatialSpec())
    BasicTextField(
        text, onText, modifier.onFocusChanged { writing = it.isFocused }.clip(RoundedCornerShape(corner)).background(back),
        textStyle = font.copy(color = look.ink), cursorBrush = SolidColor(look.main),
        singleLine = onDone != null, minLines = lines,
        keyboardOptions = if (onDone != null) KeyboardOptions(imeAction = ImeAction.Send) else KeyboardOptions.Default,
        keyboardActions = KeyboardActions(onSend = { onDone?.invoke() }),
        decorationBox = { inner ->
            Box(Modifier.heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 14.dp), if (lines > 1) Alignment.TopStart else Alignment.CenterStart) {
                if (text.isEmpty()) Text(hint, color = look.soft, style = font)
                inner()
            }
        },
    )
}

/** The arrow from Agent's icon: Agent did this. While it is [busy] doing it, the shape behind the arrow turns. */
@Composable
fun Mark(size: Dp = 44.dp, turn: Boolean = false, busy: Boolean = false) {
    val look = LocalLook.current
    val back by animateColorAsState(if (turn) look.turn else look.tone, MaterialTheme.motionScheme.defaultEffectsSpec())
    val round = if (busy) round(9_000) else null
    val shape = cookie()
    Box(Modifier.size(size), Alignment.Center) {
        Box(Modifier.matchParentSize().graphicsLayer { rotationZ = 360 * (round?.value ?: 0f) }.background(back, shape))
        Icon(Icons.Pointer, null, Modifier.size(size / 2), tint = if (turn) look.onTurn else look.onTone)
    }
}
