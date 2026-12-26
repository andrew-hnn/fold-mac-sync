package io.github.andrewhnn.agent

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
import androidx.core.content.ContextCompat
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Work
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Runs agy jobs in the foreground, one at a time, with a notification that can stop them. Without it Android cuts the
 * network or freezes Agent when the screen goes off, or while the user is in the browser signing in.
 */
class AgyService : Service() {
    /** What the screen shows. [signInUrl] is set while agy waits for the code from Google's page. */
    data class State(
        val working: String? = null,
        val installed: Boolean = false,
        val signedIn: Boolean = false,
        val signInUrl: String? = null,
        val answer: String = "",
        val error: String? = null,
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopped = true
            process?.destroy()
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        val action = intent?.action
        val title = when (action) {
            SIGN_IN -> "Signing in to Gemini"
            ASK -> ASKING
            else -> "Getting agy ready"
        }
        startForeground(NOTIFICATION, notification(title), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (job != null) return START_NOT_STICKY
        stopped = false
        mutable.update { it.copy(working = title, error = null) }
        val prompt = intent?.getStringExtra(PROMPT).orEmpty()
        job = thread(name = "agy-job") {
            val failure = runCatching {
                if (!Agy.installed(this)) Agy.install(this)
                check(!stopped)
                when (action) {
                    SIGN_IN -> signIn()
                    ASK -> ask(prompt)
                }
            }.exceptionOrNull()
            process = null
            val signedIn = runCatching { Agy.signedIn(this) }.getOrDefault(false)
            mutable.update {
                it.copy(
                    working = null, signInUrl = null, installed = Agy.installed(this), signedIn = signedIn,
                    error = if (stopped) "Stopped." else failure?.let { e -> e.message ?: e.toString() },
                )
            }
            job = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Shows Google's page address, then waits for [submitCode]. The code and address are never logged. */
    private fun signIn() {
        if (Agy.signedIn(this)) return
        codeSent = false
        val login = Agy.start(this, "login", "--no-browser").also { process = it }
        val reader = thread {
            val text = StringBuilder()
            val buf = CharArray(1024)
            runCatching {
                val input = login.inputStream.reader()
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    text.append(buf, 0, n)
                    // Only a whole address: something must follow it.
                    SIGN_IN_URL.find(text)?.let { m -> mutable.update { it.copy(signInUrl = m.groupValues[1]) } }
                }
            }
        }
        if (!login.waitFor(10, TimeUnit.MINUTES)) {
            login.destroyForcibly()
            error("Sign-in took longer than 10 minutes. Try again.")
        }
        reader.join(2_000)
        check(Agy.signedIn(this)) {
            // agy stopped by itself after about 5 minutes without a code when tested.
            if (codeSent) "Google didn't accept the sign-in. Try again with a new code."
            else "Sign-in ended before a code was entered. It allows about 5 minutes. Try again."
        }
    }

    private fun ask(prompt: String) {
        mutable.update { it.copy(answer = "") }
        // "default" mode: agy skips any action that would need approval instead of taking it.
        val r = Agy.alone { Agy.run(this, 300, "-p", prompt, "--output-format", "json", "--mode", "default") { process = it } }
        val reply = runCatching { JSONObject(r.out) }.getOrNull()
        val answer = reply?.optString("response").orEmpty()
        check(answer.isNotBlank()) { reply?.optString("error")?.ifBlank { null } ?: "agy gave no answer (exit ${r.code})" }
        mutable.update { it.copy(answer = answer) }
        History.add(this, Work(prompt, outcome = Outcome.Answer(answer)))
    }

    private fun notification(title: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Working", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, AgyService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as Icon?, "Stop", stop).build())
            .build()
    }

    companion object {
        private const val INSTALL = "install"
        private const val SIGN_IN = "sign-in"
        private const val ASK = "ask"
        /** [State.working] while Gemini answers a question. */
        const val ASKING = "Asking Gemini"
        private const val STOP = "stop"
        private const val PROMPT = "prompt"
        private const val CHANNEL = "working"
        private const val NOTIFICATION = 1
        private val SIGN_IN_URL = Regex("""(https://accounts\.google\.com/\S+)\s""")

        private val mutable = MutableStateFlow(State())
        val state: StateFlow<State> = mutable.asStateFlow()

        @Volatile private var job: Thread? = null
        @Volatile private var process: Process? = null
        @Volatile private var stopped = false
        @Volatile private var codeSent = false

        fun install(ctx: Context) = send(ctx, INSTALL)
        fun signIn(ctx: Context) = send(ctx, SIGN_IN)
        fun ask(ctx: Context, prompt: String) = send(ctx, ASK, prompt)
        fun stop(ctx: Context) { ctx.startService(Intent(ctx, AgyService::class.java).setAction(STOP)) }

        /** Hands the code from Google's page to agy. */
        fun submitCode(code: String) {
            val p = process ?: return
            codeSent = true
            thread { runCatching { p.outputStream.apply { write((code.trim() + "\n").toByteArray()); flush() } } }
        }

        /** Reads what is installed and signed in, off the main thread. */
        fun refresh(ctx: Context) {
            val app = ctx.applicationContext
            thread {
                if (job != null) return@thread
                val installed = Agy.installed(app)
                val signedIn = runCatching { Agy.signedIn(app) }.getOrDefault(false)
                mutable.update { it.copy(installed = installed, signedIn = signedIn) }
            }
        }

        private fun send(ctx: Context, action: String, prompt: String? = null) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, AgyService::class.java).setAction(action).putExtra(PROMPT, prompt))
    }
}
