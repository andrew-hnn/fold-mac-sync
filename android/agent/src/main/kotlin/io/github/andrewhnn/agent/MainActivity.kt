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
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.andrewhnn.agent.assistant.WakeService
import io.github.andrewhnn.agent.assistant.AssistantService
import io.github.andrewhnn.agent.chat.Chat
import io.github.andrewhnn.agent.chat.Request
import io.github.andrewhnn.agent.chat.Talk
import io.github.andrewhnn.agent.chat.Turn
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
import io.github.andrewhnn.agent.task.TaskService
import io.github.andrewhnn.agent.task.Trails
import io.github.andrewhnn.agent.task.Work
import io.github.andrewhnn.agent.task.watch.WatchService
import io.github.andrewhnn.agent.task.watch.Watching
import io.github.andrewhnn.agent.ui.AboutPage
import io.github.andrewhnn.agent.ui.ChatActions
import io.github.andrewhnn.agent.ui.ChatPage
import io.github.andrewhnn.agent.ui.ChatsPage
import io.github.andrewhnn.agent.ui.Glow
import io.github.andrewhnn.agent.ui.Home
import io.github.andrewhnn.agent.ui.HomeActions
import io.github.andrewhnn.agent.ui.HomePage
import io.github.andrewhnn.agent.ui.LocalLook
import io.github.andrewhnn.agent.ui.OwnWords
import io.github.andrewhnn.agent.ui.PhoneTheme
import io.github.andrewhnn.agent.ui.ServiceActions
import io.github.andrewhnn.agent.ui.ServiceCard
import io.github.andrewhnn.agent.ui.ServicePage
import io.github.andrewhnn.agent.ui.ServicesPage
import io.github.andrewhnn.agent.ui.Setup
import io.github.andrewhnn.agent.ui.SetupActions
import io.github.andrewhnn.agent.ui.SetupPage
import io.github.andrewhnn.agent.ui.SetupPart
import io.github.andrewhnn.agent.ui.SetupPartPage
import io.github.andrewhnn.agent.ui.SignIn
import io.github.andrewhnn.agent.ui.SignInPage
import io.github.andrewhnn.agent.ui.Swap
import io.github.andrewhnn.agent.ui.TaskPage
import io.github.andrewhnn.agent.ui.Turning
import io.github.andrewhnn.agent.ui.WordsPage
import io.github.andrewhnn.agent.ui.glow
import io.github.andrewhnn.agent.ui.over
import io.github.andrewhnn.agent.voice.Aloud
import io.github.andrewhnn.agent.voice.Reader
import io.github.andrewhnn.agent.voice.Voice
import io.github.andrewhnn.agent.voice.VoiceModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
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
        /** The chat that the next page shows. Without one, a request begins a new chat. */
        var chat: Long? = null
        const val HOME = "home"
        const val CHATS = "chats"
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

/** A page, and what is [shown] on it: the chat on the chat page, the turn on the task page. */
private data class Place(val page: String, val shown: Long? = null) {
    val depth get() = when (page) {
        MainActivity.HOME -> 0
        MainActivity.CHAT -> 2
        MainActivity.TASK, MainActivity.SIGN_IN, MainActivity.TESTS, MainActivity.SERVICES, MainActivity.SUGGEST, MainActivity.WORDS -> 3
        else -> 1
    }
}

