package io.github.andrewhnn.agent.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.AtomicFile
import android.util.Log
import io.github.andrewhnn.agent.Actions
import io.github.andrewhnn.agent.Agy
import io.github.andrewhnn.agent.AgyService
import io.github.andrewhnn.agent.page.Opening
import io.github.andrewhnn.agent.page.Kind
import io.github.andrewhnn.agent.page.Pages
import io.github.andrewhnn.agent.page.Route
import io.github.andrewhnn.agent.page.parts
import io.github.andrewhnn.agent.Calendar
import io.github.andrewhnn.agent.Command
import io.github.andrewhnn.agent.Commands
import io.github.andrewhnn.agent.Entry
import io.github.andrewhnn.agent.Gemma
import io.github.andrewhnn.agent.Profile
import io.github.andrewhnn.agent.task.Mails
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Past
import io.github.andrewhnn.agent.task.Phone
import io.github.andrewhnn.agent.task.Photos
import io.github.andrewhnn.agent.task.Pick
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.TaskService
import io.github.andrewhnn.agent.task.Work
import io.github.andrewhnn.agent.task.watch.Watch
import io.github.andrewhnn.agent.task.watch.WatchService
import io.github.andrewhnn.agent.voice.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * The chats. Each time the user calls Agent up a new one begins, and everything they ask until they close it is a turn of it. Simple commands and questions about the calendar, photos, mails, the user's
 * services and what was on the screen are done by Agent itself, tasks inside apps go through a card that says what Google gets, and any other message goes to Gemini. The chats are Agent's whole
 * history. They are kept on the phone and never logged.
 */
object Chat {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var talks: Talks? = null
    private val mutable = MutableStateFlow<Talks?>(null)
    /** Null until [load]. */
    val all: StateFlow<Talks?> = mutable.asStateFlow()

    fun start(ctx: Context) { scope.launch(Dispatchers.IO) { load(ctx) } }

    /** A file that can't be read counts as empty. */
    @Synchronized fun load(ctx: Context): Talks {
        talks?.let { return it }
        set(runCatching { Talks.of(JSONObject(file(ctx).readFully().decodeToString())) }.getOrDefault(Talks()))
        // Before there were chats, the first page listed single requests, in a file of their own.
        val old = AtomicFile(File(ctx.filesDir, "history.json"))
        if (old.baseFile.exists()) {
            // One that can't be read doesn't take the others with it. A file that can't be read at all stays.
            runCatching { JSONArray(old.readFully().decodeToString()) }.getOrNull()?.let { all ->
                set(talks!!.join(List(all.length()) { runCatching { Entry.of(all.getJSONObject(it)) }.getOrNull() }.filterNotNull()))
                if (save(ctx)) old.delete()
            }
        }
        WatchService.lost(ctx).takeIf { it.isNotEmpty() }?.let { set(talks!!.unwatched(it)); save(ctx) }
        sweep(ctx)
        release(ctx)
        return talks!!
    }

    @Synchronized private fun set(next: Talks) { talks = next; mutable.value = next }

    /** The id for a new chat. It begins with the first turn that gets it. */
    fun begin() = fresh()

    /** What was asked in the chat [talk]. */
    fun turns(ctx: Context, talk: Long) = load(ctx).get(talk)?.turns.orEmpty()

    /** Forgets the chat [talk]. */
    fun drop(ctx: Context, talk: Long) { stop(ctx, talk); alter(ctx) { it.drop(talk) } }
    /** Forgets the one turn [turn]. */
    fun remove(ctx: Context, turn: Long) = alter(ctx) { it.remove(turn) }
    /** Forgets every chat, so that Gemini starts from nothing too. */
    fun clear(ctx: Context) { all.value?.all?.forEach { stop(ctx, it.id) }; alter(ctx) { it.copy(all = emptyList()) } }

    @Synchronized private fun alter(ctx: Context, how: (Talks) -> Talks) { load(ctx); set(how(talks!!)); val app = ctx.applicationContext; scope.launch(Dispatchers.IO) { save(app) } }

