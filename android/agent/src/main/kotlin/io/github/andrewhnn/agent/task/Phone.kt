package io.github.andrewhnn.agent.task

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import io.github.andrewhnn.agent.IPhoneService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

/** The phone's screen and touch, through Shizuku. */
object Phone {
    /** Null when ready, otherwise what the user has to do. */
    fun problem(): String? = when {
        !runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> "Shizuku isn't running. Open Shizuku and start it."
        Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> "Agent needs Shizuku's permission. Tap \"Allow screen control\" in Agent."
        else -> null
    }

    fun askPermission() { if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) Shizuku.requestPermission(1) }

    /** Runs [block] with the shell service, and ends that service afterwards. */
    suspend fun <T> use(ctx: Context, block: suspend (IPhoneService) -> T): T {
        problem()?.let { error(it) }
        // A new version with every install, so Shizuku never keeps an older build's service.
        val version = (ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime / 1000).toInt()
        val args = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, PhoneUserService::class.java.name))
            .daemon(false).processNameSuffix("phone").version(version)
        var connection: ServiceConnection? = null
        try {
            val service = withContext(Dispatchers.Main) {
                withTimeout(15_000) {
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
            return block(service)
        } finally {
            connection?.let { c -> runCatching { Shizuku.unbindUserService(args, c, true) } }
        }
    }
}
