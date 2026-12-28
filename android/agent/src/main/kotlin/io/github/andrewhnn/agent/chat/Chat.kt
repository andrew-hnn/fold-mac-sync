package io.github.andrewhnn.agent.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.AtomicFile
import io.github.andrewhnn.agent.Actions
import io.github.andrewhnn.agent.AgyService
import io.github.andrewhnn.agent.Calendar
import io.github.andrewhnn.agent.Command
import io.github.andrewhnn.agent.Commands
import io.github.andrewhnn.agent.Gemma
import io.github.andrewhnn.agent.History
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Phone
import io.github.andrewhnn.agent.task.Plan
import io.github.andrewhnn.agent.task.TaskService
import io.github.andrewhnn.agent.task.Work
import io.github.andrewhnn.agent.task.watch.Watch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime

/**
 * The chat. Simple commands and questions about the calendar, photos, mails, the user's services and what was on the screen are done by Agent itself, tasks inside apps go through the same card as everywhere
 * else, and any other message goes to Gemini. It is kept on the phone and never logged.
 */
object Chat {
    private const val MOST = 200
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mutable = MutableStateFlow<Talk?>(null)
    /** Null until [load]. */
    val talk: StateFlow<Talk?> = mutable.asStateFlow()

    /** A file that can't be read counts as empty. */
    @Synchronized fun load(ctx: Context): Talk =
        mutable.value ?: runCatching { Talk.of(JSONObject(file(ctx).readFully().decodeToString())) }.getOrDefault(Talk()).also { mutable.value = it }

    /** Takes a message. False when it needs the card for a new request, which asks for what is missing and says what Google gets. */
    suspend fun send(ctx: Context, text: String): Boolean {
        val talk = withContext(Dispatchers.IO) { load(ctx) }
        val command = withContext(Dispatchers.IO) { Commands.match(text, Actions.apps(ctx)) }
        if (command != null) {
            if (command is Command.Call && ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return false
            // The card asks for Shizuku.
            if (command is Command.Set && Phone.problem() != null) return false
            (if (command is Command.Set) Actions.set(ctx, command) else Actions.run(ctx, command))?.let { did ->
                val work = Work(text, outcome = Outcome.Answer(did))
                withContext(Dispatchers.IO) { History.add(ctx, work); add(ctx, Turn(fresh(), text, done = true, work = work)) }
                return true
            }
            if (command is Command.Call || command is Command.Set) return false
        }
        // The card and Agent itself need the whole question, and "and on Friday?" isn't one.
        val goal = withContext(Dispatchers.IO) { talk.turns.lastOrNull()?.work?.let { whole(ctx, text, it) } } ?: text
        val way = withContext(Dispatchers.IO) {
            // Several apps can do it, and the card asks which.
            if (TaskService.choices(ctx, goal) != null) Way.APP
            else Follow.way(goal, Actions.appFor(ctx, goal)?.first, TaskService.own(ctx, goal), Watch.asked(goal) || Plan.saysRide(goal))
        }
        when (way) {
            Way.APP -> return false
            Way.OWN -> {
                if (!withContext(Dispatchers.IO) { ready(ctx, goal) }) return false
                if (!busy()) TaskService.begin(ctx, goal)
                follow(ctx, text, goal)
            }
            Way.GEMINI -> ask(ctx, text)
        }
        return true
    }

    /** The question that [text] means after [last], when it only names another day and Agent answered that one itself. */
    private fun whole(ctx: Context, text: String, last: Work): String? = when {
        !TaskService.own(ctx, last.goal) -> null
        last.app.isEmpty() && TaskService.calendar(ctx, last.goal) -> Follow.up(text)
        else -> Follow.again(text, last.goal)
    }

    /** Whether nothing is missing for a question of Agent's own. What is missing for the memory of the screen, the answer says. A service only needs Gemma. Photos and mails are looked for in their apps. */
    private fun ready(ctx: Context, goal: String) = if (TaskService.memory(ctx, goal)) true
        else if (TaskService.services(ctx, goal).isNotEmpty()) Gemma.npuReady(ctx)
        else if (TaskService.calendar(ctx, goal)) Calendar.allowed(ctx)
        else Phone.problem() == null && (TaskService.photos(ctx, goal) || Gemma.npuReady(ctx))

    /** Gives a question to Gemini, which knows its own earlier answers in this chat and nothing else of it. */
    fun ask(ctx: Context, text: String) {
        val app = ctx.applicationContext
        scope.launch {
            val id = fresh()
            val talk = withContext(Dispatchers.IO) {
                load(app).also { add(app, Turn(id, text, trouble = if (it.waiting) "Gemini is still answering. Ask again when it’s done." else null, done = it.waiting)) }
            }
            if (!talk.waiting) AgyService.ask(app, id, text, talk.conversation)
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
            val talk = load(ctx)
            // The user may have begun a new chat meanwhile.
            if (talk.turns.none { it.id == id }) return
            // One that agy no longer has can't be gone on with, so the next question begins a new one.
            val next = if (text == null && trouble.orEmpty().contains("conversation", ignoreCase = true)) null else conversation ?: talk.conversation
            mutable.value = talk.copy(conversation = next, turns = talk.turns.map {
                if (it.id == id) it.copy(text = text ?: it.text, looking = false, trouble = trouble, done = true) else it
            })
            save(ctx)
        }
    }

    /** Shows the task that was just started for [goal], until nothing of it is left to do. Call it before the service has begun. */
    fun follow(ctx: Context, asked: String, goal: String) {
        val app = ctx.applicationContext
        val before = Work.now.value
        val busy = busy()
        scope.launch {
            val id = fresh()
            withContext(Dispatchers.IO) {
                load(app)
                add(app, Turn(id, asked, done = busy, work = Work(goal, outcome = if (busy) Outcome.Failed("I’m still working on the last task. Ask again when it’s done, or stop it.") else null)))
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

    /** Forgets the whole chat, so that Gemini starts from nothing too. */
    fun clear(ctx: Context) {
        val app = ctx.applicationContext
        if (mutable.value?.waiting == true) AgyService.stop(app)
        scope.launch(Dispatchers.IO) { synchronized(this@Chat) { mutable.value = Talk(); save(app) } }
    }

    @Synchronized private fun fresh() = maxOf(System.currentTimeMillis(), last + 1).also { last = it }
    private var last = 0L

    @Synchronized private fun add(ctx: Context, turn: Turn) {
        val talk = load(ctx)
        mutable.value = talk.copy(turns = (talk.turns + turn).takeLast(MOST))
        save(ctx)
    }

    @Synchronized private fun change(id: Long, how: (Turn) -> Turn) {
        mutable.value = mutable.value?.let { talk -> talk.copy(turns = talk.turns.map { if (it.id == id) how(it) else it }) }
    }

    @Synchronized private fun save(ctx: Context) {
        val file = file(ctx)
        val out = file.startWrite()
        try {
            out.write(mutable.value!!.json().toString().toByteArray())
            file.finishWrite(out)
        } catch (e: java.io.IOException) { file.failWrite(out) }
    }

    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, "chat.json"))
    private const val START_MS = 10_000L
}
