package io.github.andrewhnn.foldsync.shizuku

import android.os.IBinder
import android.util.Log

/**
 * Which app the user picked as "A single app" in the MediaProjection consent prompt. The system launches that
 * app's task with a launch cookie and stores the same cookie on the projection (MediaProjectionInfo); shell
 * (MANAGE_MEDIA_PROJECTION, REAL_GET_TASKS) reads both and matches them. The entire screen has no cookie.
 */
internal object ProjectedApp {
    private const val TAG = "FoldSyncAirPlay"
    private const val MAX_TASKS = 100

    /** The chosen app's uid, or -1. Never throws. */
    fun uid(): Int = try {
        val cookie = projectionCookie()
        if (cookie == null) {
            Log.i(TAG, "projected app: entire screen or no projection")
            -1
        } else {
            val uid = taskUidFor(cookie)
            Log.i(TAG, "projected app: uid $uid")
            uid
        }
    } catch (t: Throwable) {
        Log.w(TAG, "projected app: ${CallAudioProbe.describe(t)}")
        -1
    }

    private fun projectionCookie(): IBinder? {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "media_projection") as IBinder
        val manager = Class.forName("android.media.projection.IMediaProjectionManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val info = manager.javaClass.getMethod("getActiveProjectionInfo").invoke(manager) ?: return null
        val cookie = info.javaClass.getMethod("getLaunchCookie").invoke(info) ?: return null
        return cookie.javaClass.getField("binder").get(cookie) as IBinder?
    }

    private fun taskUidFor(cookie: IBinder): Int {
        val atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
        // getTasks(maxNum, filterOnlyVisibleRecents, keepIntentExtra, displayId): the parameter list differs by
        // release, so pick by name and fill by type.
        val getTasks = atm.javaClass.methods.filter { it.name == "getTasks" }.maxBy { it.parameterCount }
        val args: Array<Any?> = getTasks.parameterTypes.mapIndexed { i, type ->
            when (type) {
                Int::class.javaPrimitiveType -> if (i == 0) MAX_TASKS else -1 // INVALID_DISPLAY: every display
                Boolean::class.javaPrimitiveType -> false
                else -> null
            } as Any?
        }.toTypedArray()
        @Suppress("UNCHECKED_CAST")
        val tasks = getTasks.invoke(atm, *args) as List<Any>
        val taskInfo = Class.forName("android.app.TaskInfo")
        val cookies = taskInfo.getField("launchCookies")
        val effectiveUid = taskInfo.getField("effectiveUid")
        val match = tasks.firstOrNull { (cookies.get(it) as? List<*>)?.contains(cookie) == true } ?: return -1
        return effectiveUid.getInt(match)
    }
}
