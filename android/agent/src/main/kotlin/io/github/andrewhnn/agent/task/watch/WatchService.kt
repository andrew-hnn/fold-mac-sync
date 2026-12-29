package io.github.andrewhnn.agent.task.watch

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.BatteryManager
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.andrewhnn.agent.Actions
import io.github.andrewhnn.agent.Gemma
import io.github.andrewhnn.agent.IPhoneService
import io.github.andrewhnn.agent.R
import io.github.andrewhnn.agent.task.DisplayHands
import io.github.andrewhnn.agent.task.Guard
import io.github.andrewhnn.agent.task.LOST
import io.github.andrewhnn.agent.task.lost
import io.github.andrewhnn.agent.task.Phone
import io.github.andrewhnn.agent.task.read
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps up to [MOST] watches, each with its app on a hidden display. It only reads: nothing is tapped or typed. When a
 * watch finds what it looks for, a notification moves the app to the real screen.
 */
class WatchService : Service() {
    /** A watch and its display. Once [found] it is no longer read, and waits for the user until [until]. */
    private class Running(val id: Int, val watch: Watch, val label: String) {
        @Volatile var display = -1
        @Volatile var found = false
        /** The user tapped "Found it", and the app is moving. */
        @Volatile var opening = false
        var until = watch.endsAt
        var outline: String? = null
        /** The first screen has stopped changing. */
        var started = false
        var misses = 0
        /** How often in a row the browser hid its page. */
        var hidden = 0
        var reads = 0

        /** Begins with a new display. What the watch has seen so far stays. */
        fun again() { display = -1; outline = null; started = false; misses = 0; hidden = 0; reads = 0 }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watches = ConcurrentHashMap<Int, Running>()
    private var session: Job? = null
    /** Set while the Shizuku service is bound. */
    @Volatile private var phone: IPhoneService? = null
    private var model: Gemma.Loaded? = null
    private var modelUsed = 0L
    private var nextId = 0
    @Volatile private var paused = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION, ongoing(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        when (intent?.action) {
            START -> add(intent.getStringExtra(GOAL).orEmpty(), intent.getIntExtra(MINUTES, DEFAULT_MINUTES), intent.getIntExtra(DISPLAY, -1))
            OPEN -> watches[intent.data?.lastPathSegment?.toIntOrNull()]?.let(::open)
            STOP -> {
                // Their displays end with the watching, so a tap on the result has to open the app the usual way.
                watches.values.filter { it.found }.forEach { tell(it.id, "Found it in ${it.label}", "Tap to open the app.", it.watch.app) }
                val displays = watches.values.map { it.display }.filter { it >= 0 }
                watches.clear()
                phone?.let { p -> scope.launch { displays.forEach { d -> runCatching { p.leave(d) } } } }
            }
        }
        if (watches.isEmpty()) stopSelf() else if (session?.isActive != true) session = scope.launch { run() }
        refresh()
        return START_NOT_STICKY
    }

    private fun add(goal: String, minutes: Int, display: Int) {
        val app = Actions.appIn(this, goal)
        val problem = when {
            app == null -> "Name the app to watch in your request."
            watches.size >= MOST -> "I'm watching $MOST things already. Stop those first."
            else -> Phone.problem()
        }
        if (problem != null) {
            if (display >= 0) runCatching { phone?.leave(display) }
            return tell(++nextId, "Not watching", problem)
        }
        val (label, packageName) = app!!
        val id = ++nextId
        val watch = Watch(goal, packageName, System.currentTimeMillis() + minutes * 60_000L, ::ask)
        watches[id] = Running(id, watch, label).also { it.display = display }
    }

