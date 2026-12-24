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
import io.github.andrewhnn.agent.Gemma
import io.github.andrewhnn.agent.IPhoneService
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

/** Works on one task inside another app, with Gemma on the phone, while a notification shows it and can stop it. */
class TaskService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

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
        job = scope.launch {
            val result = try { work(goal, small, thinking, npu) } catch (e: Exception) { "Failed: ${e.message ?: e}" }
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
            Screen.of(Node.parse(JSONObject(phone.screen())))
            say("Loading Gemma")
            val loaded = if (npu) Gemma.openNpu(this, small) else Gemma.open(this, file = if (small) Gemma.small(this) else Gemma.model(this))
            try {
                say("Loaded on ${loaded.backend} in ${loaded.loadMs} ms")
                // The app opens where the user left it, so nothing of theirs is closed.
                startActivity(packageManager.getLaunchIntentForPackage(packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                say("Opened $label")
                waitFor(phone, packageName)
                Task(goal, packageName, phone, { rules, situation -> Gemma.decide(loaded.engine, rules, situation, thinking) }, ::say).run()
            } finally { loaded.engine.close() }
        }
    }

    /** Until the app is in front and has filled its first screen, for at most 20 s. */
    private suspend fun waitFor(phone: IPhoneService, app: String) {
        repeat(10) {
            delay(2_000)
            val screen = runCatching { Screen.of(Node.parse(JSONObject(phone.screen()))) }.getOrNull()
            if (screen?.app == app && screen.items.size >= 5) { delay(2_000); return }
        }
    }

    override fun onDestroy() { scope.cancel() }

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
        private const val THINKING = "thinking"
        private const val CHANNEL = "tasks"
        private const val NOTIFICATION = 2

        private val mutable = MutableStateFlow("")
        /** The latest line about the running or last task. */
        val state: StateFlow<String> = mutable.asStateFlow()

        /** [thinking] is how many tokens the model may think before each step. */
        fun start(ctx: Context, goal: String, small: Boolean = false, thinking: Int = 0, npu: Boolean = false) = ContextCompat.startForegroundService(ctx,
            Intent(ctx, TaskService::class.java).putExtra(GOAL, goal).putExtra(SMALL, small).putExtra(THINKING, thinking).putExtra(NPU, npu))
    }
}