    /** Ends what the chat [talk] waits for: Gemma, which reads a follow-up, or Gemini's answer. */
    fun stop(ctx: Context, talk: Long) {
        val waiting = mutable.value?.get(talk)?.turns.orEmpty().filter { !it.done && it.work == null }
        for (turn in waiting) if (turn.reading) reading[turn.id]?.cancel() else AgyService.stop(ctx)
    }
    /** The turns that Gemma reads, and their jobs. */
    private val reading = ConcurrentHashMap<Long, Job>()
    /** Two Gemmas don't fit in memory, so one follow-up waits for the other. */
    private val gemma = Mutex()

    /** Work.now already says busy, so only a reader that started before the task can still have Gemma. */
    suspend fun beforeTask() = gemma.withLock { Unit }

    /**
     * What a follow-up means after [all] that was asked before, for the card and the chat. Gemma only reads them when [text] seems to need it, and [onRead] is called before that,
     * because it takes some seconds. When Gemma can't read them, what follows an answer from the phone is marked as such, so that it doesn't go to Gemini.
     * With [web] the user wants a search, and only what is private has another way.
     */
    suspend fun understand(ctx: Context, text: String, all: List<Turn>, web: Boolean = false, onRead: () -> Unit = {}): Request = read(ctx, text, all, web, onRead).copy(web = web)

    private suspend fun read(ctx: Context, text: String, all: List<Turn>, web: Boolean, onRead: () -> Unit): Request = withContext(Dispatchers.IO) {
        val alone = Request(text, ready = true)
        val turns = all.filter { it.answered }
        if (turns.isEmpty()) return@withContext Refer.nothing(text) ?: alone
        fun whole(goal: String) = way(ctx, goal, web) != Way.GEMINI
        // A search is never the answer to a question of Agent's.
        Refer.code(text, turns, { TaskService.own(ctx, it) }, { TaskService.calendar(ctx, it) }, { web || whole(it) })?.let { return@withContext it }
        // Gemini knows its own turns, so what follows them there needs no reading.
        val last = turns.last().work
        val leans = Refer.leans(text)
        val private = last != null && (last.local || TaskService.own(ctx, last.goal))
        val near = private && !whole(text) && (Refer.near(text, last!!) || Refer.back(text))
        // It isn't the last answer, so nobody can tell for sure what is meant.
        if (last == null && Refer.further(text, turns) { it.local || TaskService.own(ctx, it.goal) }) return@withContext alone.copy(phone = true)
        if (!leans && !near || last == null && !whole(text)) return@withContext alone
        val unread = if (last == null) alone else alone.copy(phone = true)
        if (busy() || !Gemma.npuReady(ctx)) return@withContext unread
        onRead()
        val answer = try { gemma.withLock { if (busy()) return@withContext unread; Gemma.openNpu(ctx, small = true).engine.use { engine -> ensureActive(); Gemma.decide(engine, Refer.RULES, Refer.situation(text, turns, Plan.now()), Refer.SHAPE) } } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("AgentProbe", "The follow-up couldn't be read", e); return@withContext unread }
        ensureActive()
        if (Plan.json(answer)?.optString("request").isNullOrBlank()) return@withContext unread
        Refer.read(answer, text, turns) { TaskService.here(ctx, it) }.let { if (private) Refer.guarded(it, text, last!!) else it }.also {
            if (Log.isLoggable("AgentProbe", Log.DEBUG)) Log.i("AgentProbe", "A follow-up of ${text.length} characters became ${it.text.length}, local ${it.local}, phone ${it.phone}")
        }
    }

    /**
     * Whether [text] goes back to a private answer of the chat [talk], so that Google must not get it. For words that the user corrected on the card,
     * which nobody has read as a follow-up.
     */
    suspend fun back(ctx: Context, talk: Long, text: String): Boolean = withContext(Dispatchers.IO) {
        val turns = turns(ctx, talk).filter { it.answered }
        fun private(work: Work) = work.local || TaskService.own(ctx, work.goal)
        val last = turns.lastOrNull()?.work ?: return@withContext Refer.further(text, turns, ::private)
        private(last) && (Refer.back(text) || Refer.echoes(text, last))
    }

