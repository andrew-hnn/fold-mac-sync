package io.github.andrewhnn.foldsync.screen

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Process

/**
 * A Context for framework calls made as shell (uid 2000) in the Shizuku UserService process, which
 * has no app context of its own. Same idea as scrcpy's FakeContext: the system context of an
 * ActivityThread, presenting itself as com.android.shell.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
object ShellContext {
    private const val PACKAGE = "com.android.shell"

    val context: Context by lazy {
        val at = Class.forName("android.app.ActivityThread")
        var thread = at.getMethod("currentActivityThread").invoke(null)
        if (thread == null) {
            val ctor = at.getDeclaredConstructor().apply { isAccessible = true }
            thread = ctor.newInstance()
            at.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
        }
        val system = at.getMethod("getSystemContext").invoke(thread) as Context
        object : ContextWrapper(system) {
            override fun getPackageName() = PACKAGE
            override fun getOpPackageName() = PACKAGE
            override fun getApplicationContext(): Context = this

            override fun getAttributionSource(): AttributionSource =
                if (Build.VERSION.SDK_INT >= 31) {
                    AttributionSource.Builder(Process.SHELL_UID).setPackageName(PACKAGE).build()
                } else {
                    super.getAttributionSource()
                }
        }
    }
}
