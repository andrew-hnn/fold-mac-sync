package io.github.andrewhnn.agent

import android.Manifest
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.assistant.WakeService
import io.github.andrewhnn.agent.chat.Chat
import io.github.andrewhnn.agent.chat.Request
import io.github.andrewhnn.agent.glance.GlanceWidget
import io.github.andrewhnn.agent.mcp.Change
import io.github.andrewhnn.agent.mcp.ConnectService
import io.github.andrewhnn.agent.mcp.Scopes
import io.github.andrewhnn.agent.mcp.Services
import io.github.andrewhnn.agent.recall.RecallScreen
import io.github.andrewhnn.agent.recall.RecallService
import io.github.andrewhnn.agent.suggest.SuggestScreen
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Phone
import io.github.andrewhnn.agent.task.Pick
import io.github.andrewhnn.agent.task.TaskService
import io.github.andrewhnn.agent.task.Trails
import io.github.andrewhnn.agent.task.Work
import io.github.andrewhnn.agent.task.watch.WatchService
import io.github.andrewhnn.agent.task.watch.Watching
import io.github.andrewhnn.agent.ui.AboutPage
import io.github.andrewhnn.agent.ui.ChatActions
import io.github.andrewhnn.agent.ui.ChatPage
import io.github.andrewhnn.agent.ui.Home
import io.github.andrewhnn.agent.ui.HomeActions
import io.github.andrewhnn.agent.ui.HomePage
import io.github.andrewhnn.agent.ui.LocalLook
import io.github.andrewhnn.agent.ui.PhoneTheme
import io.github.andrewhnn.agent.ui.ServiceActions
import io.github.andrewhnn.agent.ui.ServiceCard
import io.github.andrewhnn.agent.ui.ServicePage
import io.github.andrewhnn.agent.ui.ServicesPage
import io.github.andrewhnn.agent.ui.Setup
import io.github.andrewhnn.agent.ui.SetupActions
import io.github.andrewhnn.agent.ui.OwnWords
import io.github.andrewhnn.agent.ui.SetupPage
import io.github.andrewhnn.agent.ui.WordsPage
import io.github.andrewhnn.agent.ui.SignIn
import io.github.andrewhnn.agent.ui.SignInPage
import io.github.andrewhnn.agent.ui.Swap
import io.github.andrewhnn.agent.ui.TaskPage
import io.github.andrewhnn.agent.ui.Turning
import io.github.andrewhnn.agent.ui.over
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Agent's own pages. An intent with a `probe` runs a phone test on the tests page, when it came through the alias `.Probe`, which only the shell can start. */
class MainActivity : ComponentActivity() {
    private val latest by lazy { mutableStateOf(intent) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Otherwise Android draws a white strip behind the gesture bar.
        window.isNavigationBarContrastEnforced = false
        Translate.prepare(this)
        setContent { PhoneTheme { Pages(latest.value) } }
    }

