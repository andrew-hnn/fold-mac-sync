@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.andrewhnn.foldsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.andrewhnn.foldsync.pods.NoiseMode

/** The half of a page that says what it is about. On the outer screen it comes above [Second]. */
@Composable
fun First(tab: Tab, state: Bridge, on: BridgeActions) = when (tab) {
    Tab.WATCH -> WatchHero(state.watch, on)
    Tab.HEADPHONES -> HeadphonesHero(state.headphones, on)
    Tab.DEVICE -> DeviceHero(state.device, on)
    Tab.CONFIG -> ConfigSetup(state.config, on)
}

/** The half of a page that does things. */
@Composable
fun Second(tab: Tab, state: Bridge, on: BridgeActions) = when (tab) {
    Tab.WATCH -> WatchRows(state, on)
    Tab.HEADPHONES -> HeadphonesRows(state.headphones, on)
    Tab.DEVICE -> DeviceRows(state.device, on)
    Tab.CONFIG -> ConfigChoices(state.config, on)
}

// Watch

@Composable
private fun WatchHero(w: Watch, on: BridgeActions) {
    val status = when (w.link) {
        Watch.Link.LOOKING -> "Looking for your watch"
        Watch.Link.NO_WATCH -> "No watch is connected to this phone"
        Watch.Link.NO_BRIDGE -> "Bridge on the watch doesn't answer"
        Watch.Link.READY -> listOfNotNull(
            "Connected", w.battery?.let { "$it%" }, if (w.charging) "charging" else null,
        ).joinToString(" · ")
    }
    val tone = when (w.link) {
        Watch.Link.READY -> Tone.GOOD
        Watch.Link.NO_BRIDGE, Watch.Link.LOOKING -> Tone.WAITING
        Watch.Link.NO_WATCH -> Tone.OFF
    }
    Hero(Icons.Watch, w.name ?: "Watch", status, tone, w.battery, w.charging, busy = w.link == Watch.Link.LOOKING) {
        when {
            w.link == Watch.Link.READY && w.canLock -> Main(Icons.Lock, "Lock Mac", on::lockMac)
            w.link == Watch.Link.NO_WATCH || w.link == Watch.Link.NO_BRIDGE -> Other("Look again", on::lookForWatch)
        }
    }
}

@Composable
private fun WatchRows(state: Bridge, on: BridgeActions) {
    val w = state.watch
    if (w.link == Watch.Link.NO_BRIDGE) Group(rows = listOf {
        InfoRow(Icons.Sync, "Open or update Bridge on the watch", "An older version there can still unlock the Mac, but can't talk to this page.", Tone.WAITING)
    })
    if (w.link == Watch.Link.READY) {
        val (text, tone) = when {
            !w.running -> "Open Bridge on the watch once to start it" to Tone.WAITING
            !w.paired -> "Not paired. On the watch, open Bridge and choose Pair." to Tone.WAITING
            w.asking -> "Your Mac is asking. Answer on the watch." to Tone.GOOD
            w.canLock -> "Connected to your unlocked Mac" to Tone.GOOD
            else -> "Ready. The watch asks when your Mac is locked and near." to Tone.GOOD
        }
        Group("Mac unlock", rows = listOf({ InfoRow(Icons.Lock, "Unlock the Mac from the watch", text, tone) }))
    }
    Group("Battery", state.watchProblem, listOf {
        SwitchRow(Icons.Battery, "Watch battery in Google's battery widget", on = state.watchWidget, onChange = on::watchWidget)
    })
    Group("How it works", rows = listOf(
        { InfoRow(Icons.Watch, "You always tap on the watch", "The phone can lock the Mac through the watch, never unlock it.") },
        { InfoRow(Icons.Laptop, "Settings are on the Mac", "Distance and locking when you leave: Bridge Settings, Watch Unlock.") },
    ))
}

// Headphones

@Composable
private fun HeadphonesHero(h: Headphones, on: BridgeActions) {
    val p = h.pods
    val other = h.others.firstOrNull()
    when {
        p != null -> Hero(
            Icons.Headphones, p.name,
            listOfNotNull(
                p.status, p.battery?.let { "$it%" }, if (p.charging) "charging" else null,
                p.worn?.let { if (it) "on your head" else "off your head" },
            ).joinToString(" · "),
            if (p.ready) Tone.GOOD else Tone.WAITING, p.battery, p.charging,
        )
        other != null -> Hero(
            Icons.Headphones, other.name, listOfNotNull("Connected", other.battery?.let { "$it%" }).joinToString(" · "), Tone.GOOD, other.battery,
        )
        else -> Hero(Icons.Headphones, "No headphones", "None are connected to this phone", Tone.OFF) {
            Other("Bluetooth settings", on::bluetoothSettings)
        }
    }
}

