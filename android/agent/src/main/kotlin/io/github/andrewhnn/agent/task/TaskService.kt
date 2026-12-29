package io.github.andrewhnn.agent.task

import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.ai.edge.litertlm.Engine
import io.github.andrewhnn.agent.Actions
import io.github.andrewhnn.agent.Calendar
import io.github.andrewhnn.agent.Commands
import io.github.andrewhnn.agent.Agy
import io.github.andrewhnn.agent.GEMINI as AGY_MODEL
import io.github.andrewhnn.agent.Gemma
import io.github.andrewhnn.agent.chat.Chat
import io.github.andrewhnn.agent.Hearing
import io.github.andrewhnn.agent.IPhoneService
import io.github.andrewhnn.agent.MainActivity
import io.github.andrewhnn.agent.Profile
import io.github.andrewhnn.agent.Players
import io.github.andrewhnn.agent.Speech
import io.github.andrewhnn.agent.Translate
import io.github.andrewhnn.agent.mcp.Change
import io.github.andrewhnn.agent.mcp.Changed
import io.github.andrewhnn.agent.mcp.Finder
import io.github.andrewhnn.agent.mcp.Names
import io.github.andrewhnn.agent.mcp.Services
import io.github.andrewhnn.agent.mcp.SignInNeeded
import io.github.andrewhnn.agent.mcp.Topics
import io.github.andrewhnn.agent.pages
import io.github.andrewhnn.agent.recall.Memory
import io.github.andrewhnn.agent.recall.Recollect
import io.github.andrewhnn.agent.savedClips
import io.github.andrewhnn.agent.task.watch.Watch
import io.github.andrewhnn.agent.task.watch.WatchService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicReference

/**
 * Works on one task inside another app, while a notification shows it and can stop it. Either Gemma does it on the phone, or
 * Gemini does it through agy, and then the text of each screen goes to Google.
 */
