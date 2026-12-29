package io.github.andrewhnn.agent.recall

import android.app.ForegroundServiceStartNotAllowedException
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.andrewhnn.agent.IPhoneService
import io.github.andrewhnn.agent.MainActivity
import io.github.andrewhnn.agent.R
import io.github.andrewhnn.agent.task.Node
import io.github.andrewhnn.agent.task.Packed
import io.github.andrewhnn.agent.task.Phone
import io.github.andrewhnn.agent.task.Screen
import io.github.andrewhnn.agent.suggest.Chips
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Reads the text of the page in front when it has changed and settled, keeps it in [Memory], and shows what fits it from before.
 * It only reads, only while the phone is unlocked, and nothing it reads leaves the phone or is logged.
 */
class RecallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    /** What was suggested, by its words, and when. */
    private val told = HashMap<String, Long>()
    private var lastCue = 0L
    private val chips by lazy { Chips(this, ::pause) { getSystemService(NotificationManager::class.java).cancel(CUE) } }
    private val pictures = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(self: Boolean) { scope.launch { scan() } }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, pictures)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try { startForeground(NOTIFICATION, ongoing(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) } catch (e: ForegroundServiceStartNotAllowedException) {
            // Android restarted it while Agent was in the background. It starts again when the user opens Agent.
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            STOP -> Memory.want(this, false)
            COPY -> copy(intent.getStringExtra(TEXT).orEmpty())
        }
        if (!Memory.wanted(this)) { stopSelf(); return START_NOT_STICKY }
        if (job?.isActive != true) job = scope.launch { run() }
        return START_STICKY
    }

    private suspend fun run() {
        scope.launch { scan() }
        scope.launch { while (true) { runCatching { Memory.of(this@RecallService).tidy() }; delay(TIDY_MS) } }
        while (true) {
            // Shizuku stops when the phone restarts, and the user can start it at any time.
            val problem = Phone.problem()
            if (problem != null) { tell(State(problem)); delay(10_000); continue }
            try {
                Phone.use(this) { follow(it) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                // The kind of error only: its message could hold text from the screen.
                Log.w(TAG, "Reading stopped: ${e.javaClass.simpleName}")
                tell(State("Reading the screen stopped. I’ll try again."))
                delay(10_000)
            }
        }
    }

    /** Its notification must not say that Agent remembers while it doesn't. */
    private fun tell(now: State) {
        if (!scope.isActive) return
        val before = mutable.value
        mutable.value = now
        if (now.news != before.news) getSystemService(NotificationManager::class.java).notify(NOTIFICATION, ongoing())
    }

    private suspend fun follow(phone: IPhoneService) {
        if (!phone.follow()) {
            tell(State("This phone can’t be read without pausing your accessibility services, so nothing is kept."))
            delay(600_000)
            return
        }
        coroutineScope {
            launch { chips.follow(phone) }
            pages(phone)
        }
    }

    private suspend fun pages(phone: IPhoneService) {
        var misses = 0
        var again = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val why = pause()
            tell(State(why.orEmpty(), running = true))
            if (why != null) { delay(5_000); continue }
            if (!again && phone.changed(0, WAIT_MS) != IPhoneService.CHANGED) continue
            again = false
            val start = SystemClock.elapsedRealtime()
            try { again = look(phone); misses = 0 } catch (e: IllegalStateException) {
                // Between two pages there can be nothing to read.
                if (e is CancellationException || ++misses >= 10) throw e
            }
            if (again) { delay(AGAIN_SOON_MS); continue }
            // A page that takes long to read is read less often.
            delay(((SystemClock.elapsedRealtime() - start) * 10).coerceIn(GAP_MS, LONGEST_GAP_MS))
        }
    }

    /** True when the page is worth another look soon. */
    private fun look(phone: IPhoneService): Boolean {
        val memory = Memory.of(this)
        val stamp = memory.stamp
        val got = read(this, phone)
        val page = got.page ?: return got.again
        if (pause() != null) return false
        // The user can have turned it off meanwhile.
        val kept = memory.keep(page, stamp) { Memory.wanted(this) && page.app !in Memory.leftOut(this) } ?: return false
        chips.turned()
        // One suggestion at a time, and the one in the text field is nearer.
        if (chips.showing) return false
        // Only what is on the screen now counts, not all that was on the page before.
        suggest(page.copy(id = kept.id), memory)
        return false
    }

    private fun suggest(now: Moment, memory: Memory) {
        // Not below 0, after the clock was set back.
        if (now.time - lastCue in 0 until BETWEEN_MS) return
        told.values.removeIf { now.time - it !in 0..AGAIN_MS }
        val out = Memory.leftOut(this)
        val cue = Cues.find(now, memory) { page, clue -> page.app !in out && plain(clue.text) !in told && !chips.done(clue.text, now.time) } ?: return
        told[plain(cue.clue.text)] = now.time
        lastCue = now.time
        show(cue)
    }

    /** Android's own suggestion bar is closed to apps, so this is a quiet notification that asks for a chip in the status bar. */
    private fun show(cue: Cue) {
        val notices = getSystemService(NotificationManager::class.java)
        notices.createNotificationChannel(NotificationChannel(CUES, "Suggestions from memory", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.PAGE, MainActivity.RECALL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val copy = PendingIntent.getForegroundService(this, 1, Intent(this, RecallService::class.java).setAction(COPY).putExtra(TEXT, cue.clue.text), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val from = if (cue.from.picture != null) "your screenshot" else cue.from.label
        // "Tomorrow" on an old page isn't the day after this one.
        val source = "From $from, ${DateUtils.getRelativeTimeSpanString(cue.from.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)}, about ${cue.key}"
        val builder = Notification.Builder(this, CUES).setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(cue.line.take(120)).setContentText(source)
            .setStyle(Notification.BigTextStyle().bigText(source))
            // Nothing of it on a locked phone.
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setOngoing(true).setTimeoutAfter(SHOWN_MS).setContentIntent(open)
            .addAction(Notification.Action.Builder(null as Icon?, "Copy ${cue.clue.text.take(24)}", copy).build())
            .addExtras(Bundle().apply { putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true); putBoolean("android.ongoingActivityNoti.automation", true) })
        if (Build.VERSION.SDK_INT >= 36) builder.setShortCriticalText(cue.clue.text.take(12))
        notices.notify(CUE, builder.build())
    }

    private fun copy(text: String) {
        getSystemService(NotificationManager::class.java).cancel(CUE)
        if (text.isNotEmpty()) getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("From Agent", text))
    }

    private suspend fun scan() = try { Screenshots.scan(this) } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "Screenshots: ${e.javaClass.simpleName}"); Unit }

    /** Why nothing is read now, or null. */
    private fun pause(): String? = when {
        !getSystemService(PowerManager::class.java).isInteractive || getSystemService(KeyguardManager::class.java).isKeyguardLocked -> "Paused while the phone is locked"
        getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE -> "Paused while the phone is warm"
        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) < LOW_BATTERY -> "Paused under $LOW_BATTERY % battery"
        else -> null
    }

    private fun ongoing(): Notification {
        val news = mutable.value.news
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Memory", NotificationManager.IMPORTANCE_MIN))
        val stop = PendingIntent.getForegroundService(this, 2, Intent(this, RecallService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(if (news.isEmpty()) "Agent remembers what you see" else "Agent remembers nothing now").setContentText(news.ifEmpty { "Only on this phone. Private apps are left out." })
            .setOngoing(true).addAction(Notification.Action.Builder(null as Icon?, "Stop", stop).build()).build()
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(pictures)
        scope.cancel()
        mutable.value = State()
        getSystemService(NotificationManager::class.java).cancel(CUE)
        super.onDestroy()
    }

    /** [news] is why nothing is kept at the moment, or empty. */
    data class State(val news: String = "", val running: Boolean = false)

    /** One reading: the [page] when it may be kept, and else [why] not. [secrets]: it speaks of a password or a code. [again]: it is moving or loading, so look again soon. */
    class Reading(val why: String, val page: Moment? = null, val secrets: Boolean = false, val again: Boolean = false)

    companion object {
        /** Reads the page in front and decides whether it may be kept. Keeps nothing itself. */
        fun read(ctx: Context, phone: IPhoneService): Reading {
            val read = phone.unprotected()
            if (read.isEmpty()) return Reading("protected window")
            if (read.size == 1) return Reading("nothing on the screen yet", again = true)
            val screen = Screen.of(Node.parse(JSONObject(Packed.open(read))))
            if (screen.app.isEmpty() || screen.loading) return Reading("still loading")
            val label = Memory.name(ctx, screen.app)
            return when {
                Private.app(screen.app, label) -> Reading("private or system app")
                screen.app in Memory.leftOut(ctx) -> Reading("left out by the user")
                Private.page(screen) || sites.private(screen) -> Reading("private page")
                else -> Moment.of(screen, label, System.currentTimeMillis())?.let { Reading("", it, screen.items.any { i -> Private.has(i.text) }) } ?: Reading("hardly any text")
            }
        }

        private val sites = Private.Sites()

        /** Takes a suggestion away, because what it comes from was forgotten. */
        fun hush(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(CUE)

        private const val TAG = "AgentRecall"
        private const val STOP = "stop"
        private const val COPY = "copy"
        private const val TEXT = "text"
        private const val CHANNEL = "memory"
        private const val CUES = "memory_cues"
        private const val NOTIFICATION = 50
        private const val CUE = 51
        private const val WAIT_MS = 5_000
        /** At most one reading in this time, on a page that never stands still. */
        private const val GAP_MS = 4_000L
        private const val AGAIN_SOON_MS = 500L
        private const val LONGEST_GAP_MS = 30_000L
        private const val TIDY_MS = 3_600_000L
        private const val BETWEEN_MS = 60_000L
        private const val AGAIN_MS = 24 * 3_600_000L
        private const val SHOWN_MS = 90_000L
        private const val LOW_BATTERY = 20

        private val mutable = MutableStateFlow(State())
        val state: StateFlow<State> = mutable.asStateFlow()

        /** Starts when the user wants it. Called when Agent opens and after a restart of the phone, see [RecallStart]. */
        fun start(ctx: Context) { if (Memory.wanted(ctx)) ContextCompat.startForegroundService(ctx, Intent(ctx, RecallService::class.java)) }
        fun set(ctx: Context, on: Boolean) {
            Memory.want(ctx, on)
            if (on) start(ctx) else ctx.stopService(Intent(ctx, RecallService::class.java))
        }
    }
}
