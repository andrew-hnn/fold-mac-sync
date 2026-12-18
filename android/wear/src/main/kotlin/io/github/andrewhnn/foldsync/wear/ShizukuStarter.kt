package io.github.andrewhnn.foldsync.wear

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * Runs `am start-foreground-service` as the shell user through Shizuku. A shell start gives the service
 * while-in-use mic access (tested on the Watch8, Android 17); RecordService is exported only to DUMP holders.
 */
object ShizukuStarter {
    enum class State { NOT_RUNNING, NO_PERMISSION, READY }

    /** Shizuku's binder reaches an app process a moment after it starts, so a cold start from an alarm has to wait for it. */
    private fun awaitBinder(ms: Long) {
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return
        val latch = java.util.concurrent.CountDownLatch(1)
        val l = Shizuku.OnBinderReceivedListener { latch.countDown() }
        runCatching { Shizuku.addBinderReceivedListener(l) }
        latch.await(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        runCatching { Shizuku.removeBinderReceivedListener(l) }
    }

    /** Why Shizuku can or can't start a recording: its service isn't reachable, Recap isn't allowed in it, or ready. */
    fun state(waitMs: Long = 0): State {
        if (waitMs > 0) awaitBinder(waitMs)
        return when {
            !runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> State.NOT_RUNNING
            runCatching { Shizuku.checkSelfPermission() }.getOrDefault(-1) != PackageManager.PERMISSION_GRANTED -> State.NO_PERMISSION
            else -> State.READY
        }
    }

    fun available(): Boolean = runCatching { Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
        .getOrDefault(false)

    /** Call off the main thread: it waits up to 5 s for Shizuku's binder after a cold start. */
    fun startRecording(ctx: Context): Boolean {
        if (state(5_000) != State.READY) return false
        val cmd = arrayOf("am", "start-foreground-service", "-a", RecordService.ACTION_START,
            "--ez", RecordService.EXTRA_SCHEDULED, "true", "-n", "${ctx.packageName}/${RecordService::class.java.name}")
        return runCatching {
            // newProcess is private in Shizuku API 13 but still the supported shell-command path.
            val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
            m.isAccessible = true
            val p = m.invoke(null, cmd, null, null) as Process
            p.waitFor() == 0
        }.onFailure { Log.w("RecapShizuku", "shell start failed", it) }.getOrDefault(false)
    }
}
