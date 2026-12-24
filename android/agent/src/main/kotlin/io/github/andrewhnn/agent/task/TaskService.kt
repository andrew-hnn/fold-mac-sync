package io.github.andrewhnn.agent.task

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.andrewhnn.agent.Actions
import io.github.andrewhnn.agent.Agy
import io.github.andrewhnn.agent.Gemma
import io.github.andrewhnn.agent.IPhoneService
import io.github.andrewhnn.agent.Profile
import io.github.andrewhnn.agent.R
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
import org.json.JSONObject

/**
 * Works on one task inside another app, while a notification shows it and can stop it. Either Gemma does it on the phone, or
 * Gemini does it through agy, and then the text of each screen goes to Google.
 */
class TaskService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var agy: Process? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            say("Stopped.")
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION, notification("Starting"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (job != null) return START_NOT_STICKY
        val goal = intent?.getStringExtra(GOAL).orEmpty()
        val small = intent?.getBooleanExtra(SMALL, false) ?: false
        val thinking = intent?.getIntExtra(THINKING, 0) ?: 0
        val npu = intent?.getBooleanExtra(NPU, false) ?: false
        val gemini = intent?.getStringExtra(GEMINI)
        job = scope.launch {
            val result = try { if (gemini != null) askGemini(goal, gemini) else work(goal, small, thinking, npu) } catch (e: Exception) { if (e.message == LOST) LOST else "Failed: ${e.message ?: e}" }
            say(result)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private suspend fun work(goal: String, small: Boolean, thinking: Int, npu: Boolean): String {
        val (label, packageName) = Actions.appIn(this, goal) ?: return "Name the app in your request, for example \"trên Grab\"."
        Phone.problem()?.let { return it }
        return Phone.use(this) { phone ->
            // Before the model: loading it makes Android close other apps, so it must not be for nothing.
            phone.read()
            say("Loading Gemma")
            val loaded = if (npu) Gemma.openNpu(this, small) else Gemma.open(this, file = if (small) Gemma.small(this) else Gemma.model(this))
            try {
                say("Loaded on ${loaded.backend} in ${loaded.loadMs} ms")
                open(phone, label, packageName)
                val about = Profile.with(this, goal)
                val plan = Plan.make(goal, about) { rules, situation -> Gemma.decide(loaded.engine, rules, situation) }
                say("Task: ${plan.kind}, at most ${plan.maxPrice()}, form ${plan.filled}")
                val think = { rules: String, situation: String -> Gemma.decide(loaded.engine, rules, situation, thinking) }
                // Without thinking, a small model loses its way when it has to plan. So code plans what it knows how to do.
                if (thinking == 0 && plan.kind != Plan.Kind.OTHER) Walk(plan, think, ::say).run(packageName, phone)
                else Task(about, packageName, phone, plan, think, ::say).run()
            } finally { loaded.engine.close() }
        }
    }

    /** agy gets the whole task and the phone tools. Google's terms don't allow using it as a bare model for our own loop. */
    private suspend fun askGemini(goal: String, model: String): String {
        val (label, packageName) = Actions.appIn(this, goal) ?: return "Name the app in your request, for example \"trên Grab\"."
        Phone.problem()?.let { return it }
        if (!Agy.signedIn(this)) return "Sign in to Gemini in Agent first."
        return Phone.use(this) { phone ->
            open(phone, label, packageName)
            val tools = PhoneTools(packageName, phone, goal, ::say)
            tools.look("")
            tools.ended?.let { return@use it }
            say("Asking Gemini")
            val prompt = "${PhoneTools.RULES}\n\nGoal: ${Profile.with(this, goal)}\n\nThe app is open."
            val args = arrayOf("-p", prompt, "--output-format", "json", "--mode", "default") +
                if (model.isEmpty()) emptyArray() else arrayOf("--model", model)
            val r = McpServer(tools).use { server ->
                Agy.withPhone(this, server.url, server.token) { Agy.run(this, 300, *args) { agy = it } }
            }
            val reply = runCatching { JSONObject(r.out) }.getOrNull()
            say("Gemini took ${r.ms} ms in all, exit ${r.code}. ${r.err.take(300)}")
            tools.ended ?: reply?.optString("response")?.ifBlank { null } ?: "Gemini gave no answer. ${reply?.optString("error").orEmpty()}"
        }
    }

    /** Opens the app where the user left it, so nothing of theirs is closed. Waits at most 20 s for its first screen. */
    private suspend fun open(phone: IPhoneService, label: String, app: String) {
        startActivity(packageManager.getLaunchIntentForPackage(app)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        say("Opened $label")
        repeat(10) {
            delay(2_000)
            check(phone.alive()) { LOST }
            val screen = runCatching { phone.read() }.getOrNull()
            if (screen?.app == app && screen.items.size >= 5) { delay(2_000); return }
        }
    }

    override fun onDestroy() {
        agy?.destroy()
        scope.cancel()
    }

    private fun say(line: String) {
        Log.i("AgentProbe", line)
        mutable.value = line
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(line))
    }

    private fun notification(text: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Tasks", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 2, Intent(this, TaskService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Agent is working")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .addAction(Notification.Action.Builder(null as Icon?, "Stop", stop).build())
            .build()
    }

    companion object {
        private const val STOP = "stop"
        private const val GOAL = "goal"
        private const val SMALL = "small"
        private const val NPU = "npu"
        private const val GEMINI = "gemini"
        private const val THINKING = "thinking"
        private const val CHANNEL = "tasks"
        private const val NOTIFICATION = 2

        private val mutable = MutableStateFlow("")
        /** The latest line about the running or last task. */
        val state: StateFlow<String> = mutable.asStateFlow()

        /** Gives the task to Gemini. An empty [model] is agy's own choice. */
        fun startGemini(ctx: Context, goal: String, model: String = "") = ContextCompat.startForegroundService(ctx,
            Intent(ctx, TaskService::class.java).putExtra(GOAL, goal).putExtra(GEMINI, model))

        /** [thinking] is how many tokens the model may think before each step. */
        fun start(ctx: Context, goal: String, small: Boolean = false, thinking: Int = 0, npu: Boolean = false) = ContextCompat.startForegroundService(ctx,
            Intent(ctx, TaskService::class.java).putExtra(GOAL, goal).putExtra(SMALL, small).putExtra(THINKING, thinking).putExtra(NPU, npu))
    }
}