    private suspend fun run() {
        try {
            Phone.use(this) { service ->
                phone = service
                while (watches.isNotEmpty()) {
                    val started = System.currentTimeMillis()
                    paused().let { if (it != paused) { paused = it; refresh() } }
                    for (w in watches.values.toList()) if (watches[w.id] === w) step(service, w)
                    unload(IDLE_MODEL_MS)
                    // A screen that never stops moving must not be read all the time.
                    val gap = if (watches.values.all { it.started || it.found }) EVERY_MS.toLong() else MIN_GAP_MS
                    delay((gap - (System.currentTimeMillis() - started)).coerceAtLeast(0))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Watching failed", e)
            phone = null
            // The hidden displays went with Shizuku. What was found is told, and the rest is opened again when it is back.
            if (lost(e)) {
                for (w in watches.values.toList()) if (w.found) { if (watches.remove(w.id, w)) tell(w.id, "Found it in ${w.label}", "Tap to open the app.", w.watch.app) } else w.again()
                if (watches.isNotEmpty() && !Phone.back(BACK_MS)) { watches.values.forEach { tell(it.id, "Stopped watching ${it.label}", LOST, it.watch.app) }; watches.clear() }
            } else {
                watches.values.forEach { tell(it.id, "Stopped watching ${it.label}", e.message ?: e.toString(), it.watch.app) }
                watches.clear()
            }
            refresh()
        } finally {
            phone = null
            unload(0)
        }
        withContext(Dispatchers.Main) {
            session = null
            // One can have been added while the last one ended.
            if (watches.isEmpty()) stopSelf() else session = scope.launch { run() }
        }
    }

    /** One look at one watch. Waits for its screen to change, at most its share of [EVERY_MS]. */
    private fun step(phone: IPhoneService, w: Running) {
        check(phone.asBinder().isBinderAlive) { LOST }
        if (w.found) {
            // Moving the app away makes the display look gone.
            val gone = System.currentTimeMillis() >= w.until || phone.changed(w.display, 0) == IPhoneService.GONE
            if (gone && !w.opening) end(phone, w, null)
            return
        }
        stopReason(w)?.let { return end(phone, w, it) }
        if (paused) return
        if (w.display < 0) return start(phone, w)
        if (phone.changed(w.display, EVERY_MS / watches.size.coerceAtLeast(1)) == IPhoneService.GONE) {
            return end(phone, w, "${w.label} left the hidden screen, for example because you opened it.")
        }
        // Stop can have been tapped while this waited.
        if (watches[w.id] !== w) return
        val read = runCatching { DisplayHands(phone, w.display, Actions.web(this, w.watch.app), Actions.browser(this, w.watch.app)).read() }.getOrNull()?.takeIf { it.app == w.watch.app }
        // The page can be loading again. What is left on the screen is only the browser's bar, so it doesn't count.
        if (read?.hides == true) { if (++w.hidden >= HIDDEN_AFTER) end(phone, w, Guard.HIDDEN); return }
        w.hidden = 0
        val screen = read?.takeIf { it.items.isNotEmpty() }
        if (screen == null) {
            if (++w.misses == REOPEN_AFTER) launch(phone, w)
            if (w.misses >= GIVE_UP_AFTER) end(phone, w, "I can't read ${w.label} any more.")
            return
        }
        w.misses = 0
        // A booked ride may be watched, because nothing is tapped.
        Guard.locked(screen)?.let { return end(phone, w, it) }
        if (!w.started) {
            // A loading screen would be taken for the first reading.
            val outline = screen.outline()
            w.started = outline == w.outline || ++w.reads >= REOPEN_AFTER
            w.outline = outline
            if (!w.started) return
        }
        val found = try { w.watch.see(screen) } catch (e: Exception) { return end(phone, w, e.message ?: e.toString()) }
        if (found != null && watches[w.id] === w) {
            w.found = true
            w.until = System.currentTimeMillis() + KEEP_MS
            tell(w.id, "Found it in ${w.label}", found, open = service(OPEN, w.id))
            refresh()
        }
    }

    private fun start(phone: IPhoneService, w: Running) {
        w.display = phone.hide()
        if (w.display < 0) return end(phone, w, "This phone didn't allow a hidden screen, so I can't watch.")
        when (launch(phone, w)) {
            IPhoneService.IN_USE -> end(phone, w, "You have ${w.label} open. Leave it and start the watch again.")
            IPhoneService.TAKEN -> end(phone, w, "Agent is using ${w.label} already.")
            IPhoneService.REFUSED -> end(phone, w, "${w.label} can't be opened on a hidden screen.")
        }
    }

    private fun launch(phone: IPhoneService, w: Running): Int {
        val component = packageManager.getLaunchIntentForPackage(w.watch.app)?.component ?: return IPhoneService.REFUSED
        return phone.launch(w.display, component.flattenToString())
    }

    private fun stopReason(w: Running): String? = when {
        w.watch.over() -> "The time is up, and it didn't happen."
        getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE -> "The phone got too warm."
        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) < LOW_BATTERY -> "The battery is under $LOW_BATTERY %."
        else -> null
    }

    private fun paused() = getSystemService(KeyguardManager::class.java).isKeyguardLocked || !getSystemService(PowerManager::class.java).isInteractive

    /** Removes [w] and its display. [why] is told to the user, when there is something to tell. */
    private fun end(phone: IPhoneService, w: Running, why: String?) {
        if (!watches.remove(w.id, w)) return
        if (w.display >= 0) runCatching { phone.leave(w.display) }
        if (why != null) tell(w.id, "Stopped watching ${w.label}", why, w.watch.app)
        // A tap on "Found it" would do nothing now, so it opens the app instead.
        else if (w.found) tell(w.id, "Found it in ${w.label}", "Tap to open the app.", w.watch.app)
        refresh()
    }

    /** The user tapped "Found it". */
    private fun open(w: Running) {
        val phone = phone ?: return
        if (!w.found || w.opening) return
        w.opening = true
        scope.launch {
            when (runCatching { phone.show(w.display) }.getOrDefault(IPhoneService.NOT_MOVED)) {
                IPhoneService.MOVED -> notices().cancel(FOUND_BASE + w.id)
                IPhoneService.RESTARTED -> tell(w.id, "${w.label} started again", "Look for it there once more.", w.watch.app)
                IPhoneService.LOCKED -> {
                    w.opening = false
                    return@launch tell(w.id, "Unlock first", "Then tap here to open ${w.label}.", open = service(OPEN, w.id))
                }
                else -> tell(w.id, "I couldn't move ${w.label}", "Tap to open it.", w.watch.app)
            }
            // The app has arrived or is opened the usual way, so the display isn't needed.
            watches.remove(w.id, w)
            runCatching { phone.leave(w.display) }
            refresh()
        }
    }

    /** The model is loaded at the first question only, because it is large, and most prices need none. */
    private fun ask(rules: String, situation: String, shape: String): String {
        val loaded = model ?: (if (Gemma.npuReady(this)) Gemma.openNpu(this, small = true) else Gemma.open(this, file = Gemma.small(this).takeIf { it.exists() } ?: Gemma.model(this))).also { model = it }
        return Gemma.decide(loaded.engine, rules, situation, shape).also { modelUsed = System.currentTimeMillis() }
    }

    private fun unload(idle: Long) {
        if (System.currentTimeMillis() - modelUsed < idle) return
        runCatching { model?.engine?.close() }
        model = null
    }

    override fun onDestroy() {
        watches.clear()
        mutable.value = emptyList()
        scope.cancel()
    }

    private fun notices() = getSystemService(NotificationManager::class.java)

    private fun refresh() {
        mutable.value = watches.values.sortedBy { it.id }.map { Watching(it.id, it.label, it.watch.goal, it.watch.endsAt, it.found) }
        kept(this).edit().putStringSet(GOALS, watches.values.filter { !it.found }.map { it.watch.goal }.toSet()).apply()
        if (watches.isNotEmpty()) notices().notify(NOTIFICATION, ongoing())
    }

    private fun ongoing(): Notification {
        notices().createNotificationChannel(NotificationChannel(CHANNEL, "Watching", NotificationManager.IMPORTANCE_LOW))
        val time = android.text.format.DateFormat.getTimeFormat(this)
        val lines = watches.values.sortedBy { it.id }.joinToString("\n") {
            if (it.found) "${it.label}: found it" else "${it.label} until ${time.format(Date(it.watch.endsAt))}: ${it.watch.goal}"
        }
        val title = if (paused) "Watching is paused while the screen is off" else "Agent is watching"
        return onLockScreen(Notification.Builder(this, CHANNEL), title, lines, "Agent is watching")
            .setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null as Icon?, "Stop", service(STOP, 0)).build())
            .build()
    }

