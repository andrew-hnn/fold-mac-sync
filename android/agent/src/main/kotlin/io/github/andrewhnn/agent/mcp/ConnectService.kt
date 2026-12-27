package io.github.andrewhnn.agent.mcp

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
import io.github.andrewhnn.agent.MainActivity
import io.github.andrewhnn.agent.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Connects to one of the user's [Services], in the foreground, because Android freezes Agent while the user signs in in the browser. */
class ConnectService : Service() {
    /** Where connecting to the service [id] stands. [choices] are what the user can let Agent read, and [page] is the sign-in page to open. */
    data class State(val id: String = "", val working: Boolean = false, val choices: List<String> = emptyList(), val page: String? = null, val needsClient: Boolean = false, val error: String = "")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopped = true
            runCatching { socket?.close() }
            if (!busy) stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (busy) return START_NOT_STICKY
        busy = true
        val id = intent?.getStringExtra(ID).orEmpty()
        val chosen = intent?.getStringArrayListExtra(CHOSEN)
        stopped = false
        mutable.value = State(id, working = true)
        thread(name = "connect") {
            val end = try {
                if (chosen != null) signIn(id, chosen)
                try {
                    if (Services.learn(this, id)) State(id) else State(id, error = "Connected, but this service offers nothing that only looks things up.")
                } catch (e: SignInNeeded) {
                    // Straight after a sign-in, a second one wouldn't help.
                    if (chosen != null) throw java.io.IOException("The service didn't accept the sign-in.")
                    ask(id, e)
                }
            } catch (e: Exception) { State(id, needsClient = e is NoClient || chosen != null && Services.get(this, id)?.typed == true, error = if (stopped) "Stopped." else e.message ?: e.toString()) }
            mutable.value = end
            busy = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private class NoClient(why: String?) : java.io.IOException(why)

    /** The user first sees what Agent will be able to read. */
    private fun ask(id: String, refused: SignInNeeded): State {
        val door = OAuth.door(service(id).url, refused.metadata)
        doors[id] = door
        return State(id, choices = Scopes.reading(door.scopes).ifEmpty { listOf(EVERYTHING) })
    }

    private fun signIn(id: String, chosen: List<String>) {
        val service = service(id)
        val door = doors[id] ?: OAuth.door(service.url, null)
        val scope = Scopes.ask(door.scopes, chosen - EVERYTHING)
        // An ID is only for the sign-in server that gave it, except for Agent's own address.
        val known = service.client.takeIf { service.issuer == door.issuer }.orEmpty()
        val typed = known.takeIf { service.typed }.orEmpty()
        val registered = known.takeIf { !service.typed && it != OAuth.ME && service.scope == scope }.orEmpty()
        val client = OAuth.client(door, typed, registered, scope)
        Services.change(this, id) { it.copy(client = client.orEmpty(), typed = typed.isNotEmpty(), issuer = door.issuer, token = door.token, resource = door.resource, scope = scope) }
        if (client == null) throw NoClient(if (door.documents) "Agent's own ID page isn't online or couldn't be reached. Try again, or enter a client ID from this service."
            else "This service only knows apps that were set up by hand. Enter the client ID that it gave you for Agent.")
        OAuth.listen().use { listening ->
            socket = listening
            check(!stopped)
            val attempt = OAuth.Try(door, client, scope)
            mutable.value = State(id, working = true, page = attempt.page)
            Services.keep(this, id, attempt.finish(listening, System.currentTimeMillis() + 10 * 60_000))
            mutable.value = State(id, working = true)
        }
    }

    private fun service(id: String) = checkNotNull(Services.get(this, id)) { "The service was removed." }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Working", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 6, Intent(this, MainActivity::class.java).putExtra(MainActivity.PAGE, MainActivity.SERVICES), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 7, Intent(this, ConnectService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher_foreground).setContentTitle("Connecting to a service").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null as Icon?, "Stop", stop).build()).build()
    }

    companion object {
        /** Stands for a service that doesn't say what can be allowed one by one. */
        const val EVERYTHING = "*"
        private const val STOP = "stop"
        private const val ID = "id"
        private const val CHOSEN = "chosen"
        private const val CHANNEL = "working"
        private const val NOTIFICATION = 6

        private val mutable = MutableStateFlow(State())
        val state: StateFlow<State> = mutable.asStateFlow()
        private val doors = java.util.concurrent.ConcurrentHashMap<String, Door>()
        @Volatile private var busy = false
        @Volatile private var socket: ServerSocket? = null
        @Volatile private var stopped = false

        /** Connects to the service, and signs in for what is [chosen]. Null finds out first what there is to choose. */
        fun start(ctx: Context, id: String, chosen: List<String>? = null) = ContextCompat.startForegroundService(ctx,
            Intent(ctx, ConnectService::class.java).putExtra(ID, id).apply { chosen?.let { putStringArrayListExtra(CHOSEN, ArrayList(it)) } })
        fun stop(ctx: Context) { ctx.startService(Intent(ctx, ConnectService::class.java).setAction(STOP)) }
        fun forget() { if (!busy) mutable.value = State() }
    }
}
