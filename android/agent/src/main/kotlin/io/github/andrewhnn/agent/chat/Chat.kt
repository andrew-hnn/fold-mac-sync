package io.github.andrewhnn.agent.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.AtomicFile
import android.util.Log
import io.github.andrewhnn.agent.Actions
import io.github.andrewhnn.agent.AgyService
import io.github.andrewhnn.agent.Calendar
import io.github.andrewhnn.agent.Command
import io.github.andrewhnn.agent.Commands
import io.github.andrewhnn.agent.Entry
import io.github.andrewhnn.agent.Gemma
import io.github.andrewhnn.agent.History
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Phone
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.TaskService
import io.github.andrewhnn.agent.task.Work
import io.github.andrewhnn.agent.task.watch.Watch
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime

/**
 * The sessions, and the chat that shows them. Everything the user asks is a turn of a session, wherever they asked it. In the chat, simple commands and questions about the calendar, photos, mails, the user's
 * services and what was on the screen are done by Agent itself, tasks inside apps go through the same card as everywhere else, and any other message goes to Gemini. It is kept on the phone and never logged.
 */
object Chat {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var talks: Talks? = null
    private val mutable = MutableStateFlow<Talk?>(null)
    /** The session in use. Null until [load]. */
    val talk: StateFlow<Talk?> = mutable.asStateFlow()

    /** A file that can't be read counts as empty. */
    @Synchronized fun load(ctx: Context): Talk {
        if (talks == null) set(runCatching { Talks.of(JSONObject(file(ctx).readFully().decodeToString())) }.getOrDefault(Talks()))
        return talks!!.now
    }

    @Synchronized private fun set(next: Talks) { talks = next; mutable.value = next.now }

    /** The session for a request from outside the chat. After a pause it is a new one. */
    @Synchronized fun rest(ctx: Context): Talk { load(ctx); set(talks!!.rested(System.currentTimeMillis())); return talks!!.now }

    /** Goes back to the session that [entry] of the history came from. */
    fun open(ctx: Context, entry: Entry) = alter(ctx) { all -> all.turn(entry)?.let { all.open(it.id, System.currentTimeMillis()) } ?: all }

    /** Whether [entry] still has its session. */
    @Synchronized fun has(entry: Entry) = talks?.turn(entry) != null

    /** Forgets what [entry] of the history was about. */
    fun remove(ctx: Context, entry: Entry) = alter(ctx) { all -> all.turn(entry)?.let { all.remove(it.id) } ?: all }

    /** Begins an empty session. The one before stays, and is reached from the list on the first page. */
    fun new(ctx: Context) { stop(ctx); alter(ctx) { it.fresh() } }

    /** Forgets every session, so that Gemini starts from nothing too. */
    fun clear(ctx: Context) { stop(ctx); alter(ctx) { Talks() } }

    @Synchronized private fun alter(ctx: Context, how: (Talks) -> Talks) { load(ctx); set(how(talks!!)); val app = ctx.applicationContext; scope.launch(Dispatchers.IO) { save(app) } }

    /** Ends what the chat waits for: Gemma, which reads a follow-up, or Gemini's answer. */
    fun stop(ctx: Context) {
        reading?.cancel()
        if (mutable.value?.turns?.any { !it.done && it.work == null && !it.reading } == true) AgyService.stop(ctx)
    }
    @Volatile private var reading: Job? = null

    /**
     * What a follow-up means after [turns], for the card and the chat. Gemma only reads the session when [text] seems to need it, and [onRead] is called before that,
     * because it takes some seconds. Without Gemma the request stays as it is.
     */
    suspend fun understand(ctx: Context, text: String, turns: List<Turn>, onRead: () -> Unit = {}): Request = withContext(Dispatchers.IO) {
        val alone = Request(text, ready = true)
        if (turns.isEmpty()) return@withContext alone
        fun whole(goal: String) = way(ctx, goal) != Way.GEMINI
        Refer.code(text, turns, { TaskService.own(ctx, it) }, { TaskService.calendar(ctx, it) }, ::whole)?.let { return@withContext it }
        // Gemini knows its own turns, so what follows them there needs no reading.
        if (!Refer.leans(text) || turns.last().work == null && !whole(text)) return@withContext alone
        // Two models don't fit in memory.
        if (busy() || !Gemma.npuReady(ctx)) return@withContext alone
        onRead()
        val answer = try { Gemma.openNpu(ctx, small = true).engine.use { engine -> ensureActive(); Gemma.decide(engine, Refer.RULES, Refer.situation(text, turns, Plan.now()), Refer.SHAPE) } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("AgentProbe", "The follow-up couldn't be read", e); return@withContext alone }
        ensureActive()
        Refer.read(answer, text, turns) { TaskService.here(ctx, it) }.also {
            if (Log.isLoggable("AgentProbe", Log.DEBUG)) Log.i("AgentProbe", "A follow-up of ${text.length} characters became ${it.text.length}, local ${it.local}, phone ${it.phone}")
        }
    }

