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
    fun available(): Boolean = runCatching { Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
        .getOrDefault(false)

    fun startRecording(ctx: Context): Boolean {
        if (!available()) return false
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