@Composable
private fun HeadphonesRows(h: Headphones, on: BridgeActions) {
    if (h.pods?.ready == true) Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        Title("Noise control")
        Choices(
            listOf("Off" to Icons.NoiseOff, "Cancelling" to Icons.NoiseCancel, "Transparency" to Icons.NoiseLet),
            NoiseMode.entries.indexOf(h.pods.mode),
        ) { on.noise(NoiseMode.entries[it]) }
    }
    // The first one is the picture above, unless AirPods are.
    val more = if (h.pods != null) h.others else h.others.drop(1)
    Group("Also connected", rows = more.map { o -> { InfoRow(Icons.Headphones, o.name, o.battery?.let { "$it%" } ?: "Connected", Tone.GOOD) } })
    if (h.hasPods) {
        val rows = mutableListOf<@Composable () -> Unit>(
            { SwitchRow(Icons.Headphones, "Use Bridge with AirPods Max", "Noise control, battery and ear detection", h.enabled, onChange = on::pods) },
        )
        if (h.enabled) {
            rows += { SwitchRow(Icons.Ear, "Pause when you take them off", on = h.earPause, onChange = on::earPause) }
            rows += { SwitchRow(Icons.Phone, "Sound on the phone while they're off your head", on = h.soundToPhone, onChange = on::soundToPhone) }
            rows += { SwitchRow(Icons.Battery, "Battery in the phone's widget", on = h.widget, onChange = on::widget) }
            rows += { SwitchRow(Icons.Page, "Controls in Bluetooth settings", on = h.page, onChange = on::page) }
        }
        Group("AirPods", if (h.enabled && (h.widget || h.page || h.soundToPhone)) h.problem else null, rows)
    } else if (h.others.isNotEmpty()) Note("Noise control and ear detection work with AirPods Max.")
}

// Device

