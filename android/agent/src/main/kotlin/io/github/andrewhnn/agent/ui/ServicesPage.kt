package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** One service as the page shows it. [lookups] are the names of what it can look up. */
data class ServiceCard(
    val id: String, val name: String, val address: String, val words: String = "", val on: Boolean = true, val gemini: Boolean = false, /** Null when the service has nothing that Agent can change. */ val changes: Boolean? = null, val connected: Boolean = false, val lookups: List<String> = emptyList(),
    val working: Boolean = false,
    /** What the user can let Agent read, as the service calls it, and which of it is chosen at first. Empty when there is nothing to choose now. */
    val choices: List<String> = emptyList(), val chosen: List<String> = emptyList(),
    /** The sign-in page is ready to open. */
    val hasPage: Boolean = false, val needsClient: Boolean = false, val error: String = "",
)

interface ServiceActions {
    /** Returns what is wrong with the address, or empty. */
    fun add(address: String, name: String): String
    fun show(id: String)
    fun connect(id: String)
    /** Signs in for what is [chosen]. */
    fun signIn(id: String, chosen: List<String>)
    fun page()
    fun stop()
    fun client(id: String, client: String)
    fun on(id: String, on: Boolean)
    fun gemini(id: String, on: Boolean)
    fun changes(id: String, on: Boolean)
    fun words(id: String, words: String)
    fun signOut(id: String)
    fun remove(id: String)
}

/** The user's MCP servers, and the way to add one. */
@Composable
fun ServicesPage(services: List<ServiceCard>, on: ServiceActions, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    var address by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var wrong by rememberSaveable { mutableStateOf("") }
    Column(modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(16.dp)) {
        PageTitle("Services", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp), Arrangement.spacedBy(18.dp)) {
            Words("Agent can ask these services directly, without opening an app. It looks things up, and changes something only after your yes. Gemma reads the answers on this phone.", color = look.soft, modifier = Modifier.padding(horizontal = 8.dp))
            if (services.isNotEmpty()) Group("Your services") {
                for (s in services) Line(s.name, if (s.working) "Connecting…" else if (!s.connected) "Not connected" else if (!s.on) "Off" else "Connected", onClick = { on.show(s.id) }) { Icon(Icons.Next, null, Modifier.size(22.dp), tint = look.soft) }
            }
            Card {
                Words("Add a service", Type.heading)
                Field(address, { address = it; wrong = "" }, "Address of its MCP server", Modifier.fillMaxWidth())
                Field(name, { name = it }, "Name, as you say it", Modifier.fillMaxWidth())
                if (wrong.isNotEmpty()) Words(wrong, color = look.bad)
                Pill("Add", { wrong = on.add(address, name); if (wrong.isEmpty()) { address = ""; name = "" } }, Modifier.fillMaxWidth(), enabled = address.isNotBlank())
            }
        }
    }
}

/** One service: signing in, what it is used for, and removing it. */
@Composable
fun ServicePage(service: ServiceCard, on: ServiceActions, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Column(modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(16.dp)) {
        PageTitle(service.name, onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp), Arrangement.spacedBy(18.dp)) {
            Column {
                Words(service.address, Type.small, look.soft, Modifier.padding(horizontal = 16.dp))
                Swap(service, key = ServiceCard::stage) { Stage(it, on) }
            }
            if (service.connected) Used(service, on)
            var sure by remember(service.id) { mutableStateOf(false) }
            Group {
                if (service.connected) Line("Read its look-ups again", "After the service has changed", onClick = { on.connect(service.id) })
                if (service.connected) Line("Sign out", "On this phone", onClick = { on.signOut(service.id) })
                Line(if (sure) "Remove ${service.name}?" else "Remove", if (sure) "Its settings and sign-in on this phone go too" else "") {
                    if (sure) Pill("Keep", { sure = false }, kind = Kind.PLAIN)
                    Pill("Remove", { if (sure) on.remove(service.id) else sure = true }, kind = Kind.SOFT)
                }
            }
        }
    }
}

