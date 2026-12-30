package io.github.andrewhnn.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.andrewhnn.agent.assistant.AssistantService
import io.github.andrewhnn.agent.assistant.Link
import io.github.andrewhnn.agent.chat.Chat
import io.github.andrewhnn.agent.chat.Refer
import io.github.andrewhnn.agent.chat.Request
import io.github.andrewhnn.agent.chat.Turn
import io.github.andrewhnn.agent.chat.Web
import io.github.andrewhnn.agent.task.Agenda
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Phone
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.Purpose
import io.github.andrewhnn.agent.task.Route
import io.github.andrewhnn.agent.task.TaskService
import io.github.andrewhnn.agent.task.Trails
import io.github.andrewhnn.agent.task.Work
import io.github.andrewhnn.agent.task.watch.Watch
import io.github.andrewhnn.agent.ui.AskActions
import io.github.andrewhnn.agent.ui.AskCard
import io.github.andrewhnn.agent.page.Opening
import io.github.andrewhnn.agent.page.Pages
import io.github.andrewhnn.agent.page.Kind as PageKind
import io.github.andrewhnn.agent.ui.Asking
import io.github.andrewhnn.agent.ui.ChatCard
import io.github.andrewhnn.agent.ui.LEAVE_MS
import io.github.andrewhnn.agent.ui.Melting
import io.github.andrewhnn.agent.ui.Missing
import io.github.andrewhnn.agent.ui.Rising
import io.github.andrewhnn.agent.ui.TurnActions
import io.github.andrewhnn.agent.ui.running
import io.github.andrewhnn.agent.voice.Player
import io.github.andrewhnn.agent.voice.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Leads the requests of the chat [talk] from the words to a done command, a started task or a question for Gemini. */
private class Asker(
    private val ctx: Context, private val scope: CoroutineScope, private val talk: Long, private val onClose: () -> Unit, private val onStarted: () -> Unit,
    private val askPermission: ((String, () -> Unit) -> Unit)?, listens: Boolean, private val opening: Opening?,
) : AskActions, TurnActions {
    /** The assistant's card stays open as the chat. On Agent's own page the chat is behind this card, which goes away after each request. */
    private val stays = askPermission == null
    /** What the card is about, with what the chat said about it. */
    private var request = Request("")
    /** One that listens says so from its first moment. */
    var asking by mutableStateOf<Asking>(if (listens && granted(Manifest.permission.RECORD_AUDIO) && (!stays || AssistantService.ready)) Asking.Listening() else Asking.Thinking)
        private set
    private var job: Job? = null
    @Volatile private var enough = false
    /** A setting that the phone didn't take directly. The page in Settings can still do it. */
    private var refused: String? = null
    private val prefs = ctx.getSharedPreferences("ask", Context.MODE_PRIVATE)

    /** Whether what the user says now is a web search. It still is when they have to say it again. */
    private var searching = false
    override fun speak(web: Boolean) { searching = web; speak() }

    private fun speak() {
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            val deaf = { trouble("", Missing.MIC, "I can’t hear you", "Allow the microphone for Agent, or type your request.", "Open settings") }
            askPermission?.invoke(Manifest.permission.RECORD_AUDIO) { if (granted(Manifest.permission.RECORD_AUDIO)) speak() else deaf() } ?: deaf()
            return
        }
        enough = false
        Voice.spoke(talk)
        // Agent's own page has the microphone by itself, the assistant's card only through Android's link.
        val linked = !stays || AssistantService.ready
        asking = if (linked) Asking.Listening() else Asking.Thinking
        run {
            if (!linked) {
                if (!Link.mend(ctx, open = true)) return@run trouble("", Missing.LINK, "I can’t hear you here", "Android lost its link to Agent. You can speak on Agent’s own page.", "Open Agent")
                asking = Asking.Listening()
            }
            val turns = withContext(Dispatchers.IO) { Chat.turns(ctx, talk) }
            val wav = Mic.listen({ level -> scope.launch { if (asking is Asking.Listening) asking = Asking.Listening(level) } }, { enough })
                ?: return@run unheard()
            asking = Asking.Thinking
            val voices = Speech.voices(ctx) {}
            if (voices.isEmpty()) return@run trouble("", Missing.SPEECH, "Speech isn’t ready yet", "Download Vietnamese or English in Setup. Typing works already.", "Open setup")
            val apps = withContext(Dispatchers.IO) { Actions.apps(ctx) }
            val texts = mutableListOf<List<String>>()
            val quick = withContext(Dispatchers.IO) { Hearing.understand(ctx, wav, apps, Hearing.hints(ctx, apps), voices, texts = texts) }
            if (quick?.command == null && !searching) Refer.spoken(texts, turns)?.let { return@run go(it) }
            // Gemma takes seconds, so it only listens when these words lead nowhere.
            val clear = quick != null && (quick.whole || withContext(Dispatchers.IO) { clear(quick.text, turns) })
            val heard = (if (clear) quick else runCatching { Hearing.byGemma(ctx, wav, apps, texts) }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: quick) ?: return@run unheard()
            heard.command?.takeIf { !searching }?.let { request = Request(heard.text); act(heard.text, it) } ?: Chat.send(ctx, talk, heard.text, spoken = true, web = searching, opening = opening)?.let { go(it) } ?: rest()
        }
    }

    /**
     * Whether Agent knows what to do with [text]: it names an app, is a question that Agent answers itself, or one for the web. "Turn on TikTok pin" doesn't
     * count, because that is how a recogniser hears a setting in the other language.
     */
    private fun clear(text: String, turns: List<Turn>) = searching || opening != null && Pages.asks(text) || !SWITCHES.containsMatchIn(text) && Commands.match(text, emptyList()).let { it !is Command.Play && it !is Command.Control } && (Web.asked(text) || Web.needs(text) || turns.isNotEmpty() && Refer.leans(text) || Actions.appIn(ctx, text) != null || TaskService.own(ctx, text) || TaskService.choices(ctx, text) != null || Plan.saysRide(text) || Watch.asked(text))

    override fun send(text: String, web: Boolean) {
        Voice.typed()
        asking = Asking.Thinking
        run { Chat.send(ctx, talk, text, web = web, opening = opening)?.let { take(it) } ?: rest() }
    }

    /** A request that was typed or corrected, or comes from the chat. */
    fun read(asked: Request) = run { take(asked) }

    private suspend fun take(asked: Request) {
        val command = if (asked.sure && !asked.web) asked.command ?: withContext(Dispatchers.IO) { Commands.match(asked.text, Actions.apps(ctx)) } else null
        if (command != null) { request = asked; act(asked.text, command) }
        else go(if (asked.ready) asked else Chat.understand(ctx, asked.text, withContext(Dispatchers.IO) { Chat.turns(ctx, talk) }, asked.web))
    }

    /** Goes on with a request that is whole. */
    private suspend fun go(next: Request) {
        request = next
        if (next.page) {
            asking = Asking.Task(next.text, null, page = opening?.attached == true, picture = opening?.selected?.value == true, search = true, web = searched(next), picked = searched(next))
            return
        }
        next.answer?.let { return trouble(next.text, Missing.WORDS, "I can’t do that one", it, "Speak") }
        next.command?.takeIf { next.sure && !next.web }?.let { act(next.text, it) } ?: task(next.text)
    }

    /** Nothing is left to ask, and the chat shows what comes of it. */
    private fun rest() { if (stays) asking = Asking.Ready else onStarted() }

    /** A task runs now. Out of sight it leaves the screen to this card. */
    private fun started() { if (TaskService.hidden(ctx)) rest() else onStarted() }

    /** Gets out of the way when the task needs the user's own screen, because Agent would tap on this card instead. */
    fun makeWay(work: Work) { if (stays && work.running && work.app.isNotEmpty() && work.route == Route.REAL && Chat.all.value?.get(talk)?.turns.orEmpty().any { !it.done && it.work?.goal == work.goal }) quit() }

    private suspend fun act(text: String, command: Command) {
        if (command is Command.Set) {
            // Without Shizuku, this and the way through Settings both have to wait for it.
            when {
                !Phone.running() -> trouble(text, Missing.SHIZUKU, "Start Shizuku first", "I need it to change the phone’s settings, and it stops when the phone restarts.", "Open Shizuku")
                Phone.problem() != null -> trouble(text, Missing.PERMISSION, "Allow screen control", "I need it to change the phone’s settings.", "Allow")
                else -> Actions.set(ctx, command)?.let { done(text, it) } ?: also { refused = text; task(text) }
            }
            return
        }
        if (command is Command.Call && !granted(Manifest.permission.READ_CONTACTS)) {
            // The overlay can't ask, so Agent's own page goes on with it.
            askPermission?.invoke(Manifest.permission.READ_CONTACTS) { run { call(text, command) } } ?: open(MainActivity.CHAT, now(text))
            return
        }
        val did = Actions.carryOut(ctx, command)
        when {
            did != null -> done(text, did.text, did.opened, did.quiet)
            command is Command.Call -> call(text, command)
            else -> task(text)
        }
    }

    private suspend fun call(text: String, command: Command.Call) {
        Actions.run(ctx, command)?.let { return done(text, it, opened = true) }
        if (granted(Manifest.permission.READ_CONTACTS)) trouble(text, Missing.PERSON, "Who is ${command.name}?", "I found nobody by that name, or more than one. Correct the name above.", "Try again")
        else trouble(text, Missing.PERSON, "I can’t see your contacts", "Allow contacts for Agent in Setup, so it knows who to call.", "Try again")
    }

    private suspend fun done(text: String, did: String, opened: Boolean = false, quiet: Boolean = false) {
        val own = asked(text)
        Chat.did(ctx.applicationContext, talk, own, Work(text, outcome = Outcome.Answer(did), local = request.local))
        // What was opened is behind this card.
        if (opened || quiet) Voice.silence()
        if (opened) onClose() else rest()
    }

    /** The user's own words for [text]. One that they corrected is their own. */
    private fun asked(text: String) = if (text == request.text) request.asked else text
    /** What the chat says that [text] is, as long as nobody changed it. */
    private fun command(text: String) = request.command?.takeIf { text == request.text }
    /** The request with the [text] that the card shows now. */
    private fun now(text: String) = if (text == request.text) request else request.copy(text = text, asked = text, command = null)

    private fun task(said: String) {
        // With one app for it there is nothing to choose, and the user still sees which one it is.
        val text = TaskService.choices(ctx, said)?.second?.singleOrNull()?.let { Purpose.on(said, it) } ?: said
        request = request.copy(text = text)
        asking = about(text, first = !prefs.getBoolean("explained", false))
    }

    /** The user picked a web search for it, or said so. */
    private fun searched(asked: Request) = asked.web || Web.asked(asked.text)

    private fun about(text: String, first: Boolean): Asking.Task {
        // Someone who picked a search doesn't want an app's own way. Only what is private keeps its way beside it.
        val picked = request.web || Web.asked(text)
        val app = !picked || Chat.personal(ctx, text)
        return Asking.Task(text, if (app) app(text) else null, app && Watch.asked(text), first, here = request.local || TaskService.here(ctx, text), local = Gemma.ready(ctx),
        calendar = TaskService.calendar(ctx, text), photos = TaskService.photos(ctx, text), memory = TaskService.memory(ctx, text), choices = if (app) TaskService.choices(ctx, text) else null,
        service = TaskService.services(ctx, text).takeIf { it.isNotEmpty() }?.joinToString(" and ") { it.name }, finder = !request.local && TaskService.services(ctx, text).any { it.gemini },
        search = !request.phone && !request.local && !simple(text), web = picked || Web.needs(text), picked = picked, simple = simple(text), kept = request.phone)
    }

    private fun simple(text: String) = !request.web && !Web.asked(text) && text != refused && (command(text) ?: Commands.match(text, Actions.apps(ctx))) != null

    /** The user chose [app] for a request that names none. */
    override fun choose(app: String) {
        val now = asking as? Asking.Task ?: return
        val purpose = now.choices?.first ?: return
        TaskService.chose(ctx, purpose, app)
        // It stops Shizuku when it opens, so Agent can't work in it.
        if (CLOSED.containsMatchIn(app)) { Actions.run(ctx, Command.OpenApp(app)); return onClose() }
        val text = Purpose.on(now.text, app)
        request = request.copy(text = text, asked = asked(now.text))
        asking = about(text, now.first)
        // The first time, the user still has to read what Google gets.
        if (!now.first || (asking as Asking.Task).here) start()
    }

    /** Photos are looked for in Google Photos and mails in Gmail, also when the request doesn't say so. */
    private fun app(text: String) = if (TaskService.photos(ctx, text)) "Google Photos" else if (TaskService.choices(ctx, text) != null || TaskService.memory(ctx, text)) null else if (TaskService.mails(ctx, text)) "Gmail" else Actions.appFor(ctx, text)?.first

    override fun edit(text: String) {
        asking = when (val now = asking) {
            is Asking.Task -> if (now.page || now.picture) now.copy(text = text) else about(text, now.first)
            is Asking.Trouble -> now.copy(text = text)
            else -> return
        }
    }

    override fun start() {
        val now = asking as? Asking.Task ?: return
        asking = now.copy(checking = true)
        run {
            val text = now.text.trim()
            // A correction can have made it a simple command.
            // One that the phone didn't take directly came back here, and goes through Settings now.
            (if (now.picked) null else command(text) ?: withContext(Dispatchers.IO) { Commands.match(text, Actions.apps(ctx)) })?.takeIf { it !is Command.Set || text != refused }?.let { return@run act(text, it) }
            if (now.memory) return@run begin(text)
            if (now.service != null) return@run if (Gemma.ready(ctx)) begin(text) else trouble(text, Missing.MODEL, "I can’t do this one yet", "Gemma reads what ${now.service} says, and it isn’t on this phone. Download it in Setup.", "Open Setup")
            if (now.calendar || Plan.saysRide(text) && Agenda.event(text)) {
                val go = { if (now.calendar) begin(text) else start(text, now) }
                return@run when {
                    Calendar.allowed(ctx) -> go()
                    // The overlay can't ask, so Agent's own page goes on with it.
                    askPermission == null -> open(MainActivity.CHAT, now(text))
                    else -> askPermission.invoke(Manifest.permission.READ_CALENDAR) {
                        // A ride goes on without it, and asks where to.
                        if (Calendar.allowed(ctx) || !now.calendar) go()
                        else trouble(text, Missing.PERSON, "I can’t see your calendar", "Allow the calendar for Agent in Setup. What it says stays on this phone.", "Try again")
                    }
                }
            }
            start(text, now)
        }
    }

    private fun begin(text: String) = if (Chat.busy()) busy(text) else withNotifications {
        Chat.follow(ctx, talk, asked(text), text, request.local)
        TaskService.begin(ctx, text, request.local)
        started()
    }

    /** The request stays on the card, so that nothing is lost while another one runs. */
    private fun busy(text: String) = trouble(text, Missing.BUSY, "I’m still working", "I do one thing at a time, and I’m on ${Chat.current()}. Stop that to start this one, or wait until it’s done.", "Stop it")

    private fun start(text: String, now: Asking.Task) {
        run {
            when {
                Phone.problem() != null && !Phone.running() ->
                    trouble(text, Missing.SHIZUKU, "Start Shizuku first", "It lets me work inside other apps, and it stops when the phone restarts. Apps, timers and calls still work.", "Open Shizuku")
                Phone.problem() != null -> trouble(text, Missing.PERMISSION, "Allow screen control", "I need it to work in ${now.app}.", "Allow")
                now.here && !now.photos && !Gemma.ready(ctx) -> trouble(text, Missing.MODEL, "I can’t do this one yet", "What ${now.app} shows stays on this phone, so Gemini doesn’t get it, and Gemma isn’t on this phone. Download it in Setup.", "Open Setup")
                !now.here && !now.local && !signedIn() -> trouble(text, Missing.SIGN_IN, "Sign in to Gemini first", "It does the tapping inside ${now.app}. Apps, timers and calls work without it.", "Sign in")
                else -> {
                    if (!now.here) prefs.edit().putBoolean("explained", true).apply()
                    begin(text)
                }
            }
        }
    }

    @Composable override fun PageChip() {
        val card = opening ?: return
        val page = card.page.collectAsState().value
        // Collected values can come a frame late. The card counts what it shows as seen, so the preview has to be there from its first frame.
        val image = card.picture.collectAsState().value ?: card.picture.value
        val chosen by card.chosen.collectAsState()
        val picked by card.selected.collectAsState()
        val task = asking as? Asking.Task
        val selected = task?.picture ?: picked
        if (page?.kind == PageKind.PRIVATE || page == null && image == null) return
        fun update() {
            // A tap on a chip puts it in, also after both were taken off.
            val tapped = card.selected.value || card.attached && page?.kind == PageKind.OPEN
            if (task == null || !task.page && !task.picture && !tapped) return
            asking = if (card.attached || card.selected.value) {
                request = request.copy(page = true)
                Asking.Task(task.text, null, page = card.attached, picture = card.selected.value, search = true, web = searched(request), picked = searched(request))
            } else {
                request = request.copy(page = false)
                about(task.text, task.first)
            }
        }
        io.github.andrewhnn.agent.ui.PageChip(page?.label, page?.web == true, page?.kind == PageKind.PHONE, chosen,
            // Someone who took it off can still put it back.
            image.takeIf { task == null || task.page || task.picture || card.manual == false }, selected, togglePicture = {
                if (task?.checking != true) {
                    card.manual = !selected
                    card.selected.value = !selected
                    if (!selected && page?.kind == PageKind.PHONE) card.attached = false
                    update()
                }
            }) {
            if (task?.checking != true) {
                card.attached = !chosen
                card.textOff = chosen
                card.consent = !chosen
                if (page?.kind == PageKind.PHONE) {
                    card.manual = false
                    card.selected.value = false
                }
                update()
            }
        }
    }

    override fun withoutPage() {
        opening?.attached = false
        opening?.consent = false
        opening?.manual = false
        opening?.selected?.value = false
        toGemini(false, without = true)
    }

    override fun askGemini(shown: Asking.Task) { if (!shown.kept && still(shown)) toGemini(web = false) }
    override fun searchWeb(shown: Asking.Task) { if (shown.search && still(shown)) toGemini(web = true) }

    /** Two quick taps, on a chip and then on the button, can come before the card shows what the first one added. */
    private fun still(shown: Asking.Task) = (asking as? Asking.Task)?.let { it.page == shown.page && it.picture == shown.picture && it.text == shown.text && !it.checking } == true

    private fun toGemini(web: Boolean, without: Boolean = false) {
        val now = asking as? Asking.Task ?: return
        val picture = !without && now.picture
        if (picture && opening?.picture?.value == null) return
        asking = now.copy(checking = true)
        run {
            val text = now.text.trim()
            // It can have been corrected into one that goes back to a private answer.
            if (Chat.back(ctx, talk, text)) return@run trouble(text, Missing.PERSON, "Google doesn’t get this one", Chat.KEPT, "Try again")
            // Comes back as the same one after the sign-in.
            request = now(text).copy(web = web)
            if (!signedIn()) return@run trouble(text, Missing.SIGN_IN, "Sign in to Gemini first", "It answers questions like this one.", "Sign in")
            // Only from a card that said so. The others promise that Google gets the question alone.
            val card = opening?.takeIf { !without && (picture || now.page && it.page.value?.kind == PageKind.OPEN) }
            if (card != null) card.consent = card.attached
            withNotifications {
                Chat.ask(ctx, talk, text, web, opening = card, picture = picture, page = now.page)
                // What comes after a question without the page is about that one.
                if (card != null) card.sent(picture) else opening?.leave()
                rest()
            }
        }
    }

    override fun fix(kind: Missing) {
        val text = (asking as? Asking.Trouble)?.text.orEmpty()
        when (kind) {
            Missing.WORDS -> speak()
            Missing.PERSON -> read(now(text))
            Missing.MIC -> { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); onClose() }
            Missing.SPEECH, Missing.MODEL -> open(MainActivity.SETUP, null)
            Missing.LINK -> open(MainActivity.CHAT, null)
            Missing.SIGN_IN -> open(MainActivity.SIGN_IN, now(text))
            Missing.SHIZUKU -> {
                open(MainActivity.CHAT, now(text))
                ctx.packageManager.getLaunchIntentForPackage(Phone.SHIZUKU)?.let(ctx::startActivity)
            }
            Missing.BUSY -> { if (Chat.busy()) TaskService.stop(ctx); read(now(text).copy(ready = true)) }
            Missing.PERMISSION -> { task(text); Phone.askPermission() }
        }
    }

    override fun enough() { enough = true }
    override fun close() {
        // What was asked before is still there to read, and to ask on.
        if (stays && Chat.all.value?.get(talk) != null && asking != Asking.Ready) { halt(); asking = Asking.Ready } else quit()
    }
    override fun quit() { halt(); onClose() }
    override fun whole() { Voice.move(); open(MainActivity.CHAT, null) }
    fun halt() { job?.cancel() }
    /** Agent never listens when its card is out of sight. */
    fun left() { if (asking is Asking.Listening) quit() }

    // What the turns of the chat offer, on the assistant's card

    override fun stop() = TaskService.stop(ctx)
    override fun allow(yes: Boolean) = TaskService.answer(ctx, yes)
    override fun open(work: Work) { if (work.parked) TaskService.open(ctx) else Actions.run(ctx, Command.OpenApp(work.app)); quit() }
    override fun answer(work: Work, answer: String, remember: Boolean) = Voice.hush().let { Chat.answer(ctx, talk, work, answer, remember)?.let { started() } ?: Unit }
    override fun again(work: Work) { Voice.typed(); read(Request(work.goal, local = work.local, phone = work.local, ready = true)) }
    override fun afresh(work: Work) { Trails.refuse(ctx, work.trail); again(work) }
    override fun stopAsking() { Voice.hush(); Chat.stop(ctx, talk) }
    override fun hush() = Voice.hush()
    override fun signIn() = open(MainActivity.SIGN_IN, null)
    override fun link(address: String) {
        // Without a browser there is nothing to open it with.
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onSuccess { quit() }
    }

    /** Agent's own page keeps the [request] until the user comes back to it. This card isn't among the recent apps. */
    private fun open(page: String, request: Request?) {
        quit()
        MainActivity.request = request
        MainActivity.chat = talk
        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.PAGE, page))
    }

    /** The steps and Stop are in a notification. A no doesn't keep the task from starting. */
    private fun withNotifications(start: () -> Unit) {
        if (granted(Manifest.permission.POST_NOTIFICATIONS) || askPermission == null) start() else askPermission.invoke(Manifest.permission.POST_NOTIFICATIONS, start)
    }

    private fun granted(permission: String) = ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    private suspend fun signedIn() = withContext(Dispatchers.IO) { runCatching { Agy.signedIn(ctx) }.getOrDefault(false) }
    private fun unheard() = trouble("", Missing.WORDS, "I didn’t hear anything", "Tap Speak and say it once more.", "Speak")
    private fun trouble(text: String, kind: Missing, title: String, why: String, fix: String) { asking = Asking.Trouble(text, title, why, fix, kind) }

    /** One thing at a time: the next step ends the one before. */
    private fun run(step: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch {
            try { step() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                trouble("", Missing.WORDS, "That didn’t work", e.message ?: e.toString(), "Speak")
            }
        }
    }

}