    private fun way(ctx: Context, goal: String) =
        // Several apps can do it, and the card asks which.
        if (TaskService.choices(ctx, goal) != null) Way.APP
        else Follow.way(goal, Actions.appFor(ctx, goal)?.first, TaskService.own(ctx, goal), Watch.asked(goal) || Plan.saysRide(goal))

    /** Takes a message. Returns what needs the card for a new request, which asks for what is missing and says what Google gets, or null when there is nothing left to ask. */
    suspend fun send(ctx: Context, text: String): Request? {
        val talk = withContext(Dispatchers.IO) { load(ctx) }
        val command = withContext(Dispatchers.IO) { Commands.match(text, Actions.apps(ctx)) }
        if (command != null) return if (simple(ctx, text, text, command)) null else Request(text)
        val id = fresh()
        val request = try { coroutineScope {
            reading = coroutineContext.job
            understand(ctx, text, talk.turns) { add(ctx, Turn(id, text, reading = true)) }
        } } catch (e: CancellationException) {
            // The user stopped it, or left.
            withContext(NonCancellable + Dispatchers.IO) { change(id) { it.copy(reading = false, done = true, trouble = "Stopped.") }; save(ctx) }
            currentCoroutineContext().ensureActive()
            return null
        } finally { reading = null }
        request.answer?.let { said -> withContext(Dispatchers.IO) { add(ctx, Turn(id, text, done = true, work = Work(request.text, outcome = Outcome.Failed(said)))) }; return null }
        fun card() = request.also { drop(ctx, id) }
        request.command?.let { return if (request.sure && simple(ctx, text, request.text, it, id)) null else card() }
        val goal = request.text
        // Gemma worked it out, so the user says yes first.
        if (withContext(Dispatchers.IO) { Commands.match(goal, Actions.apps(ctx)) } != null) return card()
        when (withContext(Dispatchers.IO) { way(ctx, goal) }) {
            Way.APP -> return card()
            Way.OWN -> {
                if (!withContext(Dispatchers.IO) { ready(ctx, goal) }) return card()
                // Repeating an answer of its own does no harm.
                follow(ctx, text, goal, request.local, id)
                if (!busy()) TaskService.begin(ctx, goal, request.local)
            }
            // Gemini gets the user's own words, and knows its own turns. What is missing in them can only come from the phone, and stays there.
            Way.GEMINI -> if (request.phone) withContext(Dispatchers.IO) { add(ctx, Turn(id, text, done = true, work = Work(goal, outcome = Outcome.Failed(KEPT), local = true))) } else ask(ctx, text, id)
        }
        return null
    }