    override fun onResume() {
        super.onResume()
        // Also after the user has allowed the calendar.
        GlanceWidget.refresh(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        latest.value = intent
    }

    companion object {
        /** The extra that names the page to open. */
        const val PAGE = "page"
        /** A request that waits until the user is back on the first page. Not an extra: any app can send those, and a simple command runs at once. */
        var request: Request? = null
        const val HOME = "home"
        const val TASK = "task"
        const val CHAT = "chat"
        const val ABOUT = "about"
        const val RECALL = "recall"
        const val SETUP = "setup"
        const val SIGN_IN = "sign in"
        const val TESTS = "tests"
        const val SERVICES = "services"
        const val SUGGEST = "suggest"
        const val WORDS = "words"
    }
}

/** A page, and which entry is [shown] on the task page. */
private data class Place(val page: String, val shown: Long? = null) {
    val depth get() = when (page) {
        MainActivity.HOME -> 0
        MainActivity.SIGN_IN, MainActivity.TESTS, MainActivity.SERVICES, MainActivity.SUGGEST, MainActivity.WORDS -> 2
        else -> 1
    }
}

@Composable
private fun Pages(intent: Intent) {
    val ctx = LocalContext.current
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    var page by rememberSaveable { mutableStateOf(MainActivity.HOME) }
    /** The entry on the task page, or null for the task that [Work.now] holds. */
    var shown by rememberSaveable { mutableStateOf<Long?>(null) }
    /** The card for a new request. The words are null when it listens. */
    var asking by rememberSaveable { mutableStateOf(false) }
    var typed by rememberSaveable(stateSaver = REQUEST) { mutableStateOf<Request?>(null) }
    var request by rememberSaveable(stateSaver = REQUEST) { mutableStateOf<Request?>(null) }

    LaunchedEffect(intent) {
        if (intent.hasExtra("probe") && intent.component?.className.orEmpty().endsWith(".Probe")) page = MainActivity.TESTS
        intent.getStringExtra(MainActivity.PAGE)?.let {
            page = it
            asking = false
            request = MainActivity.request.also { MainActivity.request = null }
            intent.removeExtra(MainActivity.PAGE)
        }
    }
    LaunchedEffect(page, request) {
        if (page == MainActivity.HOME) request?.let { typed = it; asking = true; request = null }
    }
    LaunchedEffect(Unit) {
        AgyService.refresh(ctx)
        RecallService.start(ctx)
        withContext(Dispatchers.IO) { History.load(ctx); Chat.load(ctx); Services.load(ctx) }
    }

    val work by Work.now.collectAsState()
    val entries by History.entries.collectAsState()
    val watching by WatchService.now.collectAsState()
    val agy by AgyService.state.collectAsState()

    val talk by Chat.talk.collectAsState()
    val scope = rememberCoroutineScope()

    val on = object : HomeActions, ChatActions {
        override fun ask(text: String) = ask(Request(text))
        private fun ask(what: Request) { typed = what; asking = true }
        override fun speak() { typed = null; asking = true }
        override fun again(work: Work) = ask(Request(work.goal, local = work.local, phone = work.local, ready = true))
        override fun afresh(work: Work) { Trails.forget(ctx, work.trail); again(work) }
        override fun stop() = TaskService.stop(ctx)
        override fun allow(yes: Boolean) = TaskService.answer(ctx, yes)
        override fun open(work: Work) { if (work.parked) TaskService.open(ctx) else Actions.run(ctx, Command.OpenApp(work.app)) }
        override fun answer(work: Work, answer: String, remember: Boolean) {
            val question = work.outcome as? Outcome.Question ?: return
            if (remember) Profile.set(ctx, (Profile.get(ctx) + "\n" + question.remembered(answer)).trim())
            val goal = question.answered(work.goal, answer)
            Chat.follow(ctx, Pick.of(answer)?.name ?: answer, goal, work.local)
            TaskService.begin(ctx, goal, work.local)
            shown = null
        }
        override fun showWork() { shown = null; page = MainActivity.TASK }
        override fun show(entry: Entry) { shown = entry.time; page = MainActivity.TASK }
        override fun openWatch(watch: Watching) { WatchService.open(ctx, watch.id) }
        override fun stopWatching() { WatchService.stop(ctx) }
        override fun stopAsking() = Chat.stop(ctx)
        override fun recall() { page = MainActivity.RECALL }
        override fun chat() { Chat.rest(ctx); page = MainActivity.CHAT }
        override fun send(text: String) { scope.launch { Chat.send(ctx, text)?.let { ask(it) } } }
        override fun gemini(text: String) = Chat.ask(ctx, text)
        override fun signIn() { page = MainActivity.SIGN_IN }
        override fun link(address: String) = ctx.go(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
        override fun new() = Chat.new(ctx)
        override fun about() { page = MainActivity.ABOUT }
        override fun setup() { page = MainActivity.SETUP }
    }
    val before = if (page == MainActivity.SIGN_IN && request == null || page == MainActivity.TESTS || page == MainActivity.SERVICES || page == MainActivity.SUGGEST || page == MainActivity.WORDS) MainActivity.SETUP else MainActivity.HOME
    val back = { page = before }
    // On the big screen a task is beside the list, on the first page, and going back leaves Agent there.
    val place = if (page != MainActivity.TASK) Place(page) else if (wide) Place(MainActivity.HOME) else Place(page, shown)
    val pull = backGesture(place.page != MainActivity.HOME, back)

    var then by remember { mutableStateOf({}) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { then() }

    val current = work.takeIf { it.goal.isNotEmpty() && (!it.over || it.outcome is Outcome.Question) }
    val home = Home(current, agy.working == AgyService.ASKING, watching, entries)

    fun entry(id: Long?) = entries?.firstOrNull { it.time == id }

    /** The entry [id], or without one the task that runs or ran last. */
    @Composable
    fun Task(id: Long?, modifier: Modifier, back: (() -> Unit)?) {
        // A removed entry stays as it was while its page leaves.
        val kept = remember { arrayOfNulls<Entry>(1) }
        entry(id)?.let { kept[0] = it }
        val entry = kept[0]
        val what = entry?.work ?: work
        // The task that runs or ran last belongs to the session in use.
        val chat: (() -> Unit)? = if (entry == null) ({ page = MainActivity.CHAT }) else ({ Chat.open(ctx, entry); page = MainActivity.CHAT }).takeIf { remember(entry.time, talk) { Chat.has(entry) } }
        if (what.goal.isNotEmpty()) TaskPage(what, on, back, entry?.let { { History.remove(ctx, it.time); Chat.remove(ctx, it); shown = null; page = MainActivity.HOME } }, chat, modifier)
    }

    // The first page and Setup are as the user left them when they come back from a page behind them.
    val kept = rememberSaveableStateHolder()
    LaunchedEffect(page) { if (page == MainActivity.HOME) kept.removeState(MainActivity.SETUP) }
    Box(Modifier.fillMaxSize().background(LocalLook.current.ground)) {
        Turning(place, { from, to -> to.depth >= from.depth }, pull = pull, under = Place(before)) { at ->
            val full = Modifier.fillMaxSize().safeDrawingPadding().padding(vertical = 12.dp)
            val narrow = Modifier.align(Alignment.TopCenter).widthIn(max = 640.dp).then(full)
            when (at.page) {
                MainActivity.ABOUT -> {
                    var saved by remember { mutableStateOf(Profile.get(ctx)) }
                    AboutPage(saved, Profile.MAX, { Profile.set(ctx, it); saved = Profile.get(ctx) }, back, narrow)
                }
                MainActivity.RECALL -> RecallScreen(back, narrow)
                MainActivity.CHAT -> ChatPage(talk, work, on, back, narrow)
                MainActivity.SETUP -> kept.SaveableStateProvider(MainActivity.SETUP) { SetUp({ page = it }, back, narrow) }
                MainActivity.SIGN_IN -> GeminiSignIn(back, narrow)
                MainActivity.TESTS -> TestsPage(intent, full)
                MainActivity.SERVICES -> ServicePages(back, narrow)
                MainActivity.WORDS -> OwnNames(back, narrow)
                MainActivity.SUGGEST -> SuggestScreen({ page = MainActivity.RECALL }, back, narrow)
                MainActivity.TASK -> Task(at.shown, full, back)
                else -> kept.SaveableStateProvider(MainActivity.HOME) { if (wide) Row(full) {
                    // Something is always beside the list.
                    val beside = (entry(shown) ?: entries?.firstOrNull()?.takeIf { current == null })?.time
                    HomePage(home.copy(selected = beside), on, Modifier.width(396.dp))
                    Box(Modifier.weight(1f).fillMaxHeight().padding(end = 12.dp).clip(RoundedCornerShape(28.dp)).background(LocalLook.current.pane)) {
                        Swap(beside, Modifier.fillMaxSize()) { Task(it, Modifier.fillMaxSize().padding(vertical = 20.dp, horizontal = 8.dp), null) }
                    }
                } else HomePage(home, on, full) }
            }
        }
        if (asking) {
            key(typed) { AskSheet(
                typed, onClose = { asking = false },
                onStarted = { asking = false; if (page != MainActivity.CHAT) on.showWork() }, chat = page == MainActivity.CHAT,
                askPermission = { name, next -> then = next; permission.launch(name) },
            ) }
        }
    }
}

/** Keeps a request while Android recreates the page. A setting that it names is found again from its words. */
private val REQUEST = listSaver<Request?, Any>({ r -> if (r == null) emptyList() else listOf(r.text, r.asked, r.sure, r.local, r.phone, r.ready) }, { l -> if (l.isEmpty()) null else Request(l[0] as String, l[1] as String, l[2] as Boolean, l[3] as Boolean, l[4] as Boolean, l[5] as Boolean) })

/** What Setup found the last time, so that its page is right from the start. */
private var lastSetup = Setup()

/** Reads what is ready on the phone, again and again, because the user changes it in other apps. */
@Composable
private fun SetUp(open: (String) -> Unit, onBack: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val agy by AgyService.state.collectAsState()
    val entries by History.entries.collectAsState()
    val services by Services.all.collectAsState()
    val talk by Chat.talk.collectAsState()
    fun Setup.now(): Setup {
        fun has(name: String) = ctx.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
        return copy(
            mic = has(Manifest.permission.RECORD_AUDIO), contacts = has(Manifest.permission.READ_CONTACTS), calendar = has(Manifest.permission.READ_CALENDAR), notifications = has(Manifest.permission.POST_NOTIFICATIONS),
            shizukuRuns = Phone.running(), screenControl = Phone.problem() == null,
            wake = WakeService.wanted(ctx) && has(Manifest.permission.RECORD_AUDIO),
            assistant = ctx.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT),
        )
    }
    var setup by remember { mutableStateOf(lastSetup.copy(hidden = TaskService.hidden(ctx), names = GlanceWidget.names(ctx), speaks = Speaking.languages(ctx)).now()) }
    lastSetup = setup
    var speechNews by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (!ok) ctx.go(ctx.settings()) }

    LaunchedEffect(Unit) {
        while (true) {
            val news = withContext(Dispatchers.IO) { Gemma.finishDownload(ctx); Gemma.available(ctx) to Gemma.downloaded(ctx) }
            setup = setup.now().copy(model = news.first, modelNews = news.second?.let { "Downloading, %.1f of 3.5 GB".format(it / 1e9) }.orEmpty())
            delay(2_000)
        }
    }
    LaunchedEffect(speechNews) {
        val ready = runCatching { Speech.voices(ctx) {} }.getOrNull()?.map { it.language.substringBefore('-') } ?: return@LaunchedEffect
        setup = setup.copy(vietnamese = "vi" in ready, english = "en" in ready)
    }

    val on = object : SetupActions {
        override fun mic() = permission.launch(Manifest.permission.RECORD_AUDIO)
        override fun contacts() = permission.launch(Manifest.permission.READ_CONTACTS)
        override fun calendar() = permission.launch(Manifest.permission.READ_CALENDAR)
        override fun notifications() = permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        override fun speaks(language: String, on: Boolean) { Speaking.use(ctx, language, on); setup = setup.copy(speaks = Speaking.languages(ctx)) }
        override fun words() = open(MainActivity.WORDS)
        override fun vietnamese() = Speech.download(ctx, Speech.VIETNAMESE) { speechNews = it }
        override fun screenControl() { if (Phone.running()) Phone.askPermission() else ctx.packageManager.getLaunchIntentForPackage(Phone.SHIZUKU)?.let(ctx::go) }
        override fun hidden(on: Boolean) { TaskService.setHidden(ctx, on); setup = setup.copy(hidden = on) }
        override fun gemini() = open(MainActivity.SIGN_IN)
        override fun model() = Gemma.download(ctx)
        override fun assistant() = ctx.go(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
        override fun wake(on: Boolean) {
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return mic()
            WakeService.set(ctx, on)
            setup = setup.copy(wake = on)
        }
        override fun clearHistory() { History.clear(ctx); Chat.clear(ctx); Trails.clear(ctx) }
        override fun names(on: Boolean) { GlanceWidget.setNames(ctx, on); setup = setup.copy(names = on) }
        override fun tests() = open(MainActivity.TESTS)
        override fun services() = open(MainActivity.SERVICES)
        override fun suggest() = open(MainActivity.SUGGEST)
    }
    SetupPage(setup.copy(services = services.orEmpty().filter { it.connected }.map { it.name }, gemini = agy.signedIn, geminiBusy = agy.signInUrl != null, speechNews = speechNews, history = !entries.isNullOrEmpty() || talk?.turns?.isNotEmpty() == true), on, onBack, modifier)
}

@Composable
private fun GeminiSignIn(onBack: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val agy by AgyService.state.collectAsState()
    // Its notification keeps the sign-in alive while the user is on Google's page.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { AgyService.signIn(ctx) }
    SignInPage(
        SignIn(agy.signedIn, agy.installed, agy.working != null, agy.signInUrl != null, agy.error.orEmpty()),
        onStart = { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }, onStop = { AgyService.stop(ctx) },
        onPage = { agy.signInUrl?.let { ctx.go(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }, onCode = AgyService::submitCode, onBack = onBack, modifier = modifier,
    )
}

/** The services, and the one that the user opened. */
@Composable
private fun OwnNames(onBack: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    var names by remember { mutableStateOf(Speaking.words(ctx)) }
    WordsPage(Switch.entries.map { OwnWords(it.name, it.label, names[it].orEmpty()) }, { id, all -> Speaking.name(ctx, Switch.valueOf(id), all); names = Speaking.words(ctx) }, onBack, modifier)
}

@Composable
private fun ServicePages(onBack: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val services by Services.all.collectAsState()
    val state by ConnectService.state.collectAsState()
    // The notification of a sign-in leads here, and then to its service.
    var shown by rememberSaveable { mutableStateOf(state.id.ifEmpty { null }) }
    var next by remember { mutableStateOf({}) }
    // Its notification keeps the sign-in alive while the user is in the browser.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { next() }
    val on = object : ServiceActions {
        override fun add(address: String, name: String) = runCatching { Services.add(ctx, name, address) }.fold({ shown = it.id; if (!it.connected) connect(it.id); "" }, { it.message ?: "That address doesn’t work." })
        override fun show(id: String) { shown = id }
        override fun connect(id: String) = ConnectService.start(ctx, id)
        override fun signIn(id: String, chosen: List<String>) { next = { ConnectService.start(ctx, id, chosen) }; permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        override fun page() { state.page?.let { ctx.go(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }
        override fun stop() = ConnectService.stop(ctx)
        override fun client(id: String, client: String) { Services.change(ctx, id) { it.copy(client = client.trim(), typed = true) }; ConnectService.start(ctx, id) }
        override fun on(id: String, on: Boolean) = Services.change(ctx, id) { it.copy(on = on) }
        override fun gemini(id: String, on: Boolean) = Services.change(ctx, id) { it.copy(gemini = on) }
        override fun changes(id: String, on: Boolean) = Services.change(ctx, id) { it.copy(changes = on) }
        override fun words(id: String, words: String) = Services.change(ctx, id) { it.copy(words = words.trim()) }
        override fun signOut(id: String) { Services.signOut(ctx, id); ConnectService.forget() }
        override fun remove(id: String) { Services.remove(ctx, id); ConnectService.forget(); shown = null }
    }
    val cards = services.orEmpty().map { s ->
        val now = state.takeIf { it.id == s.id } ?: ConnectService.State()
        ServiceCard(s.id, s.name, s.url, s.words, s.on, s.gemini, s.changes.takeIf { Change.offered(s.tools).isNotEmpty() }, s.connected, s.requests.map { it.title }, now.working, now.choices, Scopes.usual(now.choices), now.page != null, now.needsClient, now.error)
    }
    val open = cards.firstOrNull { it.id == shown }
    val pull = backGesture(open != null) { shown = null }
    val kept = rememberSaveableStateHolder()
    Turning(shown.takeIf { open != null }, { _, to -> to != null }, pull = pull, under = null) { id ->
        val here = remember { arrayOfNulls<ServiceCard>(1) }
        // A removed service stays as it was while its page leaves.
        cards.firstOrNull { it.id == id }?.let { here[0] = it }
        here[0]?.let { ServicePage(it, on, { shown = null }, modifier) } ?: kept.SaveableStateProvider("list") { ServicesPage(cards, on, onBack, modifier) }
    }
}

private fun Context.settings() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
private fun Context.go(intent: Intent) { try { startActivity(intent) } catch (_: ActivityNotFoundException) { startActivity(settings()) } }
