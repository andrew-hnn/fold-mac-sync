package io.github.andrewhnn.agent.task

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import io.github.andrewhnn.agent.IPhoneService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

/** The phone's screen and touch, through Shizuku. */
object Phone {
    /** The app that gives Agent the shell user. */
    const val SHIZUKU = "moe.shizuku.privileged.api"

    /** Whether Shizuku runs. A restart of the phone stops it. */
    fun running() = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** Null when ready, otherwise what the user has to do. */
    fun problem(): String? = when {
        !running() -> STOPPED
        Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> "Agent needs Shizuku's permission. Tap \"Allow screen control\" in Agent."
        else -> null
    }

    fun askPermission() { if (running()) Shizuku.requestPermission(1) }

    /** When Shizuku last stopped while Agent ran. */
    @Volatile private var fell = 0L
    init { runCatching { Shizuku.addBinderDeadListener { fell = SystemClock.elapsedRealtime() } } }

    /** Whether [said] is about a stop just now. A tool that hides Shizuku from an app starts it again soon after. */
    fun gone(said: String) = said == STOPPED && fell()
    private fun fell() = fell > 0 && SystemClock.elapsedRealtime() - fell < JUST_MS

    /** Waits at most [ms] until Shizuku can be used again after it stopped. */
    suspend fun back(ms: Long): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            // At first it can look alive although it is about to end.
            delay(700)
            if (runCatching { problem() }.getOrDefault(STOPPED) == null) return true
        }
        return false
    }

    private class Bound(val service: IPhoneService, val end: () -> Unit) { var users = 0 }
    private var bound: Bound? = null
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Runs [block] with the shell service. A task and a watch share one, because its end also ends the hidden displays. */
    suspend fun <T> use(ctx: Context, block: suspend (IPhoneService) -> T): T {
        val mine = lock.withLock {
            val alive = bound?.takeIf { it.service.asBinder().isBinderAlive } ?: bind(ctx.applicationContext).also { bound = it }
            alive.also { it.users++ }
        }
        try {
            return block(mine.service)
        } finally {
            // A little later, so that a watch can take over the display of a task that just ended.
            scope.launch {
                delay(LINGER_MS)
                lock.withLock {
                    if (--mine.users > 0) return@withLock
                    // One that died was replaced, and ending it now would end the new one, which has the same name.
                    if (bound !== mine) return@withLock
                    bound = null
                    mine.end()
                }
            }
        }
    }

    private suspend fun bind(ctx: Context): Bound {
        problem()?.let { error(if (gone(it)) LOST else it) }
        // A new version with every install, so Shizuku never keeps an older build's service.
        val version = (ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime / 1000).toInt()
        val args = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, PhoneUserService::class.java.name))
            .daemon(false).processNameSuffix("phone").version(version)
        var connection: ServiceConnection? = null
        val end = { connection?.let { c -> runCatching { Shizuku.unbindUserService(args, c, true) } }; Unit }
        try {
            val service = withContext(Dispatchers.Main) {
                withTimeoutOrNull(15_000) {
                    suspendCancellableCoroutine { cont ->
                        val c = object : ServiceConnection {
                            override fun onServiceConnected(name: ComponentName?, binder: IBinder) {
                                if (cont.isActive) cont.resume(IPhoneService.Stub.asInterface(binder))
                            }
                            override fun onServiceDisconnected(name: ComponentName?) {}
                        }
                        connection = c
                        Shizuku.bindUserService(args, c)
                    }
                }
            }
            // Shizuku can stop before it answers, and then nobody calls back.
            return Bound(service ?: error(if (running() && !fell()) "Shizuku didn't start Agent's helper. Try again." else LOST), end)
        } catch (e: Exception) { end(); throw e }
    }

    private const val LINGER_MS = 5_000L
    private const val JUST_MS = 30_000L
    private const val STOPPED = "Shizuku isn't running. Open Shizuku and start it."
}