    /** A result. A tap does [open], or opens [app]. */
    private fun tell(id: Int, title: String, text: String, app: String? = null, open: PendingIntent? = null) {
        notices().createNotificationChannel(NotificationChannel(FOUND_CHANNEL, "Watch results", NotificationManager.IMPORTANCE_HIGH))
        val tap = open ?: app?.let { packageManager.getLaunchIntentForPackage(it) }
            ?.let { PendingIntent.getActivity(this, id, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        notices().notify(FOUND_BASE + id, onLockScreen(Notification.Builder(this, FOUND_CHANNEL), title, text, "Agent has news")
            // Android puts an app's notifications in one bundle, and a result would be hidden in it.
            .setGroup("found$id").setContentIntent(tap).setAutoCancel(true).build())
    }

    /** What was asked and found stays off the lock screen. */
    private fun onLockScreen(b: Notification.Builder, title: String, text: String, public: String) = b
        .setSmallIcon(R.drawable.ic_launcher_foreground)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setPublicVersion(Notification.Builder(this, b.build().channelId).setSmallIcon(R.drawable.ic_launcher_foreground).setContentTitle(public).build())

    /** A tap that comes back to this service. The id is in the data, so two watches don't share one intent. */
    private fun service(action: String, id: Int) = PendingIntent.getForegroundService(this, id,
        Intent(this, WatchService::class.java).setAction(action).setData(Uri.parse("watch:/$id")), PendingIntent.FLAG_IMMUTABLE)

    companion object {
        private const val TAG = "AgentWatch"
        /** The user can stay in a banking app for a while. */
        private const val BACK_MS = 10 * 60_000L
        private const val GOALS = "goals"
        private const val START = "start"
        private const val OPEN = "open"
        private const val STOP = "stop"
        private const val GOAL = "goal"
        private const val MINUTES = "minutes"
        private const val DISPLAY = "display"
        private const val CHANNEL = "watching"
        private const val FOUND_CHANNEL = "watch_results"
        private const val NOTIFICATION = 30
        private const val FOUND_BASE = 31
        private const val MOST = 2
        private const val DEFAULT_MINUTES = 120
        private const val EVERY_MS = 5_000
        private const val MIN_GAP_MS = 1_000L
        private const val IDLE_MODEL_MS = 120_000L
        private const val KEEP_MS = 600_000L
        private const val LOW_BATTERY = 20
        private const val REOPEN_AFTER = 6
        private const val GIVE_UP_AFTER = 18
        private const val HIDDEN_AFTER = 4

        private val mutable = MutableStateFlow<List<Watching>>(emptyList())
        val now: StateFlow<List<Watching>> = mutable.asStateFlow()

        private fun kept(ctx: Context) = ctx.getSharedPreferences("watching", Context.MODE_PRIVATE)
        /** What was still watched for when Android closed Agent or the phone restarted. */
        fun lost(ctx: Context): Set<String> = kept(ctx).getStringSet(GOALS, null).orEmpty() - now.value.map { it.goal }.toSet()

        /** Watches the app named in [goal] for what it says. [display] is a hidden one where a task has opened the right page already. */
        fun start(ctx: Context, goal: String, display: Int = -1, minutes: Int = DEFAULT_MINUTES) = ContextCompat.startForegroundService(ctx,
            Intent(ctx, WatchService::class.java).setAction(START).putExtra(GOAL, goal).putExtra(MINUTES, minutes).putExtra(DISPLAY, display))

        /** Brings the app of a watch that has found something to the real screen. */
        fun open(ctx: Context, id: Int) = ContextCompat.startForegroundService(ctx,
            Intent(ctx, WatchService::class.java).setAction(OPEN).setData(Uri.parse("watch:/$id")))

        fun stop(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, WatchService::class.java).setAction(STOP))
    }
}