private val SWITCHES = Regex("^(?:please )?(?:turn|switch|enable|disable|bật|tắt)(?![\\p{L}])", RegexOption.IGNORE_CASE)

/** Xanh SM. The user has a tool on the phone that hides Shizuku from it. */
private val CLOSED = Regex("^(?:xanh|green) ?sm", RegexOption.IGNORE_CASE)

/** The fastest and most accurate Gemini in the tests on the Fold, by agy's name for it. */
const val GEMINI = "gemini-4-hydrogen-low"

/**
 * The card for a request in the chat [talk], over what is on the screen. It listens, unless [typed] has the words already. [askPermission] asks Android
 * for a permission and then goes on. With [web] what it hears is a web search. It is null in the assistant's overlay, which can't ask, and there the card is the whole chat until the user closes it.
 * Over Agent's own page [onStarted] is called when the chat behind the card shows how it goes on.
 */
@Composable
fun AskSheet(talk: Long, typed: Request?, web: Boolean, onClose: () -> Unit, onStarted: () -> Unit, askPermission: ((String, () -> Unit) -> Unit)?, opening: Opening? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    // The card sinks first, and only then the caller takes it away.
    fun leave(then: () -> Unit) { if (!leaving) { leaving = true; scope.launch { delay(LEAVE_MS); then() } } }
    val asker = remember { Asker(ctx, scope, talk, { leave(onClose) }, { leave(onStarted) }, askPermission, listens = typed == null, opening = opening) }
    val pull = backGesture(true, asker::quit)
    LaunchedEffect(typed) {
        // An empty window gets no frames, so Agent doesn't listen until its card has had two.
        if (typed == null) { repeat(2) { withFrameNanos {} }; if (!leaving) asker.speak(web) } else asker.read(typed)
    }
    LaunchedEffect(Unit) { Work.now.collect { asker.makeWay(it) } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            // The assistant's window starts over each time, but nothing is redrawn in it once it is hidden, so its work has to end here. Tasks and Gemini's answers go on without it.
            if (event == Lifecycle.Event.ON_STOP) { if (askPermission == null) asker.halt() else asker.left(); Player.cut() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); asker.halt() }
    }
    // While it listens or thinks, and while the chat on it waits for Gemini.
    val moving = asker.asking is Asking.Listening || asker.asking == Asking.Thinking || askPermission == null && Chat.all.collectAsState().value?.get(talk)?.waiting == true
    Rising(leaving, asker::quit, pull) { Melting(moving) {
        // The empty click keeps a tap on the card from closing it.
        val place = Modifier.safeDrawingPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp).widthIn(max = 600.dp).clickable(remember { MutableInteractionSource() }, null) {}
        if (askPermission != null) AskCard(asker.asking, asker, place) else {
            val chats by Chat.all.collectAsState()
            val work by Work.now.collectAsState()
            val heard by Voice.now.collectAsState()
            ReadAloud(talk)
            ChatCard(chats?.get(talk)?.turns.orEmpty(), work, asker.asking, asker, asker, place, heard)
        }
    } }
}

/** Reads the answers of the chat [talk] aloud while this is on the screen, as far as the user wants that. Null is no chat. */
@Composable
fun ReadAloud(talk: Long?) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(talk, lifecycle) { if (talk != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { Voice.follow(ctx, talk) } }
    // Otherwise the screen goes dark in the middle of a longer answer, and the chat with it.
    val view = LocalView.current
    val heard by Voice.now.collectAsState()
    DisposableEffect(view, heard != null) { view.keepScreenOn = heard != null; onDispose { view.keepScreenOn = false } }
}