/** What the service waits for, which chooses the card that [Stage] shows. */
private val ServiceCard.stage get() = when {
    hasPage -> 0
    working -> 1
    choices.isNotEmpty() -> 2
    needsClient -> 3
    !connected || error.isNotEmpty() -> 4
    else -> 5
}

@Composable
private fun Stage(service: ServiceCard, on: ServiceActions) {
    val look = LocalLook.current
    if (service.stage < 5) Column(Modifier.padding(top = 18.dp), Arrangement.spacedBy(18.dp)) {
        when (service.stage) {
            0 -> TurnCard("Sign in in your browser", "Come back here when the page says you’re signed in.") {
                Buttons { Pill("Stop", on::stop, Modifier.weight(1f), Kind.GHOST); Pill("Open page", on::page, Modifier.weight(1f), Kind.TURN) }
            }
            1 -> Card { Words("Connecting…", Type.strong); Pill("Stop", on::stop, Modifier.fillMaxWidth(), Kind.SOFT) }
            2 -> Choices(service, on)
            3 -> {
                var client by rememberSaveable { mutableStateOf("") }
                Card {
                    Words(service.error)
                    Field(client, { client = it }, "Client ID", Modifier.fillMaxWidth())
                    Pill("Save and connect", { on.client(service.id, client) }, Modifier.fillMaxWidth(), enabled = client.isNotBlank())
                }
            }
            4 -> Card {
                if (service.error.isNotEmpty()) Words(service.error, color = look.bad)
                Pill("Connect", { on.connect(service.id) }, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Choices(service: ServiceCard, on: ServiceActions) {
    var chosen by rememberSaveable(service.id, service.choices.size) { mutableStateOf(service.chosen) }
    val single = service.choices.singleOrNull() == EVERYTHING
    if (!single) Group("What may Agent read?") {
        for (c in service.choices) Line(readable(c)) { Toggle(c in chosen, { yes -> chosen = if (yes) chosen + c else chosen - c }) }
    }
    Words(if (single) "This service doesn’t let you choose what Agent may do. Agent still only looks things up, unless you turn on changes later." else "Agent doesn’t ask for permission to change anything.", color = LocalLook.current.soft, modifier = Modifier.padding(horizontal = 16.dp))
    Pill("Sign in", { on.signIn(service.id, if (single) service.choices else chosen) }, Modifier.fillMaxWidth(), enabled = single || chosen.isNotEmpty())
}

@Composable
private fun Used(service: ServiceCard, on: ServiceActions) {
    val look = LocalLook.current
    var words by rememberSaveable(service.id, service.words) { mutableStateOf(service.words) }
    Group("How Agent uses it") {
        Line("Use ${service.name}", "For questions that name it or one of the words below") { Toggle(service.on, { on.on(service.id, it) }) }
        Line("Let Gemini help", "Only for questions that ${service.name} has no ready look-up for. Google then gets your question with the names taken out, never the answer. A name can slip through.") { Toggle(service.gemini, { on.gemini(service.id, it) }) }
        if (service.changes != null) Line("Let Agent change things", "Agent shows you each change and waits for your yes. Locks, alarms, valves and doors stay yours.") { Toggle(service.changes, { on.changes(service.id, it) }) }
    }
    Card {
        Words("Questions with these words", Type.strong)
        Field(words, { words = it }, "For example: classes, lớp, dạy", Modifier.fillMaxWidth(), lines = 2)
        if (words.trim() != service.words) Pill("Save", { on.words(service.id, words) }, Modifier.fillMaxWidth(), Kind.SOFT)
    }
    if (service.lookups.isNotEmpty()) Group("What it can look up") { for (l in service.lookups) Line(l, back = look.card) }
}

/** The same sign as in the sign-in: the service can't say what can be allowed one by one. */
private const val EVERYTHING = "*"

/** "email_templates:read" as "Email templates". */
private fun readable(scope: String) = scope.substringBefore(':').substringAfterLast('/').replace(Regex("[._-]+"), " ").replace(Regex(" ?read(only)?$"), "").ifEmpty { scope }.replaceFirstChar { it.uppercase() }