    /** Does a simple [command]. False when something is missing for it, or the phone didn't take it. */
    private suspend fun simple(ctx: Context, asked: String, goal: String, command: Command, id: Long = fresh()): Boolean {
        if (command is Command.Call && ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return false
        // The card asks for Shizuku.
        if (command is Command.Set && Phone.problem() != null) return false
        val answer = (if (command is Command.Set) Actions.set(ctx, command) else Actions.run(ctx, command)) ?: return false
        did(ctx, asked, Work(goal, outcome = Outcome.Answer(answer)), id)
        return true
    }

    /** Keeps something that was done at once, in the history and in the session. */
    suspend fun did(ctx: Context, asked: String, work: Work, id: Long = fresh()) = withContext(NonCancellable + Dispatchers.IO) { History.add(ctx, work); add(ctx, Turn(id, asked, done = true, work = work)) }

    /** Whether nothing is missing for a question of Agent's own. What is missing for the memory of the screen, the answer says. A service only needs Gemma. Photos and mails are looked for in their apps. */
    private fun ready(ctx: Context, goal: String) = if (TaskService.memory(ctx, goal)) true
        else if (TaskService.services(ctx, goal).isNotEmpty()) Gemma.npuReady(ctx)
        else if (TaskService.calendar(ctx, goal)) Calendar.allowed(ctx)
        else Phone.problem() == null && (TaskService.photos(ctx, goal) || Gemma.npuReady(ctx))

    /** Gives a question to Gemini, which knows its own earlier answers in this chat and nothing else of it. */
    fun ask(ctx: Context, text: String, id: Long = fresh()) {
        val app = ctx.applicationContext
        scope.launch {
            val talk = withContext(Dispatchers.IO) { load(app) }
            // Its own turn can be there already, from when the follow-up was read.
            val waiting = talk.turns.any { !it.done && it.work == null && it.id != id }
            withContext(Dispatchers.IO) { add(app, Turn(id, text, trouble = if (waiting) "Gemini is still answering. Ask again when it’s done." else null, done = waiting)) }
            if (!waiting) AgyService.ask(app, id, text, talk.conversation)
        }
    }

    /** What agy gets for [text]. A new conversation begins with the rules. */
    fun prompt(text: String, conversation: String?) = (if (conversation == null) rules() + "\n\n" else "") + "Message: $text"

    private fun rules() = """You are the chat in Agent, an assistant app on the user's phone. Answer each message yourself, in its language, in a few short sentences or a short list.
Search the web for whatever can have changed, such as prices, opening hours, news and the weather, and name the source.
Agent itself sees the user's calendar and apps, and does things on the phone. When a message needs one of them, say in one sentence that the user can name the app in their message, for example "on Grab", and Agent will do it.
This conversation started on ${Plan.now(LocalDateTime.now())}."""

    /** What Gemini has written so far. */
    fun wrote(id: Long, text: String, looking: Boolean) = change(id) { it.copy(text = text, looking = looking) }

    /** Gemini's turn is over. */
    fun ended(ctx: Context, id: Long, text: String?, conversation: String?, trouble: String?) {
        synchronized(this) {
            load(ctx)
            // The user may have removed it, or begun a new session meanwhile.
            val ours = talks!!.with(id) ?: return
            set(talks!!.each { talk -> if (talk !== ours) talk else talk.copy(
                // One that agy no longer has can't be gone on with, so the next question begins a new one.
                conversation = if (text == null && trouble.orEmpty().contains("conversation", ignoreCase = true)) null else conversation ?: talk.conversation,
                touched = System.currentTimeMillis(),
                turns = talk.turns.map { if (it.id == id) it.copy(text = text ?: it.text, looking = false, trouble = trouble, done = true) else it },
            ) })
            save(ctx)
        }
    }

    /** Keeps the task that is about to start for [goal] in the session, and shows how it stands until nothing of it is left to do. Call it before [TaskService.begin]. */
    fun follow(ctx: Context, asked: String, goal: String, local: Boolean = false, id: Long = fresh()) {
        val app = ctx.applicationContext
        val before = Work.now.value
        val busy = busy()
        scope.launch {
            withContext(Dispatchers.IO) {
                add(app, Turn(id, asked, done = busy, work = Work(goal, local = local, outcome = if (busy) Outcome.Failed("I’m still working on the last task. Ask again when it’s done, or stop it.") else null)))
            }
            if (busy) return@launch
            fun show(work: Work) = change(id) { it.copy(work = work) }
            withTimeoutOrNull(START_MS) { Work.now.first { it !== before && it.goal == goal } }
                ?: return@launch end(app, id) { it.copy(outcome = Outcome.Failed("The task didn’t start.")) }
            Work.now.first { work ->
                val ours = work.goal == goal
                if (ours) show(work)
                !ours || work.outcome != null && work.ask == null && !work.parked
            }
            end(app, id) { it.copy(outcome = it.outcome ?: Outcome.STOPPED, ask = null, parked = false) }
        }
    }

    /** The task service does one thing at a time, and ignores what comes meanwhile. */
    private fun busy() = Work.now.value.run { goal.isNotEmpty() && outcome == null || ask != null }

    private suspend fun end(ctx: Context, id: Long, work: (Work) -> Work) = withContext(Dispatchers.IO) {
        change(id) { it.copy(done = true, work = it.work?.let(work)) }
        save(ctx)
    }

    @Synchronized private fun fresh() = maxOf(System.currentTimeMillis(), last + 1).also { last = it }
    private var last = 0L

    @Synchronized private fun add(ctx: Context, turn: Turn) {
        load(ctx)
        set(talks!!.add(turn, System.currentTimeMillis()))
        save(ctx)
    }

    /** Takes back the turn that showed that a follow-up was being read. */
    @Synchronized private fun drop(ctx: Context, id: Long) {
        load(ctx)
        if (talks!!.with(id) != null) { set(talks!!.remove(id)); save(ctx) }
    }

    @Synchronized private fun change(id: Long, how: (Turn) -> Turn) { talks?.let { set(it.change(id, how)) } }

    @Synchronized private fun save(ctx: Context) {
        val file = file(ctx)
        val out = file.startWrite()
        try {
            out.write(talks!!.json().toString().toByteArray())
            file.finishWrite(out)
        } catch (e: java.io.IOException) { file.failWrite(out) }
    }

    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, "chat.json"))
    private const val START_MS = 10_000L
    /** Instead of Gemini's answer to what goes back to the phone's own answers. */
    private const val KEPT = "This goes back to something I answered on your phone, and Gemini doesn’t get that. Ask it as a whole question if Google may see it."
}