class TaskService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var agy: Process? = null
    @Volatile private var tools: PhoneTools? = null

    @Volatile private var ended = false
    /** A finished app waits on the hidden display. */
    @Volatile private var waiting = false
    /** The user tapped Stop, and [Work] may belong to the next task. */
    @Volatile private var stopped = false
    /** How many changes in a service went out so far, because stopping doesn't take them back. */
    @Volatile private var sent: String? = null
    /** Something was done that must not happen twice, so the task doesn't begin again by itself. */
    @Volatile private var acted = false
    /** The user swiped the notification away. */
    @Volatile private var dismissed = false
    private val answers = Channel<Boolean>(Channel.CONFLATED)
    @Volatile private var app: String? = null
    /** Nothing may come to the user's screen, because they are using it. */
    @Volatile private var quiet = false
    /** Gemini goes on where Gemma finds nothing. Google then gets the text of the app's screens, so it is never set for [Actions.personal] apps. */
    @Volatile private var fallback = false
    /** Gemma didn't find the way, and Gemini goes on. */
    @Volatile private var handing = false
    /** Completed when the user taps Open. */
    private val opened = Channel<Unit>(Channel.CONFLATED)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            say("Stopped.")
            // Android ends the whole app when a service that was started as a foreground one doesn't become one, also when it only has to stop.
            if (job == null) runCatching {
                startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            if (job != null && !ended && !stopped) {
                stopped = true
                tools?.stop()
                // Stopping while the finished app waits doesn't undo its result.
                Work.update { it.copy(outcome = it.outcome?.takeIf { _ -> it.parked } ?: Outcome.STOPPED, ask = null, parked = false, steps = it.steps + listOfNotNull(sent)) }
            }
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ANSWER) {
            answers.trySend(intent.getBooleanExtra(YES, false))
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == DISMISSED) {
            dismissed = true
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == OPEN) {
            opened.trySend(Unit)
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        val goal = intent?.getStringExtra(GOAL).orEmpty()
        // A finished app that waits on the hidden display makes room: the new task can be the answer to its question.
        val old = job?.takeIf { waiting || ended }
        val fresh = job == null || old != null
        if (fresh) { waiting = false; ended = false; dismissed = false; Work.update { Work(goal, local = intent?.getBooleanExtra(LOCAL, false) ?: false, began = System.nanoTime()) } }
        startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!fresh) return START_NOT_STICKY
        while (opened.tryReceive().isSuccess) { /* A tap on Open was for the last task. */ }
        val small = intent?.getBooleanExtra(SMALL, false) ?: false
        val thinking = intent?.getIntExtra(THINKING, 0) ?: 0
        val npu = intent?.getBooleanExtra(NPU, false) ?: false
        val gemini = intent?.getStringExtra(GEMINI)
        quiet = intent?.getBooleanExtra(QUIET, false) ?: false
        fallback = intent?.getBooleanExtra(FALLBACK, false) ?: false
        handing = false
        sent = null
        acted = false
        val saved = intent?.getStringExtra(PAGES)
        val words = intent?.getStringExtra(WORDS)
        val clips = intent?.getBooleanExtra(CLIPS, false) ?: false
        old?.cancel()
        job = scope.launch {
            // It closes its app first.
            old?.join()
            Chat.beforeTask()
            val task = coroutineContext.job
            val back = suspend {
                step("Screen control stopped, waiting for it")
                handing = false
                Phone.back(BACK_MS).also { if (it) Work.update { w -> w.copy(plan = emptyList(), at = 0, options = emptyList()) } } && !stopped
            }
            val result = surviving({ acted || stopped }, back, Phone::gone) { if (clips) "Done.".also { hear() } else if (words != null) "Done.".also { translate(words) } else if (saved != null) "Done.".also { pages(this@TaskService, "none", 0, saved, ::say) } else bySetting(goal) ?: byMusic(goal) ?: byMemory(goal) ?: byService(goal, task) ?: byCalendar(goal) ?: byPhotos(goal) ?: byMails(goal) ?: byFunction(goal) ?: if (gemini != null) askGemini(goal, gemini) else work(goal, small, thinking, npu).let { if (handing) onward(goal, it) else it } }
            if (stopped) return@launch // Another task can be running by now.
            say(result)
            Work.update { it.copy(outcome = Outcome.of(result), ask = null) }
            ended = true
            dismissed = false // The result is news, even after the steps were swiped away.
            // The result stays in the notification after the service has ended.
            // The watch has a notification of its own.
            val watching = Watch.asked(goal) && Work.now.value.outcome is Outcome.Answer
            stopForeground(if (watching) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
            if (!watching) show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** What the speech recogniser and Gemma make of each saved recording, and how long both take. */
    private suspend fun hear() {
        val apps = Actions.apps(this)
        val voices = Speech.voices(this) {}
        Work.update { it.copy(outcome = Outcome.Answer("Done.")) } // Gemma only listens while no task runs.
        for ((i, wav) in savedClips(this).withIndex()) {
            say("Recording ${i + 1}")
            val texts = mutableListOf<List<String>>()
            val quick = runCatching { Hearing.understand(this, wav, apps, Hearing.hints(this, apps), voices, ::say, texts = texts) }.getOrNull()
            say("Together: ${quick?.command}, ${quick?.text}")
            if (quick?.whole != true) say("Command: ${runCatching { Hearing.byGemma(this, wav, apps, texts, ::say) }.getOrElse { say("Failed: ${it.message}"); null }?.command}")
        }
    }

    private suspend fun translate(lines: String) {
        Translate.prepare(this)
        val meaning = Meaning(Translate)
        try {
            // The first time, the model has to come first.
            for (i in 1..60) if (Translate.of("có") == null) delay(1_000) else break
            say("The translator: ${Translate.state}")
            for (line in lines.split('|')) {
                val t0 = System.nanoTime()
                val english = Translate.of(line)
                say("$line = $english, ${(System.nanoTime() - t0) / 1_000_000} ms, ${Meaning.Does.entries.filter { meaning.has(line, it) }}${if (meaning.commits(line)) " stops" else ""}")
            }
        } finally { Translate.close() }
    }

    /** Whether Gemini may go on with [goal] and can. */
    private fun onwards(goal: String) = fallback && !here(this, goal) && Actions.open(this, app.orEmpty()) && !stopped && Agy.signedIn(this) && !stopped

    /** Gemini's turn after Gemma ended with [said]. */
    private suspend fun onward(goal: String, said: String): String {
        say(said)
        Work.update { it.copy(plan = emptyList(), at = 0, options = emptyList()) }
        step("Gemma didn't find it, so Gemini looks")
        return askGemini(goal, AGY_MODEL)
    }

    /** Sets or reads one of the phone's settings without its page. Null for any other goal, and when the phone didn't take it. */
    private suspend fun bySetting(goal: String): String? {
        val command = Commands.setting(goal) ?: return null
        Phone.problem()?.let { return it }
        acted = true
        return Actions.set(this, command)?.let { "Answer: $it." }
    }

    /** Plays something or steers the player that runs. The card does that itself, so this is for phone tests. */
    private suspend fun byMusic(goal: String): String? = Players.run(this, (Commands.match(goal, Actions.apps(this)) ?: return null).also { acted = true })?.let { "Answer: ${it.text}" }

    /**
     * Answers a question from one of the user's services. Gemma, on the phone, chooses the look-up and reads the result. Where the service has
     * none ready and the user allowed it, Gemini looks for one, and it gets neither the names in the question nor the result. Null when no service fits.
     * A change waits for the user's yes.
     */
    private fun byService(goal: String, task: Job): String? {
        val fitting = services(this, goal)
        if (fitting.isEmpty()) return null
        Work.update { it.copy(route = Route.FUNCTION, app = fitting[0].name) }
        var loaded = lazy { Gemma.openNpu(this, small = true) }
        val ask = Ask { rules, situation, shape -> check(!stopped); Gemma.decide(loaded.value.engine, rules, situation, shape) }
        val close = { if (loaded.isInitialized()) loaded.value.engine.close() }
        var asked = fitting[0]
        try {
            if (fitting.none { it.connected }) throw SignInNeeded()
            if (!Gemma.npuReady(this)) return "Reading what ${fitting[0].name} says needs Gemma, which isn't on this phone."
            var out: io.github.andrewhnn.agent.mcp.Service? = null
            for (service in fitting) {
                if (!service.connected) { out = out ?: service; continue }
                asked = service
                step("Asking ${service.name}")
                val lookup = Services.lookup(this, service, ask, ::say, { stopped })
                // Gemma isn't needed any more after the user's yes, which can take a while.
                val change = if (service.changes) Services.change(this, service, ask, { text -> close(); loaded = lazy { Gemma.openNpu(this, small = true) }; runBlocking(task) { confirm(text) } }, ::say, { stopped }) { i, all -> sent = "$i of $all changes had been sent by then" } else null
                val ways = listOf(lookup::answer) + listOfNotNull(change).map { it::make }
                for (way in if (Change.question(goal)) ways else ways.reversed()) way(goal)?.let { return it }
                if (!service.gemini || Work.now.value.local || !Agy.signedIn(this) || stopped) continue
                val names = Names(goal, ask)
                if (!names.sure) continue
                // Gemma and Gemini's tool don't fit in memory together.
                close()
                loaded = lazy { Gemma.openNpu(this, small = true) }
                step("Gemini looks for the right request")
                val client = Services.client(this, service).apply { start() }
                val finder = Finder(service.tools) { tool, arguments -> check(!stopped); client.call(tool, arguments) }
                val r = McpServer(finder).use { server ->
                    Agy.withPhone(this, server.url, server.token) { check(!stopped); Agy.run(this, 120, "-p", Finder.prompt(service.name, names.hidden, "${Plan.now()}, ${java.time.OffsetDateTime.now().offset}"), "--output-format", "json", "--model", AGY_MODEL) { agy = it } }
                }
                say("Gemini took ${r.ms} ms to look for a request, exit ${r.code}")
                val wanted = finder.wanted ?: continue
                step("Asking ${service.name}")
                return lookup.run(goal, names.restore(wanted))
            }
            out?.let { asked = it; throw SignInNeeded() }
            // Another way can still fit, such as the calendar. A question for the service by name is only for it.
            val named = fitting.firstOrNull { Topics.fit(goal, it.name, "") } ?: return null.also { Work.update { it.copy(app = "") } }
            return "Answer: ${named.name} has nothing ready that fits." +
                if (!named.changes && Change.offered(named.tools).isNotEmpty()) " For a change, turn on \"Let Agent change things\" for it in Setup, under Services." else ""
        } catch (e: SignInNeeded) { return "Sign in to ${asked.name} again, in Setup under Services." } catch (e: Changed) { return e.message } finally { close() }
    }

    /** Answers a question about what was on the screen, from what Agent remembers of it. That stays on the phone. Null for any other goal. */
    private fun byMemory(goal: String): String? {
        if (!memory(this, goal)) return null
        val memory = Memory.of(this)
        if (!Memory.wanted(this) && memory.size() == 0) return Recollect.OFF
        Work.update { it.copy(route = Route.FUNCTION) }
        step("Looking through what you saw")
        val loaded = lazy { check(Gemma.npuReady(this)) { "Finding this in what you saw needs Gemma, which isn't on this phone. You can search under Memory." }; Gemma.openNpu(this, small = true) }
        try {
            return Recollect.answer(goal, LocalDateTime.now(), java.time.ZoneId.systemDefault(), { rules, situation, shape -> check(!stopped); Gemma.decide(loaded.value.engine, rules, situation, shape) }, memory::find, ::say)
        } finally { if (loaded.isInitialized()) loaded.value.engine.close() }
    }

    /** Answers a question about the user's calendar, which stays on the phone. Null for any other goal. Gemma only loads when it has to choose. */
    private fun byCalendar(goal: String): String? {
        if (!calendar(this, goal)) return null
        if (!Calendar.allowed(this)) return "Allow the calendar for Agent in Setup first."
        Work.update { it.copy(route = Route.FUNCTION) }
        step("Reading your calendar")
        val now = LocalDateTime.now()
        val days = Agenda.days(goal, now.toLocalDate())
        val loaded = lazy { check(Gemma.npuReady(this)) { "Finding one event needs Gemma, which isn't on this phone." }; Gemma.openNpu(this, small = true) }
        try {
            return Agenda.answer(goal, Calendar.events(this, days), days, now) { rules, situation, shape -> Gemma.decide(loaded.value.engine, rules, situation, shape) }
        } finally { if (loaded.isInitialized()) loaded.value.engine.close() }
    }

    /** A ride to "my next meeting" goes to the place in the calendar. Without one, the user is asked where to. */
    private fun toEvent(plan: Plan, ask: Ask) {
        val said = plan.filled.optString("destination")
        if (plan.kind != Plan.Kind.RIDE || !Agenda.event(said)) return
        val now = LocalDateTime.now()
        val place = if (!Calendar.allowed(this)) null else Agenda.place(said, Calendar.events(this, Agenda.Days(now.toLocalDate(), now.toLocalDate().plusDays(1), true)), now, ask)
        say(if (place == null) "No event with a place fits." else "The place of the event is used.")
        // What the calendar says stays on this phone.
        fallback = false
        plan.filled.put("destination", place.orEmpty())
    }

    /** Searches the user's photos in Google Photos and gives them the page with the results. Null for any other goal. Code does it all, so nothing of it goes to a model. */
    private suspend fun byPhotos(goal: String): String? {
        if (!photos(this, goal)) return null
        Phone.problem()?.let { return it }
        val search = Photos(goal)
        return inApp(label(Photos.APP), Photos.APP) { hands ->
            step("Searching your photos")
            Done(search.search(hands, Photos.APP, ::say).text, again = { real -> search.search(real, Photos.APP, ::say).let { end -> end.text.takeIf { !end.found && !it.startsWith("Answer: ") } } })
        }
    }

    /** Looks for the user's mails in Gmail. Only Gemma, on the phone, reads any of it. Null for any other goal. */
    private suspend fun byMails(goal: String): String? {
        if (!mails(this, goal)) return null
        Phone.problem()?.let { return it }
        val loaded = lazy { check(Gemma.npuReady(this)) { "Choosing among your mails needs Gemma, which isn't on this phone." }; Gemma.openNpu(this, small = true) }
        return inApp(label(Mails.APP), Mails.APP) { hands ->
            step("Looking through your mails")
            try {
                // The list stays as it is, so there is nothing to repeat.
                Done(Mails(goal).find(hands, Mails.APP, ::say) { Ask { rules, situation, shape -> Gemma.decide(loaded.value.engine, rules, situation, shape) } }, again = { null })
            } finally { if (loaded.isInitialized()) loaded.value.engine.close() }
        }
    }

    /** Tries the functions other apps offer. Null when none fits. Only Gemma on the NPU chooses, because the GPU makes Android close other apps. */
    private suspend fun byFunction(goal: String): String? {
        if (Watch.asked(goal) || !Gemma.npuReady(this) || Phone.problem() != null) return null
        val app = Actions.appIn(this, goal)?.second
        return Phone.use(this) { phone ->
            val functions = try { Functions(phone.functions(), !quiet) { a, b, c -> check(!stopped); if (Functions.level(Fn(a, b)) != Level.READ) acted = true; phone.call(a, b, c) } } catch (e: Exception) { say("${e.message}"); return@use null }
            if (FunctionMatch.choose(goal, FunctionRoute.offers(functions, app, learned), app != null, learned::trust) == FunctionMatch.Choice.Screen) return@use null
            Work.update { it.copy(route = Route.FUNCTION) }
            step("Looking for a way without the screen")
            // Only loaded for a question.
            val loaded = lazy { Gemma.openNpu(this, small = true) }
            try {
                FunctionRoute(functions, { rules, situation, shape -> check(!stopped); Gemma.decide(loaded.value.engine, rules, situation, shape) }, ::confirm, ::say, learned).run(goal, app, ::label)
            } finally { if (loaded.isInitialized()) loaded.value.engine.close() }
        }
    }

    // How often each function worked and failed on this phone, and what it turned out to need.
    private val counts by lazy { getSharedPreferences("functions", MODE_PRIVATE) }
    private fun key(function: Fn, worked: Boolean) = "${function.app}/${function.id}/${if (worked) "worked" else "failed"}"
    private val learned = object : Learned {
        override fun trust(function: Fn) = FunctionMatch.trust(counts.getInt(key(function, true), 0), counts.getInt(key(function, false), 0))
        override fun ran(function: Fn, worked: Boolean) = key(function, worked).let { counts.edit().putInt(it, counts.getInt(it, 0) + 1).apply() }
        // An update of the app can change what its functions take.
        private fun argument(function: Fn) = "${function.app}/${function.id}/needs/${runCatching { packageManager.getPackageInfo(function.app, 0).longVersionCode }.getOrDefault(0)}"
        override fun needs(function: Fn) = counts.getString(argument(function), "").orEmpty()
        override fun needs(function: Fn, argument: String) = counts.edit().putString(argument(function), argument).apply()
    }

    private fun label(app: String) = runCatching { packageManager.getApplicationInfo(app, 0).loadLabel(packageManager).toString() }.getOrDefault(app)

    /** Shows the exact call on Agent's own screen. No answer in time is a no. */
    private suspend fun confirm(call: Confirmation) = confirm("${label(call.function.app)}: ${call.function.name}\n${call.arguments}")

    private suspend fun confirm(what: String): Boolean {
        while (answers.tryReceive().isSuccess) { /* An old tap must not count for this call. */ }
        Work.update { it.copy(ask = what, outcome = Outcome.Question("I need you: May I do this? Open Agent to see it.")) }
        show()
        val yes = withTimeoutOrNull(KEEP_MS) { answers.receive() } ?: false
        check(!stopped)
        Work.update { it.copy(ask = null, outcome = null) }
        show()
        return yes
    }

    /** What a model did in the app, and what there was to choose from. */
    private class Done(val text: String, val acts: List<Act> = emptyList(), val options: List<Option> = emptyList(), val kind: Plan.Kind = Plan.Kind.OTHER, /** Nothing was found, so there is nothing to give back. */ val lost: Boolean = false,
        /** Does it once more on the real screen, for what isn't repeated by [acts]. Null when it worked, else what to tell the user. */ val again: (suspend (Hands) -> String?)? = null)

    /** Runs [block] in the app, on a hidden display when the phone allows one and else on the real one, and gives back the app. */
    private suspend fun inApp(label: String, app: String, known: (Screen) -> Boolean = { false }, block: suspend (Hands) -> Done): String = Phone.use(this) { phone ->
        this.app = app
        check(!stopped)
        val component = packageManager.getLaunchIntentForPackage(app)!!.component!!.flattenToString()
        var display = if (hidden(this)) phone.hide().coerceAtLeast(0) else 0
        if (display != 0) {
            val answer = phone.launch(display, component)
            if (answer != IPhoneService.OPENED) phone.leave(display)
            if (answer == IPhoneService.TAKEN) return@use watched(label)
            if (answer != IPhoneService.OPENED) display = 0
        }
        if (display == 0 && quiet) return@use "Stopped, because $label doesn't open out of sight."
        if (display == 0 && phone.launch(0, component) == IPhoneService.TAKEN) return@use watched(label)
        Work.update { it.copy(app = label, route = if (display == 0) Route.REAL else Route.HIDDEN) }
        step("Opened $label")
        val hands = DisplayHands(phone, display, Actions.web(this, app), Actions.browser(this, app)) { getSystemService(KeyguardManager::class.java).isKeyguardLocked || !getSystemService(PowerManager::class.java).isInteractive }
        try {
            // A screen that turns off also stops the hidden display.
            @Suppress("DEPRECATION")
            val awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "agent:task")
            if (display != 0) awake.acquire(AWAKE_MS)
            val done = try { waitFor(hands, app, known); block(hands) } finally { if (awake.isHeld) awake.release() }
            check(!stopped)
            Work.update { it.copy(options = done.options) }
            when {
                !phone.asBinder().isBinderAlive -> when (Outcome.of(done.text)) {
                    is Outcome.Failed -> LOST
                    is Outcome.HandOff -> closed(label, done)
                    else -> done.text
                }
                Watch.asked(Work.now.value.goal) && Outcome.of(done.text).let { it !is Outcome.Failed && it !is Outcome.Question } -> {
                    if (display == 0) phone.key(0, KEY_HOME) // An app can't be on two displays, so the watch opens its own.
                    WatchService.start(this, Work.now.value.goal, if (display == 0) -1 else display)
                    display = 0
                    "Watching $label for you."
                }
                display != 0 && phone.changed(display, 0) == IPhoneService.GONE -> "Stopped, because you opened $label."
                // Asked while the app is still there, to give it back otherwise.
                done.lost && onwards(Work.now.value.goal) -> { handing = true; done.text }
                display == 0 -> done.text
                else -> giveBack(phone, display, component, app, label, done)
            }
        } finally { if (display != 0 && phone.asBinder().isBinderAlive) phone.leave(display) }
    }

    private fun watched(label: String) = "I'm watching $label for you already. Stop that first."

    /** The result still counts when only the app that waited is gone. */
    private fun closed(label: String, done: Done) = "${done.text}\n$label closed meanwhile, so open it yourself or ask again."

    /** Waits for the user to tap Open, then brings the app to the real screen, at the same place. */
    private suspend fun giveBack(phone: IPhoneService, display: Int, component: String, app: String, label: String, done: Done): String {
        say(done.text)
        waiting = true
        dismissed = false
        Work.update { it.copy(outcome = Outcome.of(done.text), parked = true) }
        show()
        acted = true
        try { return handOver(phone, display, component, app, done) } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (!lost(e)) throw e
            return closed(label, done)
        } finally {
            // Otherwise these belong to the task that took its place.
            if (currentCoroutineContext().isActive) {
                waiting = false
                if (!stopped) Work.update { it.copy(parked = false) }
            }
        }
    }

    private suspend fun handOver(phone: IPhoneService, display: Int, component: String, app: String, done: Done): String {
        while (true) {
            if (withTimeoutOrNull(KEEP_MS) { opened.receive() } == null) {
                // The user asked early and comes back later. The app doesn't have to run for that, because the steps can be done again.
                phone.leave(display)
                say("The app is closed again until the user comes back")
                withTimeoutOrNull(LATER_MS) { opened.receive() } ?: return "${done.text}\nThat was a while ago, so ask again for how it is now."
                phone.launch(0, component)
                break
            }
            // Nothing may be tapped in an app that the user is using.
            if (phone.changed(display, 0) == IPhoneService.GONE) return "Stopped, because you opened the app yourself. ${done.text}"
            when (phone.show(display)) {
                IPhoneService.MOVED -> if (intact(DisplayHands(phone, web = Actions.web(this, app), browser = Actions.browser(this, app)), app, done)) return done.text + priceNow(phone, app, done) else break
                IPhoneService.LOCKED -> say("Unlock the phone, then tap Open again.")
                IPhoneService.RESTARTED -> break
                else -> { phone.leave(display); phone.launch(0, component); break }
            }
        }
        Work.update { it.copy(route = Route.REAL, outcome = null) }
        step("Doing the same steps again on your screen")
        val hands = DisplayHands(phone, web = Actions.web(this, app), browser = Actions.browser(this, app))
        waitFor(hands, app)
        if (done.again != null) done.again.invoke(hands)?.let { check(it != LOST) { LOST }; return it }
        else Replay(done.acts, app, hands, ::say, done.kind).run()?.let { check(it != LOST) { LOST }; return "I need you: $it" }
        return done.text + priceNow(phone, app, done)
    }

    /** What changed in the price while the app waited, or nothing. */
    private fun priceNow(phone: IPhoneService, app: String, done: Done): String = runCatching {
        Replay.priceChange(done.options.firstOrNull { it.chosen }, DisplayHands(phone, web = Actions.web(this, app), browser = Actions.browser(this, app)).read())
    }.getOrNull()?.let { "\n$it" }.orEmpty()

    /** After the move the page can still load again, when the phone was folded meanwhile for example. */
    private suspend fun intact(hands: Hands, app: String, done: Done): Boolean {
        val button = (Outcome.of(done.text) as? Outcome.HandOff)?.button.orEmpty().replace(DIGITS, "#")
        var tries = 0
        // The notification shade or the lock screen can still be in front. That says nothing about the page, so it only counts after a while.
        val end = System.currentTimeMillis() + 30_000
        while (tries < 4) {
            delay(1_000)
            val front = runCatching { hands.read() }.getOrNull()
            if (front?.app != SYSTEM_UI || System.currentTimeMillis() > end) tries++
            val screen = front?.takeIf { it.app == app } ?: continue
            if (button.isEmpty() || screen.items.any { it.label.replace(DIGITS, "#") == button }) return true
        }
        return false
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun work(asked: String, small: Boolean, thinking: Int, npu: Boolean): String {
        val clears = Trails.clears
        // Agent's page lets the user choose the app first. A request from elsewhere can come without one.
        val fitting = if (Actions.appIn(this, asked) == null) choices(this, asked)?.second.orEmpty() else emptyList()
        val goal = fitting.singleOrNull()?.let { Purpose.on(asked, it) } ?: asked
        val (label, packageName) = Actions.appFor(this, goal) ?: return if (fitting.isEmpty()) "Name the app in your request, for example \"trên Grab\"." else "I need you: In which app? ${fitting.joinToString(", ")} can do that. Name one in your request."
        Phone.problem()?.let { return it }
        Translate.prepare(this)
        val about = Profile.with(this, goal)
        val model = AtomicReference<Gemma.Loaded?>()
        fun close() { model.getAndSet(null)?.engine?.close(); Translate.close() }
        val loading = CompletableDeferred<Unit>()
        return supervisorScope {
            // It takes about 1 GB, so it only loads for a question. Most rides and orders have none.
            val load = launch(start = CoroutineStart.LAZY) {
                runCatching { if (npu) Gemma.openNpu(this@TaskService, small) else Gemma.open(this@TaskService, file = if (small) Gemma.small(this@TaskService) else Gemma.model(this@TaskService)) }
                    .onSuccess { model.set(it); say("Loaded on ${it.backend} in ${it.loadMs} ms"); loading.complete(Unit) }.onFailure { loading.completeExceptionally(it) }
            }
            // Also when it was cancelled before it began, or a question would wait forever.
            load.invokeOnCompletion { loading.completeExceptionally(it ?: IllegalStateException("Gemma didn't load.")) }
            // The first question waits until the model has loaded.
            fun engine(): Engine { load.start(); runBlocking { loading.await() }; return checkNotNull(model.get()) { "Gemma was closed." }.engine }
            val ask = Ask { rules, situation, shape -> Gemma.decide(engine(), rules, situation, shape) }
            // One that never began would keep this scope open.
            suspend fun loaded() { if (load.isActive) load.join() else load.cancel() }
            val planned = async {
                // The same words again needn't be read again. This way has no kind, see [Trail.key].
                val plan = Trails.plan(this@TaskService, trailId(Plan.Kind.OTHER, goal, packageName, label), goal)?.also { say("The same request as before") }
                    ?: Plan.make(goal, label, Profile.sorted(this@TaskService, ask), ask)
                val trail = Trails.get(this@TaskService, trailId(plan.kind, goal, packageName, label, plan.filled.optString("vehicle")), goal)
                // These always have questions, so it loads while the app opens, which takes about as long. Only a way that is known can do without.
                if (plan.kind == Plan.Kind.LOOKUP || plan.kind == Plan.Kind.OTHER && !trail.known) load.start()
                toEvent(plan, ask)
                say("Task: ${plan.kind}, at most ${plan.maxPrice()}, form ${plan.filled}")
                // Without thinking, a small model loses its way when it has to plan and act at once.
                plan to if (thinking == 0) Walk(plan, ask, ::say, Meaning(Translate), trail) else null
            }
            fun known(s: Screen) = planned.isCompleted && runCatching { planned.getCompleted().second?.knows(s) }.getOrNull() == true
            try {
                inApp(label, packageName, ::known) { hands ->
                    try {
                        val (plan, walk) = planned.await()
                        plan.onStep = ::progress
                        // Looking something up twice does no harm.
                        if (plan.kind != Plan.Kind.LOOKUP) acted = true
                        val id = trailId(plan.kind, goal, packageName, label, plan.filled.optString("vehicle"))
                        // Also for a task that the user stops because it goes the wrong way.
                        if (walk?.trail?.known == true) Work.update { it.copy(trail = id) }
                        step(if (walk?.trail?.known == true) "Working in $label, the way I know" else "Working in $label")
                        if (walk != null) walk.run(packageName, hands).let {
                            // Otherwise a way that is right would be forgotten.
                            check(hands.alive() || Outcome.of(it) !is Outcome.Failed) { LOST }
                            learn(id, clears, walk.trail.after(it, walk.lost), plan, walk.trail.whole)
                            Done(it, walk.acts, walk.options, plan.kind, walk.lost)
                        }
                        else Done(Task(about, packageName, hands, plan, { rules, situation -> Gemma.decide(engine(), rules, situation, thinking = thinking) }, ::say).run())
                        // Before the app waits for the user, which can take minutes. Never while the model still works.
                    } finally { if (planned.isCompleted) { loaded(); close() } }
                }
            } finally {
                // It can't stop in the middle of a question or while it loads.
                withContext(NonCancellable) { planned.cancelAndJoin(); loaded() }
                close()
            }
        }
    }

    private fun trailId(kind: Plan.Kind, goal: String, app: String, label: String, vehicle: String = "") = Trails.mark(this)(Trail.key(kind, goal, app, label, vehicle))

    /** Remembers the [steps] of a task that ended right, see [Trail.after]. */
    private fun learn(id: String, clears: Int, steps: List<Step>?, plan: Plan? = null, whole: Boolean = false) {
        if (stopped) return
        val known = clears == Trails.clears && Trails.set(this, id, steps, plan, whole)
        if (steps != null) say(if (known) "Remembered a way of ${steps.size} steps" else "No way to remember")
        Work.update { it.copy(trail = if (known) id else "") }
    }

    /** agy gets the whole task and the phone tools. Google's terms don't allow using it as a bare model for our own loop. */
    private suspend fun askGemini(goal: String, model: String): String {
        val clears = Trails.clears
        val (label, packageName) = Actions.appFor(this, goal) ?: return "Name the app in your request, for example \"trên Grab\"."
        Phone.problem()?.let { return it }
        // Whoever started it.
        if (here(this, goal) || !Actions.open(this, packageName)) return "What $label shows stays on this phone, so Gemini doesn't work in it."
        if (!Agy.signedIn(this)) return "Sign in to Gemini in Agent first."
        // So that Gemini only gets the lines that fit. The model is gone again before agy starts.
        if (Profile.unsorted(this) && Gemma.npuReady(this)) runCatching {
            Gemma.openNpu(this, small = true).engine.use { engine -> Profile.sorted(this, Ask { rules, situation, shape -> Gemma.decide(engine, rules, situation, shape) }) }
        }.onFailure { say("About you wasn't sorted: ${it.message}") }
        return inApp(label, packageName) { hands ->
            val tools = PhoneTools(packageName, hands, goal, ::progress, { Profile.fitting(this, it) }, ::say)
            tools.look("")
            tools.ended?.let { return@inApp Done(it) }
            step("Gemini is working in $label")
            this.tools = tools
            acted = true
            val prompt = "${PhoneTools.RULES}\n\nGoal: $goal\n\nThe app is open."
            val args = arrayOf("-p", prompt, "--output-format", "json") +
                if (model.isEmpty()) emptyArray() else arrayOf("--model", model)
            val r = McpServer(tools).use { server ->
                Agy.withPhone(this, server.url, server.token) { check(!stopped); Agy.run(this, 300, *args) { agy = it } }
            }
            if (tools.kind == Plan.Kind.LOOKUP) acted = false
            val reply = runCatching { JSONObject(r.out) }.getOrNull()
            say("Gemini took ${r.ms} ms in all, exit ${r.code}. ${r.err.take(300)}")
            // A task that ended in another way ended with a sentence of Agent's.
            Work.update { it.copy(markdown = tools.ended?.startsWith("Answer: ") ?: true) }
            // Next time Gemma goes the way that Gemini found. Rides and orders have steps of their own, which Gemini's taps don't tell.
            if (tools.kind == Plan.Kind.LOOKUP || tools.kind == Plan.Kind.OTHER) tools.ended?.takeIf(Trail::right)?.let { learn(trailId(tools.kind, goal, packageName, label), clears, Trail.of(tools.way, Trails.mark(this), goal).ifEmpty { null }) }
            Done(tools.ended ?: reply?.optString("response")?.ifBlank { null } ?: "Gemini gave no answer. ${reply?.optString("error").orEmpty()}", tools.acts, tools.options, tools.kind)
        }
    }

    /** Waits at most 20 s, or 44 s for a web app, for the app's first screen. */
    private suspend fun waitFor(hands: Hands, app: String, known: (Screen) -> Boolean = { false }) {
        // A web app starts its browser first.
        val end = System.currentTimeMillis() + if (HiddenScreen.web(app)) 44_000 else 20_000
        // Since when the app shows a page, and since when that page is the same.
        var ready = 0L
        var still = 0L
        var before = ""
        /** Since when the browser hides its page. */
        var hides = 0L
        while (System.currentTimeMillis() < end) {
            delay(CHECK_MS)
            check(hands.alive()) { LOST }
            val seen = runCatching { hands.read() }.getOrNull()?.takeIf { it.app == app }
            // A page that stays hidden isn't worth the whole wait.
            if (seen?.hides != true) hides = 0L else if (hides == 0L) hides = System.currentTimeMillis() else if (System.currentTimeMillis() - hides >= hideMs(app)) return
            val screen = seen?.takeIf { it.items.size >= 5 && !it.loading }
            if (screen == null) { ready = 0; before = ""; continue }
            if (known(screen)) return
            val time = System.currentTimeMillis()
            val now = screen.outline()
            if (ready == 0L) ready = time
            if (now != before) still = time
            before = now
            // Adverts never stop moving.
            // Something still spins, but some apps leave that in the page for good.
            if (screen.spins && time - ready < 4_000) continue
            if (time - still >= 1_000 || time - ready >= 2_000) return
        }
    }

    override fun onDestroy() {
        agy?.destroy()
        scope.cancel()
    }

    private fun say(line: String) {
        // It can hold an address, so only a test shows it: adb shell setprop log.tag.AgentProbe DEBUG
        if (Log.isLoggable("AgentProbe", Log.DEBUG)) Log.i("AgentProbe", if (line.startsWith("Answer:") && own(this, Work.now.value.goal)) "Answer:" + UNSEEN.replace(line.removePrefix("Answer:"), "x") else line)
        mutable.value = line
    }

    /** A step the notification shows, so nothing private. */
    private fun step(line: String) {
        if (stopped) return
        say(line)
        Work.update { it.copy(steps = it.steps + line) }
        show()
    }

    /** The steps in the notification are the ones the model works by. */
    private fun progress(plan: Plan) {
        if (stopped) return
        Work.update { it.copy(plan = plan.steps, at = plan.at) }
        show()
    }

    private fun show() { if (!dismissed) post() }

    private fun post() = getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())

    /** While the app waits on the hidden display, Open brings it over. Otherwise it opens the app, or Agent when that has a question or no app is involved. */
    private fun notification() = LiveNotice.build(this, Work.now.value, button(STOP, 2),
        if (waiting) button(OPEN, 3) else opens(app?.takeIf { ended } ?: packageName), button(DISMISSED, 5))

    private fun opens(app: String) = PendingIntent.getActivity(this, 4, packageManager.getLaunchIntentForPackage(app) ?: Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun button(action: String, code: Int) =
        PendingIntent.getService(this, code, Intent(this, TaskService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    companion object {
        private const val STOP = "stop"
        private const val OPEN = "open"
        private const val DISMISSED = "dismissed"
        private const val ANSWER = "answer"
        private const val YES = "yes"
        private const val KEY_HOME = 3
        private const val BACK_MS = 5 * 60_000L
        private const val AWAKE_MS = 6 * 60_000L
        private val DIGITS = Regex("\\d+")
        /** How long a finished app waits on the hidden display. */
        private const val KEEP_MS = 30 * 60_000L
        /** How long Open works after that. */
        private const val LATER_MS = 2 * 60 * 60_000L
        private const val SYSTEM_UI = "com.android.systemui"
        private const val GOAL = "goal"
        private const val SMALL = "small"
        private const val NPU = "npu"
        private const val GEMINI = "gemini"
        /** For phone tests: `am start-foreground-service -n <package>/.task.TaskService --es goal "..." --ez small true --ez npu true --ez quiet true`. */
        private const val QUIET = "quiet"
        private const val FALLBACK = "fallback"
        private const val LOCAL = "local"
        /** Asks about the saved pages instead, as the `pages` probe does: `--es pages real,form,line,way`. */
        private const val PAGES = "pages"
        /** Only translates these lines, for tests: `--es words "Chọn điểm đón|mì xào"`. */
        private const val WORDS = "words"
        /** Hears the saved recordings instead of doing a task, and carries out nothing. For tests. */
        private const val CLIPS = "clips"
        private const val THINKING = "thinking"
        private const val NOTIFICATION = 2

        private val mutable = MutableStateFlow("")
        /** The latest line about the running or last task. */
        val state: StateFlow<String> = mutable.asStateFlow()

        /** The user's answer to [Work.ask]. */
        fun answer(ctx: Context, yes: Boolean) { ctx.startService(Intent(ctx, TaskService::class.java).setAction(ANSWER).putExtra(YES, yes)) }

        fun stop(ctx: Context) { ctx.startService(Intent(ctx, TaskService::class.java).setAction(STOP)) }

        /** Brings a [Work.parked] app to the real screen. */
        fun open(ctx: Context) { ctx.startService(Intent(ctx, TaskService::class.java).setAction(OPEN)) }

        /** Whether tasks run on a hidden display. */
        fun hidden(ctx: Context) = ctx.getSharedPreferences("tasks", MODE_PRIVATE).getBoolean("hidden", true)
        fun setHidden(ctx: Context, on: Boolean) = ctx.getSharedPreferences("tasks", MODE_PRIVATE).edit().putBoolean("hidden", on).apply()

        /** The words of an answer from the calendar, mails, photos or a service. They stay out of the log, also in a test, while its numbers show whether it is right. */
        private val UNSEEN = Regex("\\p{L}+")

        /** Whether [goal] stays on the phone, whatever happens: it is about the calendar, what was on the screen, or the user's photos or mails, or names an app of [Actions.personal]. */
        fun here(ctx: Context, goal: String): Boolean = own(ctx, goal) || Actions.appsIn(ctx, goal).any { Actions.personal(ctx, it.second) }

        /** The user's services that can have the answer to [goal]. A request to watch an app, or one that names an app, isn't for them. */
        fun services(ctx: Context, goal: String) = if (Watch.asked(goal) || Plan.saysRide(goal) || memory(ctx, goal)) emptyList() else Services.fitting(ctx, goal).let { all ->
            all.filter { s -> Topics.fit(goal, s.name, "") }.ifEmpty { all.takeIf { !photos(ctx, goal) && !mails(ctx, goal) && !Regex("\\bcalendar\\b", RegexOption.IGNORE_CASE).containsMatchIn(goal) && Actions.appsIn(ctx, goal).isEmpty() }.orEmpty() } }

        /** Whether Agent answers [goal] from the calendar itself: no app is named, or only the calendar app. */
        fun calendar(ctx: Context, goal: String) = !photos(ctx, goal) && !mails(ctx, goal) && !memory(ctx, goal) && Agenda.asks(goal) && !Watch.asked(goal) && Actions.appIn(ctx, goal)?.let { Actions.calendar(ctx, it.second) } != false

        /** Whether [goal] asks for something that the user saw on the screen before, also when it names the app that it was in. */
        fun memory(ctx: Context, goal: String) = Recollect.asks(goal) && !photos(ctx, goal) && !mails(ctx, goal) && !Watch.asked(goal) && !Plan.saysRide(goal)

        /** Whether Agent searches Google Photos for [goal]: it asks for the user's own photos, and names no other app. */
        fun photos(ctx: Context, goal: String) = Photos.asks(goal) && !Watch.asked(goal) && ctx.packageManager.getLaunchIntentForPackage(Photos.APP) != null &&
            Actions.appsIn(ctx, goal).none { (label, app) -> app != Photos.APP && !label.equals("Camera", ignoreCase = true) }

        /** Whether Agent looks through Gmail for [goal]: it asks for mails that the user has, and names no other app. */
        fun mails(ctx: Context, goal: String) = Mails.asks(goal) && !photos(ctx, goal) && !Watch.asked(goal) && ctx.packageManager.getLaunchIntentForPackage(Mails.APP) != null &&
            Actions.appsIn(ctx, goal).none { (label, app) -> app != Mails.APP && Purpose.named(label, goal) }

        /** The apps that can do [goal] alike when it names none, the one chosen last first. Null when there is nothing to choose from. */
        fun choices(ctx: Context, goal: String): Pair<Purpose, List<String>>? = if (photos(ctx, goal) || memory(ctx, goal) || Watch.asked(goal)) null else
            Purpose.of(goal, Actions.apps(ctx))?.let { (purpose, apps) -> purpose to apps.sorted().sortedByDescending { it == choice(ctx).getString(purpose.name, null) } }
        fun chose(ctx: Context, purpose: Purpose, app: String) = choice(ctx).edit().putString(purpose.name, app).apply()
        private fun choice(ctx: Context) = ctx.getSharedPreferences("choices", MODE_PRIVATE)

        /** Whether Agent answers [goal] in a way of its own, without a model working in an app. None of what it finds goes to Gemini. */
        fun own(ctx: Context, goal: String) = photos(ctx, goal) || mails(ctx, goal) || memory(ctx, goal) || calendar(ctx, goal) || services(ctx, goal).isNotEmpty()

        /** Starts the task with Gemma on the phone. Gemini only gets it when Gemma finds nothing, or isn't on this phone, and never when the [goal] holds something [local], see [Work.local]. */
        fun begin(ctx: Context, goal: String, local: Boolean = false) {
            val here = local || here(ctx, goal)
            if (here || Gemma.npuReady(ctx)) start(ctx, goal, small = true, npu = true, fallback = !here, local = local) else startGemini(ctx, goal, AGY_MODEL)
        }

        /** Gives the task to Gemini. An empty [model] is agy's own choice. */
        fun startGemini(ctx: Context, goal: String, model: String = "") = ContextCompat.startForegroundService(ctx,
            Intent(ctx, TaskService::class.java).putExtra(GOAL, goal).putExtra(GEMINI, model))

        /** [thinking] is how many tokens the model may think before each step. */
        fun start(ctx: Context, goal: String, small: Boolean = false, thinking: Int = 0, npu: Boolean = false, fallback: Boolean = false, local: Boolean = false) = ContextCompat.startForegroundService(ctx,
            Intent(ctx, TaskService::class.java).putExtra(GOAL, goal).putExtra(SMALL, small).putExtra(THINKING, thinking).putExtra(NPU, npu).putExtra(FALLBACK, fallback).putExtra(LOCAL, local))
    }
}