    /** Whether [goal] asks for something of the user's own. Even with a search picked, they see on the card first what would go to Google. */
    fun personal(ctx: Context, goal: String) = TaskService.here(ctx, goal) || Mails.asks(goal) || Photos.asks(goal) || MESSAGES.containsMatchIn(Past.plain(goal))
    /** They are in many apps, so a question about them often names none. */
    private val MESSAGES = Past.words("(?:my|unread) (?:new |last )?(?:messages?|texts?|chats?)|(?:messages?|texts?) from|tin nhắn (?:của|từ|với|mới)")

    private fun way(ctx: Context, goal: String, web: Boolean) =
        if (web) { if (personal(ctx, goal)) Way.APP else Way.GEMINI }
        // Several apps can do it, and the card asks which.
        else if (TaskService.choices(ctx, goal) != null) Way.APP
        else Follow.way(goal, Actions.appFor(ctx, goal)?.first, TaskService.own(ctx, goal), Watch.asked(goal) || Plan.saysRide(goal))

    /**
     * Takes a message for the chat [talk]. Returns what needs the card for a new request, which asks for what is missing and says what Google gets, or null when there is nothing left to ask.
     * One that was [spoken] can be misheard. So a command in it only runs where [io.github.andrewhnn.agent.Hearing] found it, and Google only gets it without a tap when it follows an answer of Gemini's.
     * With [web] the user picked a web search. Then the words are never a command.
     */
    suspend fun send(ctx: Context, talk: Long, text: String, spoken: Boolean = false, web: Boolean = false, opening: Opening? = null): Request? {
        val id = fresh()
        val search = web || Web.asked(text)
        var shown = false
        return try { route(ctx, talk, text, spoken, search, id, opening) { shown = true } } catch (e: CancellationException) {
            // The user stopped it, or left. What they asked stays, unless it was done already, or the user removed it from the chat.
            withContext(NonCancellable + Dispatchers.IO) { if (!shown || load(ctx).with(id) != null) keep(ctx, talk, text, "Stopped.", id, search) }
            currentCoroutineContext().ensureActive()
            null
        }
    }

    /** Keeps a message that nothing came of, and [why]. The user can ask it again from there. */
    @Synchronized fun keep(ctx: Context, talk: Long, text: String, why: String, id: Long = fresh(), web: Boolean = false) {
        load(ctx)
        if (talks!!.with(id)?.turns?.first { it.id == id }?.reading == false) return
        add(ctx, talk, Turn(id, text, web = web, trouble = why, done = true))
    }