@Composable
private fun Pages(intent: Intent) {
    val ctx = LocalContext.current
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    var page by rememberSaveable { mutableStateOf(MainActivity.HOME) }
    /** Where the user came from to a chat, Memory, About you or Setup: the first page or the list of chats. */
    var from by rememberSaveable { mutableStateOf(MainActivity.HOME) }
    /** The open chat. One that the user hasn't asked anything in yet is only its id. */
    var chat by rememberSaveable { mutableStateOf(Chat.begin()) }
    /** What was typed in the open chat, so that folding the phone doesn't lose it. */
    var draft by rememberSaveable(chat) { mutableStateOf("") }
    /** The turn on the task page, or null for the task that [Work.now] holds. */
    var shown by rememberSaveable { mutableStateOf<Long?>(null) }
    /** The card for a new request. The words are null when it listens. */
    var asking by rememberSaveable { mutableStateOf(false) }
    /** Whether what it hears is a web search. */
    var searching by rememberSaveable { mutableStateOf(false) }
    var typed by rememberSaveable(stateSaver = REQUEST) { mutableStateOf<Request?>(null) }
    var request by rememberSaveable(stateSaver = REQUEST) { mutableStateOf<Request?>(null) }

    LaunchedEffect(intent) {
        if (intent.hasExtra("probe") && intent.component?.className.orEmpty().endsWith(".Probe")) page = MainActivity.TESTS
        intent.getStringExtra(MainActivity.PAGE)?.let {
            page = it
            from = MainActivity.HOME
            asking = false
            request = MainActivity.request.also { MainActivity.request = null }
            (MainActivity.chat.also { MainActivity.chat = null } ?: request?.let { Chat.begin() })?.let { chat = it }
            intent.removeExtra(MainActivity.PAGE)
        }
    }
    LaunchedEffect(page, request) {
        if (page == MainActivity.HOME || page == MainActivity.CHAT) request?.let { typed = it; asking = true; request = null }
    }
    LaunchedEffect(Unit) {
        AgyService.refresh(ctx)
        RecallService.start(ctx)
        withContext(Dispatchers.IO) { Chat.load(ctx); Services.load(ctx) }
    }

    val work by Work.now.collectAsState()
    val watching by WatchService.now.collectAsState()
    val agy by AgyService.state.collectAsState()

    val chats by Chat.all.collectAsState()
    val scope = rememberCoroutineScope()
    // The first page and Setup are as the user left them when they come back from a page behind them.
    val kept = rememberSaveableStateHolder()

    val on = object : HomeActions, ChatActions {
        /** Goes to a page that has more than one way to it. */
        private fun go(to: String) { if (page == MainActivity.HOME || page == MainActivity.CHATS) from = page; page = to }
        private fun open(talk: Long) { chat = talk; shown = null; go(MainActivity.CHAT) }
        override fun ask(text: String, web: Boolean) { open(Chat.begin()); send(text, web) }
        private fun ask(what: Request) { typed = what; asking = true }
        override fun speak(web: Boolean) {
            searching = web
            // On the first page it is for a new chat, which opens once something was said.
            if (page == MainActivity.HOME && !wide) chat = Chat.begin()
            typed = null
            asking = true
        }
        override fun again(work: Work) { Voice.typed(); ask(Request(work.goal, local = work.local, phone = work.local, ready = true)) }
        override fun afresh(work: Work) { Trails.refuse(ctx, work.trail); again(work) }
        override fun stop() = TaskService.stop(ctx)
        override fun allow(yes: Boolean) = TaskService.answer(ctx, yes)
        override fun open(work: Work) { if (work.parked) TaskService.open(ctx) else Actions.run(ctx, Command.OpenApp(work.app)) }
        override fun answer(work: Work, answer: String, remember: Boolean) { Voice.hush(); val talk = chats?.where(work)?.id ?: chat; Chat.answer(ctx, talk, work, answer, remember); open(talk) }
        override fun showWork() { chats?.where(work)?.let { open(it.id) } ?: run { shown = null; page = MainActivity.TASK } }
        override fun showAsking() { chats?.all?.firstOrNull { it.waiting }?.let { open(it.id) } }
        override fun show(talk: Talk) = open(talk.id)
        override fun steps(turn: Turn) { shown = turn.id; page = MainActivity.TASK }
        override fun openWatch(watch: Watching) { WatchService.open(ctx, watch.id) }
        override fun stopWatching() { WatchService.stop(ctx) }
        override fun stopGemini() = AgyService.stop(ctx)
        override fun stopAsking() { Voice.hush(); Chat.stop(ctx, chat) }
        override fun hush() = Voice.hush()
        override fun recall() = go(MainActivity.RECALL)
        override fun chats() { page = MainActivity.CHATS }
        override fun send(text: String, web: Boolean) {
            val talk = chat
            Voice.typed()
            // So that the chat also stays open on the small screen, when the phone is folded.
            go(MainActivity.CHAT)
            // The card would come up over another chat when the user left this one meanwhile.
            scope.launch { Chat.send(ctx, talk, text, web = web)?.let {
                if (chat == talk) ask(it) else withContext(Dispatchers.IO) { Chat.keep(ctx, talk, text, "This still needs your tap.", web = it.web) }
            } }
        }
        override fun signIn() { page = MainActivity.SIGN_IN }
        override fun link(address: String) = ctx.go(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
        /** The first page is an empty chat already, once what was typed there is gone. On the big screen that is beside the list. */
        override fun new() { if (wide) open(Chat.begin()) else { chat = Chat.begin(); kept.removeState(MainActivity.HOME); from = MainActivity.HOME; page = MainActivity.HOME } }
        override fun drop() { Chat.drop(ctx, chat); chat = Chat.begin(); page = from }
        override fun about() = go(MainActivity.ABOUT)
        override fun setup() = go(MainActivity.SETUP)
    }
    val before = when (page) {
        MainActivity.SIGN_IN -> if (request == null) MainActivity.SETUP else MainActivity.CHAT
        MainActivity.TESTS, MainActivity.SERVICES, MainActivity.SUGGEST, MainActivity.WORDS -> MainActivity.SETUP
        // Its steps were opened from there. One that no chat has comes from the first page.
        MainActivity.TASK -> if (shown == null) MainActivity.HOME else MainActivity.CHAT
        MainActivity.HOME, MainActivity.CHATS -> MainActivity.HOME
        else -> from
    }
    val back = { page = before }
    // On the big screen the chat, or the steps of a task, are beside the list, on the first page.
    fun place(page: String) = if (wide && (page == MainActivity.CHAT || page == MainActivity.TASK || page == MainActivity.CHATS)) Place(MainActivity.HOME) else Place(page, when (page) { MainActivity.CHAT -> chat; MainActivity.TASK -> shown; else -> null })
    val place = place(page)
    val pull = backGesture(place.page != MainActivity.HOME || page == MainActivity.TASK, back)

    var then by remember { mutableStateOf({}) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { then() }

    // Also while its steps are shown, and through a fold of the phone.
    ReadAloud(chat.takeIf { wide || page == MainActivity.CHAT || page == MainActivity.TASK })
    val heard by Voice.now.collectAsState()

    val current = work.takeIf { it.goal.isNotEmpty() && (!it.over || it.outcome is Outcome.Question) }
    val home = Home(current, agy.working == AgyService.ASKING, watching, chats?.all, beside = wide, selected = chat.takeIf { wide })

    /** The task of the turn [id], or without one the task that runs or ran last. */
    @Composable
    fun Task(id: Long?, modifier: Modifier) {
        // A removed one stays as it was while its page leaves.
        val kept = remember { arrayOfNulls<Work>(1) }
        chats?.with(id ?: 0)?.turns?.first { it.id == id }?.work?.let { kept[0] = it }
        val what = kept[0] ?: work
        // What still runs, or waits for the user, isn't over.
        val live = id == null || what == work && (!what.over || what.outcome is Outcome.Question)
        if (what.goal.isNotEmpty()) TaskPage(what, on, back, if (live) null else ({ Chat.remove(ctx, id!!); back() }), modifier)
    }

    /** The chat [id]. A removed one stays as it was while its page leaves. */
    @Composable
    fun Talking(id: Long, modifier: Modifier, list: (() -> Unit)?) {
        val kept = remember { arrayOfNulls<Talk>(1) }
        chats?.get(id)?.let { kept[0] = it }
        ChatPage(chats?.get(id) ?: kept[0].takeIf { id != chat }, work, on, list, if (id == chat) draft else "", { draft = it }, modifier, heard)
    }

    LaunchedEffect(page) { if (page == MainActivity.HOME || page == MainActivity.CHATS) kept.removeState(MainActivity.SETUP) }
    val waits = chats?.get(chat)?.waiting == true
    val soft by animateDpAsState(if (asking) 20.dp else 0.dp, MaterialTheme.motionScheme.slowEffectsSpec())
    Box(Modifier.fillMaxSize().background(LocalLook.current.ground)) {
        Box(if (soft > .5.dp) Modifier.blur(soft) else Modifier) { Turning(place, { from, to -> to.depth >= from.depth }, pull = pull, under = place(before)) { at ->
            Box(Modifier.fillMaxSize().glow(when (at.page) {
                MainActivity.HOME -> Glow.START
                MainActivity.CHATS -> Glow.LIST
                MainActivity.CHAT -> Glow.CHAT
                else -> Glow.PAGE
            }, waits && (at.page == MainActivity.CHAT || wide && at.page == MainActivity.HOME)))
            val full = Modifier.fillMaxSize().safeDrawingPadding().padding(vertical = 12.dp)
            val narrow = Modifier.align(Alignment.TopCenter).widthIn(max = 640.dp).then(full)
            when (at.page) {
                MainActivity.ABOUT -> {
                    var saved by remember { mutableStateOf(Profile.get(ctx)) }
                    AboutPage(saved, Profile.MAX, { Profile.set(ctx, it); saved = Profile.get(ctx) }, back, narrow)
                }
                MainActivity.RECALL -> RecallScreen(back, narrow)
                MainActivity.CHAT -> Talking(at.shown!!, narrow, on::chats)
                MainActivity.CHATS -> kept.SaveableStateProvider(MainActivity.CHATS) { ChatsPage(home, on, back, narrow) }
                MainActivity.SETUP -> kept.SaveableStateProvider(MainActivity.SETUP) { SetUp({ page = it }, back, narrow) }
                MainActivity.SIGN_IN -> GeminiSignIn(back, narrow)
                MainActivity.TESTS -> TestsPage(intent, full)
                MainActivity.SERVICES -> ServicePages(back, narrow)
                MainActivity.WORDS -> OwnNames(back, narrow)
                MainActivity.SUGGEST -> SuggestScreen({ page = MainActivity.RECALL }, back, narrow)
                MainActivity.TASK -> Task(at.shown, narrow)
                else -> kept.SaveableStateProvider(MainActivity.HOME) { if (wide) Row(full) {
                    ChatsPage(home, on, null, Modifier.width((LocalConfiguration.current.screenWidthDp.dp * .45f).coerceIn(300.dp, 396.dp)))
                    Box(Modifier.weight(1f).fillMaxHeight().padding(end = 12.dp).clip(RoundedCornerShape(28.dp)).background(LocalLook.current.glass.copy(alpha = .5f))) {
                        val pane = Modifier.fillMaxSize().padding(vertical = 20.dp, horizontal = 8.dp)
                        Swap(if (page == MainActivity.TASK) Place(page, shown) else Place(MainActivity.CHAT, chat), Modifier.fillMaxSize()) {
                            if (it.page == MainActivity.TASK) Task(it.shown, pane) else Talking(it.shown!!, pane, null)
                        }
                    }
                } else HomePage(home, on, narrow) }
            }
        } }
        if (asking) {
            key(chat, typed) { AskSheet(
                chat, typed, searching, onClose = { asking = false }, onStarted = { asking = false; if (page == MainActivity.HOME) from = page; page = MainActivity.CHAT },
                askPermission = { name, next -> then = next; permission.launch(name) },
            ) }
        }
    }
}

/** Keeps a request while Android recreates the page. A setting that it names is found again from its words. */
private val REQUEST = listSaver<Request?, Any>({ r -> if (r == null) emptyList() else listOf(r.text, r.asked, r.sure, r.local, r.phone, r.ready, r.web) }, { l -> if (l.isEmpty()) null else Request(l[0] as String, l[1] as String, l[2] as Boolean, l[3] as Boolean, l[4] as Boolean, l[5] as Boolean, web = l[6] as Boolean) })

/** What Setup found the last time, so that its page is right from the start. */
private var lastSetup = Setup()

/** Reads what is ready on the phone, again and again, because the user changes it in other apps. */
@Composable
private fun SetUp(open: (String) -> Unit, onBack: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val agy by AgyService.state.collectAsState()
    val services by Services.all.collectAsState()
    val chats by Chat.all.collectAsState()
    fun Setup.now(): Setup {
        fun has(name: String) = ctx.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
        return copy(
            mic = has(Manifest.permission.RECORD_AUDIO), contacts = has(Manifest.permission.READ_CONTACTS), calendar = has(Manifest.permission.READ_CALENDAR), notifications = has(Manifest.permission.POST_NOTIFICATIONS),
            shizukuRuns = Phone.running(), screenControl = Phone.problem() == null,
            screenText = AssistantService.screen(ctx), blockedText = AssistantService.blocked(ctx),
            wake = WakeService.wanted(ctx) && has(Manifest.permission.RECORD_AUDIO),
            assistant = ctx.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT),
        )
    }
    var setup by remember { mutableStateOf(lastSetup.copy(hidden = TaskService.hidden(ctx), names = GlanceWidget.names(ctx), aloud = Voice.aloud(ctx).ordinal, reader = Voice.reader(ctx).ordinal, speaks = Speaking.languages(ctx)).now()) }
    lastSetup = setup
    var speechNews by remember { mutableStateOf("") }
    var ways by remember { mutableStateOf(Trails.any(ctx)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (!ok) ctx.go(ctx.settings()) }

    LaunchedEffect(Unit) {
        while (true) {
            val news = withContext(Dispatchers.IO) { Gemma.finishDownload(ctx); Gemma.available(ctx) to Gemma.downloaded(ctx) }
            val small = withContext(Dispatchers.IO) { (if (Gemma.npuReady(ctx)) null else Gemma.ready(ctx)) to Gemma.smallDownloaded(ctx) }
            setup = setup.now().copy(model = news.first, modelNews = news.second?.let { "Downloading, %.1f of 3.5 GB".format(it / 1e9) }.orEmpty(), small = small.first, smallNews = small.second?.let { "Downloading, %.1f of 2.6 GB".format(it / 1e9) }.orEmpty())
            val voice = withContext(Dispatchers.IO) { VoiceModel.finish(ctx) }
            setup = setup.copy(silent = Voice.silent(ctx), voice = voice.ready, voiceNews = voice.news, voiceBusy = voice.busy)
            delay(2_000)
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { try { awaitCancellation() } finally { Voice.endSample() } } }
    LaunchedEffect(speechNews) {
        val ready = runCatching { Speech.voices(ctx) {} }.getOrNull()?.map { it.language.substringBefore('-') } ?: return@LaunchedEffect
        setup = setup.copy(vietnamese = "vi" in ready, english = "en" in ready)
    }

    var players by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    LaunchedEffect(Unit) {
        val (all, usual) = withContext(Dispatchers.IO) { Players.all(ctx) to Players.usual(ctx) }
        players = all
        setup = setup.copy(players = all.map { it.first }, player = all.indexOfFirst { it.second == usual }.coerceAtLeast(0))
    }

    val on = object : SetupActions {
        override fun mic() = permission.launch(Manifest.permission.RECORD_AUDIO)
        override fun contacts() = permission.launch(Manifest.permission.READ_CONTACTS)
        override fun calendar() = permission.launch(Manifest.permission.READ_CALENDAR)
        override fun notifications() = permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        override fun speaks(language: String, on: Boolean) { Speaking.use(ctx, language, on); setup = setup.copy(speaks = Speaking.languages(ctx)) }
        override fun words() = open(MainActivity.WORDS)
        override fun aloud(choice: Int) { Voice.set(ctx, Aloud.entries[choice]); setup = setup.copy(aloud = choice) }
        override fun reader(choice: Int) { Voice.choose(ctx, Reader.entries[choice]); setup = setup.copy(reader = choice, silent = Voice.silent(ctx)) }
        override fun player(choice: Int) { players.getOrNull(choice)?.let { Players.use(ctx, it.second); setup = setup.copy(player = choice) } }
        override fun voice() = VoiceModel.download(ctx)
        override fun vietnamese() = Speech.download(ctx, Speech.VIETNAMESE) { speechNews = it }
        override fun screenControl() { if (Phone.running()) Phone.askPermission() else ctx.packageManager.getLaunchIntentForPackage(Phone.SHIZUKU)?.let(ctx::go) }
        override fun hidden(on: Boolean) { TaskService.setHidden(ctx, on); setup = setup.copy(hidden = on) }
        override fun gemini() = open(MainActivity.SIGN_IN)
        override fun model() = Gemma.download(ctx)
        override fun small() = Gemma.downloadSmall(ctx)
        override fun assistant() = ctx.go(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
        override fun screenText(on: Boolean) { AssistantService.screen(ctx, on); setup = setup.copy(screenText = on) }
        override fun wake(on: Boolean) {
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return mic()
            WakeService.set(ctx, on)
            setup = setup.copy(wake = on)
        }
        override fun clearHistory() { Chat.clear(ctx); Trails.clear(ctx); ways = false }
        override fun names(on: Boolean) { GlanceWidget.setNames(ctx, on); setup = setup.copy(names = on) }
        override fun tests() = open(MainActivity.TESTS)
        override fun services() = open(MainActivity.SERVICES)
        override fun suggest() = open(MainActivity.SUGGEST)
    }
    val now = setup.copy(services = services.orEmpty().filter { it.connected }.map { it.name }, gemini = agy.signedIn, geminiBusy = agy.signInUrl != null, speechNews = speechNews, history = !chats?.all.isNullOrEmpty() || ways)
    var part by rememberSaveable { mutableStateOf<SetupPart?>(null) }
    val pull = backGesture(part != null) { part = null }
    val kept = rememberSaveableStateHolder()
    Turning(part, { _, to -> to != null }, pull = pull, under = null) { at ->
        if (at != null) SetupPartPage(at, now, on, { part = null }, modifier) else kept.SaveableStateProvider("list") { SetupPage(now, on, { part = it }, onBack, modifier) }
    }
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