@Composable
private fun DeviceHero(d: Device, on: BridgeActions) = Hero(
    Icons.Laptop, if (d.paired) d.name else "No Mac yet", if (d.paired) d.status else "Show the pairing code in Bridge on your Mac, then scan it", d.tone,
) {
    if (d.paired) {
        if (d.last != null) Text(d.last, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        Other("Pair again", on::pair)
    } else Main(Icons.Laptop, "Scan the code", on::pair)
}

@Composable
private fun DeviceRows(d: Device, on: BridgeActions) {
    if (d.paired) {
        val rows = mutableListOf<@Composable () -> Unit>()
        if (d.handoff != null) rows += { InfoRow(Icons.Laptop, "Continue from Mac", d.handoff, Tone.GOOD, onClick = on::continueFromMac) }
        rows += { InfoRow(Icons.Clipboard, "Send clipboard", enabled = d.connected, onClick = on::sendClipboard) }
        if (d.screen) rows += { InfoRow(Icons.Stop, "Stop screen sharing", "The screen is shared now", Tone.GOOD, onClick = on::stopScreen) }
        else {
            rows += { InfoRow(Icons.Display, "Use as Mac display", enabled = d.connected, onClick = on::useAsDisplay) }
            rows += { InfoRow(Icons.Phone, "Show this screen on the Mac", enabled = d.connected, onClick = on::mirrorScreen) }
        }
        Group("With the Mac", rows = rows)
    }
    val cast = d.casting ?: d.connecting
    val rows = mutableListOf<@Composable () -> Unit>({
        InfoRow(
            Icons.AirPlay, if (cast != null) "AirPlay to $cast" else "AirPlay",
            when { d.casting != null -> "Casting"; d.connecting != null -> "Connecting…"; else -> "Screen or sound to a Mac, Apple TV or HomePod" },
            when { d.casting != null -> Tone.GOOD; d.connecting != null -> Tone.WAITING; else -> null }, onClick = on::airPlay,
        )
    })
    if (cast != null) rows += { InfoRow(Icons.Stop, "Stop AirPlay", onClick = on::stopAirPlay) }
    Group("Cast", rows = rows)
    if (d.paired) Group("Shared by itself", rows = listOf(
        { InfoRow(Icons.Clipboard, "Clipboard", d.clipboard.text, d.clipboard.tone) },
        { InfoRow(Icons.Bell, "Notifications", d.notifications.text, d.notifications.tone) },
        { InfoRow(Icons.Call, "Calls", d.calls.text, d.calls.tone) },
    ))
}

// Config

@Composable
private fun ConfigSetup(c: Config, on: BridgeActions) {
    Group("Bridge's own notifications", "Android still counts Bridge under active apps in the notification shade. No app can hide that.", c.notices.map { n ->
        {
            SwitchRow(
                if (n.shown) Icons.Bell else Icons.BellOff, n.label, if (n.waiting) "Still there. Hides once Shizuku runs." else n.about, n.shown,
            ) { on.notice(n.id, it) }
        }
    })
    val rows = mutableListOf<@Composable () -> Unit>()
    if (!c.bluetooth) rows += { InfoRow(Icons.Bluetooth, "Allow Bluetooth", "Bridge can't reach anything without it", Tone.WAITING, onClick = on::allowBluetooth) }
    rows += {
        SwitchRow(
            Icons.Sync, "Sync with the Mac", if (!c.paired) "Pair a Mac first, on the Device tab" else if (c.syncing) "Running" else "Off",
            c.syncing, c.paired && c.bluetooth, if (c.syncing) Tone.GOOD else Tone.OFF, on::sync,
        )
    }
    val s = c.shizuku
    rows += {
        if (s.ask) InfoRow(Icons.Key, "Allow Shizuku", s.text, s.tone, onClick = on::allowShizuku)
        else SwitchRow(Icons.Clipboard, "Automatic clipboard", s.text, s.on, s.canSwitch, s.tone, on::clipboard)
    }
    rows += { InfoRow(Icons.Bell, "Notification access", if (c.listener) "Allowed" else "Needed to show notifications on the Mac", if (c.listener) Tone.GOOD else Tone.WAITING, onClick = on::listenerSettings) }
    rows += {
        if (c.battery) InfoRow(Icons.Battery, "Battery", "Unrestricted", Tone.GOOD)
        else InfoRow(Icons.Battery, "Battery", "Restricted. Android may stop Bridge.", Tone.WAITING, onClick = on::batterySettings)
    }
    rows += {
        if (c.callsMissing.isEmpty()) InfoRow(Icons.Call, "Calls", "Allowed", Tone.GOOD)
        else InfoRow(Icons.Call, "Allow calls", "Shows them on the Mac. Missing: ${c.callsMissing.joinToString()}", Tone.WAITING, onClick = on::allowCalls)
    }
    Group("Setup", rows = rows)
}

/** The taskbar problem that only concerns pages. */
internal const val NO_BROWSER = "Choose a default browser first"

@Composable
private fun ConfigChoices(c: Config, on: BridgeActions) {
    if (c.paired && c.pointers.isNotEmpty()) Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        Title("Mac's pointer on this phone")
        Choices(c.pointers.map { it to null }, c.pointer, on::pointer)
    }
    val rows = mutableListOf<@Composable () -> Unit>()
    if (c.tiles) {
        rows += { InfoRow(Icons.Tile, "Add the AirPlay tile", onClick = on::airPlayTile) }
        if (c.paired) rows += { InfoRow(Icons.Tile, "Add the Mac display tile", onClick = on::displayTile) }
    }
    if (c.paired && c.canPin) rows += { InfoRow(Icons.Pin, "Pin Continue from Mac", "On the home screen", onClick = on::pinHandoff) }
    if (c.paired && c.taskbar != null) rows += {
        SwitchRow(
            Icons.Laptop, "Your Mac in the taskbar",
            c.taskbarProblem ?: "On the inner screen, inside an app. Turns on Android's Handoff.",
            // Turning it off takes the running service too, which puts the phone back.
            // Apps need no browser.
            c.taskbar, c.syncing && (c.taskbarProblem == null || c.taskbarProblem == NO_BROWSER || c.taskbar), onChange = on::taskbar,
        )
    }
    if (c.paired) rows += { InfoRow(Icons.Key, "Copy the automation key", "For Tasker. The README lists the actions.", onClick = on::copyKey) }
    Group("Shortcuts", rows = rows)
    Group(
        "Notifications shown on the Mac", if (c.apps.isEmpty()) "Apps appear here after they post a notification." else null,
        listOf<@Composable () -> Unit>({ SwitchRow(Icons.Bell, "Show on the Mac", on = c.mirror, onChange = on::mirror) }) +
            c.apps.map { a -> { SwitchRow(null, a.label, a.about, on = a.on, enabled = c.mirror) { on.mirrorApp(a.id, it) } } },
    )
}

// Shared

@Composable
private fun Title(text: String) = Text(
    text, Modifier.padding(start = 16.dp, top = 8.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmallEmphasized,
)

@Composable
private fun Note(text: String) = Text(
    text, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
)

@Composable
private fun Main(icon: ImageVector, text: String, onClick: () -> Unit) = Button(onClick, ButtonDefaults.shapes(), Modifier.padding(top = 8.dp).heightIn(min = 56.dp)) {
    Icon(icon, null, Modifier.padding(end = 8.dp).size(20.dp))
    Text(text, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Other(text: String, onClick: () -> Unit) = FilledTonalButton(onClick, ButtonDefaults.shapes(), Modifier.padding(top = 8.dp).heightIn(min = 48.dp)) { Text(text) }

/** One of a few. The chosen one is round, the others fill up the rest of the bar. */
@Composable
private fun Choices(names: List<Pair<String, ImageVector?>>, chosen: Int, onPick: (Int) -> Unit) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        names.forEachIndexed { i, (name, icon) ->
            ToggleButton(
                checked = i == chosen, onCheckedChange = { if (i != chosen) onPick(i) },
                modifier = Modifier.weight(1f).heightIn(min = if (icon != null) 80.dp else 48.dp).semantics { role = Role.RadioButton },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    names.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (icon != null) Icon(icon, null, Modifier.size(26.dp))
                    Text(name, maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(9.sp, MaterialTheme.typography.labelLarge.fontSize, .5.sp))
                }
            }
        }
    }