    private suspend fun route(ctx: Context, talk: Long, text: String, spoken: Boolean, web: Boolean, id: Long, opening: Opening?, again: Boolean = false, onShown: () -> Unit): Request? {
        val turns = withContext(Dispatchers.IO) { turns(ctx, talk) }
        val command = if (web) null else withContext(Dispatchers.IO) { Commands.match(text, Actions.apps(ctx)) }
        // What comes after it is about that, not about the picture.
        if (command != null) opening?.leave()
        if (command != null) return if (!spoken && simple(ctx, talk, text, text, command, id)) null else Request(text)
        // "Try again" after a question about the page is that question once more.
        if (opening != null && (opening.attached || opening.pictured) && !web && Refer.again(text))
            turns.lastOrNull { it.id != id }?.takeIf { (it.work == null || it.id in opening.history) && !Refer.again(it.asked) }
                ?.let { return route(ctx, talk, it.asked, spoken, it.web, id, opening, true, onShown) }
        val follow = opening?.pictured == true && (again || Refer.leans(text))
        if (opening != null && (opening.attached || follow || opening.manual == true || Pages.asks(text))) {
            val answered = turns.filter { it.answered }
            val other = withContext(Dispatchers.IO) {
                val message = Pages.message(text) && !Watch.asked(text) && !Plan.saysRide(text) && !TaskService.calendar(ctx, text) && !TaskService.memory(ctx, text)
                !web && (way(ctx, text, false) != Way.GEMINI && !message ||
                    Refer.code(text, answered, { TaskService.own(ctx, it) }, { TaskService.calendar(ctx, it) }, { way(ctx, it, false) != Way.GEMINI }) != null)
            }
            fun sees() = opening.sees(text, follow, answered.isNotEmpty(), again)
            // Someone who put the picture in for a search wants it to go along. Without that a search is about the words.
            val both = web && (opening.manual == true || again && opening.pictured && opening.manual == null) && withContext(Dispatchers.IO) { way(ctx, text, true) } == Way.GEMINI
            if (!other && !web && (answered.isEmpty() || Pages.explicit(text))) opening.await(::sees)
            val page = opening.page.value
            val picture = opening.picture.value != null && (if (web) both else sees())
            val kind = if (picture) Kind.OPEN else page?.kind
            when (val route = Pages.route(text, kind, opening.attached, opening.consent, answered.isNotEmpty(), web && !picture, other, picture)) {
                Route.USUAL -> Unit
                Route.MISSING, Route.PRIVATE -> {
                    val answer = if (page == null) opening.why() else "I don’t read this screen of ${page.label}. It’s private, or the app protects it."
                    did(ctx, talk, text, Work(text, outcome = Outcome.Answer(answer)), id)
                    return null
                }
                Route.PHONE -> {
                    opening.attached = true
                    local(ctx, opening, text, id, turns)
                    opening.leave()
                    return null
                }
                Route.CONFIRM, Route.GEMINI -> {
                    if (back(ctx, talk, text)) {
                        did(ctx, talk, text, Work(text, local = true, outcome = Outcome.Failed(KEPT)), id)
                        return null
                    }
                    opening.choose(picture)
                    if (route == Route.CONFIRM) return Request(text, ready = true, page = true, web = web)
                    ask(ctx, talk, text, web || Web.needs(text) || Web.goesOn(text, answered.lastOrNull()), id, opening)
                    // Only a tap sends a picture, so this one was about the text.
                    opening.leave()
                    return null
                }
            }
        }
        // What comes next is about this answer, not about the picture.
        opening?.leave()
        val request = try { coroutineScope {
            reading[id] = coroutineContext.job
            understand(ctx, text, turns, web) { add(ctx, talk, Turn(id, text, web = web, reading = true)); onShown() }.let { if (spoken) it.aloud() else it }
        } } finally { reading.remove(id) }
        request.answer?.let { said -> withContext(Dispatchers.IO) { add(ctx, talk, Turn(id, text, done = true, work = Work(request.text, outcome = Outcome.Failed(said)))) }; return null }
        fun card() = request.also { undo(ctx, id) }
        // What a search would be about is only known on the phone.
        if (web && request.phone) { withContext(Dispatchers.IO) { add(ctx, talk, Turn(id, text, done = true, work = Work(request.text, outcome = Outcome.Failed(KEPT), local = true))) }; return null }
        request.command?.let { return if (request.sure && simple(ctx, talk, text, request.text, it, id)) null else card() }
        val goal = request.text
        // Gemma worked it out, so the user says yes first.
        if (!web && withContext(Dispatchers.IO) { Commands.match(goal, Actions.apps(ctx)) } != null) return card()
        when (withContext(Dispatchers.IO) { way(ctx, goal, web) }) {
            Way.APP -> return card()
            Way.OWN -> {
                if (!withContext(Dispatchers.IO) { ready(ctx, goal) }) return card()
                // Repeating an answer of its own does no harm.
                follow(ctx, talk, text, goal, request.local, id)
                if (!busy()) TaskService.begin(ctx, goal, request.local)
            }
            // Gemini gets the user's own words, and knows its own turns. What is missing in them can only come from the phone, and stays there.
            Way.GEMINI -> if (request.phone) withContext(Dispatchers.IO) { add(ctx, talk, Turn(id, text, done = true, work = Work(goal, outcome = Outcome.Failed(KEPT), local = true))) }
                else if (spoken && turns.lastOrNull { it.answered }.let { it == null || it.work != null || System.currentTimeMillis() - it.id > Refer.JUST_MS }) return card()
                else ask(ctx, talk, text, web || Web.needs(text) || Web.goesOn(text, turns.lastOrNull { it.answered }), id)
        }
        return null
    }

