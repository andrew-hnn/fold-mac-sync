package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The suggestion inside another app's empty text field, as high as its window. [marked] ones carry Agent's arrow. It gets no wider than [most]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Chip(text: String, says: String, marked: Boolean, onClick: () -> Unit, onHold: () -> Unit, most: Dp = 220.dp) {
    val look = LocalLook.current
    Row(
        // The edge keeps it apart from a field of the same colour.
        Modifier.pop().fillMaxHeight().widthIn(max = minOf(most, 220.dp)).clip(CircleShape).background(look.tone).border(1.dp, look.onTone.copy(alpha = .14f), CircleShape)
            .combinedClickable(role = Role.Button, onLongClickLabel = "Where this comes from", onLongClick = onHold, onClick = onClick)
            .padding(start = if (marked) 10.dp else 14.dp, end = 14.dp).semantics { contentDescription = says },
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        if (marked) Icon(Icons.Pointer, null, Modifier.size(16.dp), tint = look.onTone)
        Words(text, Type.strong, look.onTone, maxLines = 1)
    }
}

/** Where a suggestion comes from. [line] is what stood on the page [from], at [time]. [key] is what the page in front has too. [app] is that one's name. */
data class Why(val text: String, val line: String, val from: String, val time: String, val key: String, val app: String)

interface WhyActions {
    fun type()
    fun notNow()
    fun forget()
    fun quiet()
}

/** It scrolls when it doesn't fit in [most]. */
@Composable
fun WhyCard(why: Why, on: WhyActions, most: Dp = 380.dp) {
    val look = LocalLook.current
    Column(
        Modifier.pop().fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(look.card).border(1.dp, look.line, RoundedCornerShape(28.dp)).heightIn(max = minOf(most, 380.dp)).verticalScroll(rememberScrollState()).padding(16.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.padding(horizontal = 4.dp)) {
            Words(why.from, Type.strong, modifier = Modifier.semantics { heading() })
            Words(why.time, Type.small, look.soft)
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(look.pane).padding(horizontal = 14.dp, vertical = 12.dp)) { Words(why.line, maxLines = 4) }
        Words("Shown because this page has “${why.key}” too. It was found on this phone.", Type.small, look.soft, Modifier.padding(horizontal = 4.dp))
        Column {
            Row(icon = Icons.Bin, "Forget the page it’s from", on::forget)
            Row(icon = Icons.Hide, "No suggestions in ${why.app}", on::quiet)
        }
        Buttons {
            Pill("Not now", on::notNow, Modifier.weight(1f), Kind.PLAIN)
            Pill("Type it in", on::type, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Row(icon: ImageVector, label: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Icon(icon, null, Modifier.size(20.dp), tint = LocalLook.current.soft)
    Words(label)
}

data class Suggesting(
    val on: Boolean = false,
    /** Whether Agent may draw over other apps. */
    val allowed: Boolean = false,
    /** Whether Agent remembers what is on the screen, which is where suggestions come from. */
    val memory: Boolean = false,
    val menu: Boolean = true,
    /** Apps without suggestions: package and name. */
    val quiet: List<Pair<String, String>> = emptyList(),
    /** The card during phone calls, whether Android lets Agent know who calls, and whether the card says all on a locked phone. */
    val calls: Boolean = false, val callsAllowed: Boolean = false, val callsLocked: Boolean = false,
)

interface SuggestActions {
    fun turn(on: Boolean)
    fun allow()
    fun memory()
    fun menu(on: Boolean)
    fun take(app: String)
    fun calls(on: Boolean)
    fun callsLocked(on: Boolean)
    fun allowCalls()
}

/** What Agent does inside other apps, and where it stays away. */
@Composable
fun SuggestPage(now: Suggesting, on: SuggestActions, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        PageTitle("In other apps", onBack)
        Column(Modifier.weight(1f).scrolls().padding(vertical = EDGE), Arrangement.spacedBy(28.dp)) {
            Group("While you type") {
                Line("Suggestions in empty text fields", "Found on this phone, in what Agent remembers from your screen. A tap types it in and sends nothing. Hold it to see where it’s from.") { Toggle(now.on, on::turn) }
                if (now.on && !now.allowed) Line("Show over other apps", "Android asks you to allow this for Agent") { Pill("Allow", on::allow, kind = Kind.SOFT) }
                if (now.on && !now.memory) Line("Memory is off", "Suggestions come from what Agent remembers, so there are none yet") { Pill("Open", on::memory, kind = Kind.SOFT) }
            }
            Group("During phone calls") {
                Line("Card about the caller", "Your note, events to come, and what Agent remembers about them or their number. Found on this phone. It can’t hear the call, and calls in chat apps don’t get one.") { Toggle(now.calls, on::calls) }
                if (now.calls && !now.allowed) Line("Show over other apps", "Android asks you to allow this for Agent") { Pill("Allow", on::allow, kind = Kind.SOFT) }
                if (now.calls && !now.callsAllowed) Line("Phone, call history and contacts", "Without them, Android doesn’t tell Agent who calls") { Pill("Allow", on::allowCalls, kind = Kind.SOFT) }
                if (now.calls) Line("Details on the locked phone", if (now.callsLocked) "Anyone who sees the call can read them" else "Until you unlock, the card only says that there is something") { Toggle(now.callsLocked, on::callsLocked) }
            }
            Group("Never shown") {
                Line("Passwords, cards and codes to log in", "Your password app keeps filling these")
                Line("Banks, wallets and private tabs", "Agent doesn’t remember them at all")
                for ((app, name) in now.quiet) Line(name, "Turned off by you") { Pill("Turn on", { on.take(app) }, kind = Kind.SOFT) }
            }
            Group("When you select text") {
                Line("“Ask Agent” in the text menu", "Some apps don’t show it. Gemini gets the text only when you ask something or rewrite.") { Toggle(now.menu, on::menu) }
            }
        }
    }
}