    /** Does a simple [command]. False when something is missing for it, or the phone didn't take it. */
    private suspend fun simple(ctx: Context, talk: Long, asked: String, goal: String, command: Command, id: Long = fresh()): Boolean {
        if (command is Command.Call && ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return false
        // The card asks for Shizuku.
        if (command is Command.Set && Phone.problem() != null) return false
        // To its end, so that the chat never says "Stopped." about something that was done.
        return withContext(NonCancellable) {
            val answer = Actions.carryOut(ctx, command) ?: return@withContext false
            did(ctx, talk, asked, Work(goal, outcome = Outcome.Answer(answer.text)), id)
            if (answer.quiet) Voice.silence()
            true
        }
    }

    /** Keeps something that was done at once. */
    suspend fun did(ctx: Context, talk: Long, asked: String, work: Work, id: Long = fresh()) = withContext(NonCancellable + Dispatchers.IO) { add(ctx, talk, Turn(id, asked, done = true, work = work)) }

    /** Whether nothing is missing for a question of Agent's own. What is missing for the memory of the screen, the answer says. A service only needs Gemma. Photos and mails are looked for in their apps. */
    private fun ready(ctx: Context, goal: String) = if (TaskService.memory(ctx, goal)) true
        else if (TaskService.services(ctx, goal).isNotEmpty()) Gemma.npuReady(ctx)
        else if (TaskService.calendar(ctx, goal)) Calendar.allowed(ctx)
        else Phone.problem() == null && (TaskService.photos(ctx, goal) || Gemma.npuReady(ctx))

    /** Keep the engine under the same lock as a follow-up. Only the answer goes in the chat. */
    private fun local(ctx: Context, opening: Opening, text: String, id: Long, turns: List<Turn>) {
        val app = ctx.applicationContext
        val prior = turns.filter { it.id in opening.history && it.work?.outcome is Outcome.Answer }.takeLast(3)
        opening.history.add(id)
        scope.launch {
            reading[id] = coroutineContext.job
            try {
                withContext(Dispatchers.IO) { add(app, opening.talk, Turn(id, text, reading = true)) }
                val answer = withContext(Dispatchers.IO) {
                    gemma.withLock {
                        if (busy()) return@withLock "Gemma is busy on this phone. Try again when the task ends."
                        if (!Gemma.npuReady(app)) return@withLock "Download Gemma in Setup to ask about this page on your phone."
                        val earlier = prior.map { "User: ${it.asked}\nAnswer: ${it.work?.outcome?.text}" }
                        val part = opening.page.value?.phone(text, earlier.joinToString("\n")) ?: return@withLock "The page has closed."
                        if (part.empty) return@withLock "The first line is too long to read on this phone."
                        Gemma.openNpu(app, small = true).engine.use {
                            ensureActive()
                            part.answer(Gemma.answer(it, emptyList(), part.prompt).ifBlank { "Gemma gave no answer." })
                        }
                    }
                }
                finishLocal(app, id, text, answer)
            } catch (e: CancellationException) {
                finishLocal(app, id, text, "Stopped.")
            } catch (e: Exception) {
                finishLocal(app, id, text, "Gemma couldn’t answer on this phone.")
            } finally { reading.remove(id) }
        }
    }

    private suspend fun finishLocal(ctx: Context, id: Long, text: String, answer: String) = withContext(NonCancellable + Dispatchers.IO) {
        change(id) { it.copy(done = true, reading = false, work = Work(text, local = true, outcome = Outcome.Answer(answer))) }
        store(ctx)
    }

    // The service looks up the opening by turn id. Closing it drops the page even if the service hasn't started.
    private class Attachment(val opening: Opening, val text: Boolean, val picture: Boolean)
    private val pages = ConcurrentHashMap<Long, Attachment>()
    fun usingPicture(id: Long) = pages[id]?.picture == true
    /** What Gemini gets of the picture, or null once the card has closed. */
    fun picture(id: Long): List<ByteArray>? {
        val opening = pages[id]?.takeIf { it.picture }?.opening ?: return null
        opening.parts?.let { return it }
        opening.keep(opening.picture.value?.parts() ?: return null)
        return opening.parts
    }
    private val held = mutableMapOf<String, Long>()
    private val cleaning = Mutex()
    /** The page question that may take back its note, because no earlier page still waits for its copy. Another one can still hear from agy after it has ended. */
    private var noting: Long? = null

    fun page(id: Long) = pages[id]?.takeIf { it.text }?.opening?.page?.value
    fun usingPage(id: Long) = pages.containsKey(id)
    @Synchronized fun marked(id: String?) = id != null && talks?.clean?.contains(id) == true
    /** The conversations that have the page's text. One that got only a picture doesn't, and they all go with their card. */
    private val texts = ConcurrentHashMap.newKeySet<String>()
    fun told(id: String?) = id != null && id in texts
    fun tell(id: String?) { if (id != null) texts += id }

    /** Notes on disk that a page is about to go to agy, so that its copy also goes when Agent is killed meanwhile. Null when that can't be written: then the page must not go. What it returns takes the note back, for when agy didn't even start. */
    @Synchronized fun note(ctx: Context, turn: Long, conversation: String?): (() -> Unit)? {
        val old = load(ctx)
        val there = Agy.conversations(ctx) ?: error("agy's folder can't be read")
        set(old.swept(there).noted(there, conversation))
        if (!save(ctx)) { set(old); return null }
        noting = turn.takeIf { old.before == null }
        val opening = pages[turn]?.opening
        if (conversation != null && opening != null && !opening.closed) held[conversation] = opening.talk
        return { synchronized(this) {
            set(talks!!.unsent(old, conversation))
            if (!marked(conversation)) held.remove(conversation)
            save(ctx)
        } }
    }

    /** Finds the copy of a page that agy never gave the id of. Call it when no question to agy is running, because its conversation isn't in a chat yet. */
    @Synchronized fun sweep(ctx: Context) {
        val old = talks?.takeIf { it.before != null } ?: return
        val next = old.swept(Agy.conversations(ctx) ?: return)
        if (next != old) { set(next); save(ctx) }
    }

    @Synchronized fun mark(ctx: Context, turn: Long, id: String) {
        val late = turn != noting
        if (id in held && talks?.before?.let { late && id in it } != false) return
        val opening = pages[turn]?.opening
        if (opening != null) held[id] = opening.talk
        set(talks!!.known(id, late))
        // When this fails, the note from before the question is still on disk.
        save(ctx)
        // agy can say it after the question has ended. Then nothing uses the conversation any more.
        if (opening == null) release(ctx)
    }

    @Synchronized fun closed(ctx: Context, talk: Long) {
        if (talk == 0L || talks == null) return
        held.entries.removeAll { it.value == talk }
        release(ctx)
    }

    /** Forget the id before another question can resume it. Retry failed removals on the next start. */
    @Synchronized private fun release(ctx: Context) {
        val state = talks ?: return
        val ids = state.clean - held.keys
        if (ids.isEmpty()) return
        val next = state.forget(ids)
        if (next != state) { set(next); scope.launch(Dispatchers.IO) { save(ctx) } }
        if (pages.isNotEmpty()) return
        val app = ctx.applicationContext
        scope.launch(Dispatchers.IO) {
            cleaning.withLock {
                for (id in ids) {
                    if (!marked(id)) continue
                    if (runCatching { Agy.clean(app, id) }.getOrDefault(false)) synchronized(this@Chat) {
                        set(talks!!.copy(clean = talks!!.clean - id))
                        save(app)
                    }
                }
            }
        }
    }

    /** Gives a question to Gemini, which knows its own earlier answers in this chat and nothing else of it. With [web] it has to search first. */
    fun ask(ctx: Context, talk: Long, text: String, web: Boolean, id: Long = fresh(), opening: Opening? = null, picture: Boolean = false, page: Boolean = true) {
        val app = ctx.applicationContext
        val attachment = opening?.let { Attachment(it, page, picture) }
        scope.launch {
            val talks = withContext(Dispatchers.IO) { load(app) }
            // It answers one question at a time, also when they are in two chats. Its own turn can be there already, from when the follow-up was read.
            val waiting = talks.all.any { t -> t.turns.any { !it.done && it.work == null && !it.reading && it.id != id } }
            withContext(Dispatchers.IO) { add(app, talk, Turn(id, text, web = web, trouble = if (waiting) "Gemini is still answering. Ask again when it’s done." else null, done = waiting)) }
            if (waiting) return@launch
            // It still tidies up after its last answer.
            withTimeoutOrNull(START_MS) { AgyService.state.first { it.working != AgyService.ASKING } }
            // The user can have stopped or removed it meanwhile.
            if (all.value?.with(id)?.turns?.none { it.id == id && !it.done } != false) return@launch
            val conversation = all.value?.resume(talk, opening != null)
            if (attachment != null) pages[id] = attachment
            AgyService.ask(app, id, text, conversation, web)
        }
    }

    /** What agy gets for [text]. A new conversation begins with the rules. */
    fun prompt(text: String, conversation: String?, web: Boolean = false, material: String? = null) = (if (conversation == null) rules() + "\n\n" else "") + (if (web) SEARCH + "\n\n" else "") + (material ?: "Message: $text")
    private const val SEARCH = "The next message needs the web. Search it before you answer, and name the source. When the search finds no answer, say so."

    private fun rules() = """You are the chat in Agent, an assistant app on the user's phone. Answer each message yourself, in its language, in a few short sentences or a short list.
Search the web for whatever can have changed, such as prices, opening hours, news and the weather, and name the source.
Agent itself sees the user's calendar and apps, and does things on the phone. When a message needs one of them, say in one sentence that the user can name the app in their message, for example "on Grab", and Agent will do it.
This conversation started on ${Plan.now(LocalDateTime.now())}."""

    /** What Gemini has written so far. */
    fun wrote(id: Long, text: String, looking: Boolean, searched: Boolean) = change(id) { it.copy(text = text, looking = looking, searched = searched) }

    /** Gemini's turn is over. */
    fun ended(ctx: Context, id: Long, text: String?, conversation: String?, trouble: String?, searched: Boolean = false) {
        synchronized(this) {
            load(ctx)
            // The user may have removed it meanwhile.
            val opening = pages.remove(id)?.opening
            val failed = opening != null && (trouble != null || text == null)
            val lost = text == null && trouble.orEmpty().contains("conversation", ignoreCase = true)
            if (opening != null && opening.closed) held.entries.removeAll { it.value == opening.talk }
            val ours = talks!!.with(id) ?: return release(ctx)
            set(talks!!.each { talk -> if (talk !== ours) talk else talk.copy(
                // One that agy no longer has can't be gone on with, so the next question begins a new one.
                conversation = when {
                    // Nor does a chat go on with one that has the page of a failed question. One that never got the page is still good.
                    lost || failed && marked(conversation ?: talk.conversation) -> null
                    conversation != null -> conversation
                    opening == null && marked(talk.conversation) -> null
                    else -> talk.conversation
                },
                turns = talk.turns.map { if (it.id == id) it.copy(text = text ?: it.text, looking = false, searched = searched, trouble = trouble, done = true) else it },
            ) })
            save(ctx)
            release(ctx)
        }
    }

    /** Keeps the task that is about to start for [goal] in the chat [talk], and shows how it stands until nothing of it is left to do. Call it before [TaskService.begin]. */
    fun follow(ctx: Context, talk: Long, asked: String, goal: String, local: Boolean = false, id: Long = fresh()) {
        val app = ctx.applicationContext
        val before = Work.now.value.began
        val busy = busy()
        scope.launch {
            withContext(Dispatchers.IO) {
                add(app, talk, Turn(id, asked, done = busy, work = Work(goal, local = local, outcome = if (busy) Outcome.Failed("I’m still working on ${current()}. Ask again when it’s done, or stop it.") else null)))
            }
            if (busy) return@launch
            fun show(work: Work) = change(id) { it.copy(work = work) }
            // The same request can run again while this one waits for the user.
            var began = 0L
            withTimeoutOrNull(START_MS) { Work.now.first { it.began != before && it.goal == goal } }
                ?.let { ran -> began = ran.began } ?: return@launch end(app, id) { it.copy(outcome = Outcome.Failed("The task didn’t start.")) }
            var outcome: Outcome? = null
            Work.now.first { work ->
                val ours = work.began == began
                if (ours) show(work)
                // The app of a finished task can stay open for hours, and Android can close Agent before the turn ends.
                if (ours && work.outcome != null && work.outcome != outcome) { outcome = work.outcome; withContext(Dispatchers.IO) { store(app) } }
                !ours || work.outcome != null && work.ask == null && !work.parked
            }
            end(app, id) { it.copy(outcome = it.outcome ?: Outcome.STOPPED, ask = null, parked = false) }
        }
    }

    /** Goes on with [work], which asked the user something, in the chat [talk]. With [remember] the answer goes into About you too. Returns the whole request, or null when nothing was asked. */
    fun answer(ctx: Context, talk: Long, work: Work, answer: String, remember: Boolean): String? {
        val question = work.outcome as? Outcome.Question ?: return null
        if (remember) Profile.set(ctx, (Profile.get(ctx) + "\n" + question.remembered(answer)).trim())
        val goal = question.answered(work.goal, answer)
        follow(ctx, talk, Pick.of(answer)?.name ?: answer, goal, work.local)
        TaskService.begin(ctx, goal, work.local)
        return goal
    }

    /** The task service does one thing at a time, and ignores what comes meanwhile. */
    fun busy() = Work.now.value.run { goal.isNotEmpty() && outcome == null || ask != null }

    /** What Agent works on now, in the user's words. */
    fun current() = "“${Work.now.value.goal.replace('\n', ' ').let { if (it.length > 60) it.take(60).trimEnd() + "…" else it }}”"

    private suspend fun end(ctx: Context, id: Long, work: (Work) -> Work) {
        withContext(Dispatchers.IO) {
            change(id) { it.copy(done = true, work = it.work?.let(work)) }
            save(ctx)
        }
    }

    @Synchronized private fun fresh() = maxOf(System.currentTimeMillis(), last + 1).also { last = it }
    private var last = 0L

    @Synchronized private fun add(ctx: Context, talk: Long, turn: Turn) {
        load(ctx)
        if (talks!!.with(turn.id) == null) Voice.asked(ctx, talk, turn.id)
        set(talks!!.add(turn, talk, System.currentTimeMillis()))
        save(ctx)
    }

    /** Takes back the turn that showed that a follow-up was being read. */
    @Synchronized private fun undo(ctx: Context, id: Long) {
        load(ctx)
        if (talks!!.with(id) != null) { set(talks!!.remove(id)); save(ctx) }
    }

    @Synchronized private fun change(id: Long, how: (Turn) -> Turn) { talks?.let { set(it.change(id, how)) } }

    @Synchronized private fun store(ctx: Context) { load(ctx); save(ctx) }

    /** Whether it worked. */
    @Synchronized private fun save(ctx: Context) = replace(file(ctx).baseFile, talks!!.json().toString().toByteArray())

    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, "chat.json"))
    private const val START_MS = 10_000L
    /** Instead of Gemini's answer to what goes back to the phone's own answers. */
    const val KEPT = "This goes back to something I answered on your phone, and Gemini doesn’t get that. Ask it as a whole question if Google may see it."
}

/** Writes [file] whole or leaves it as it was, and says which. AtomicFile, which reads it, uses the same second file but only logs it when the last steps fail. */
internal fun replace(file: File, bytes: ByteArray): Boolean {
    val fresh = File(file.path + ".new")
    val written = try {
        FileOutputStream(fresh).use { it.write(bytes); it.fd.sync() }
        fresh.renameTo(file)
    } catch (e: IOException) { false }
    if (!written) fresh.delete()
    return written
}
