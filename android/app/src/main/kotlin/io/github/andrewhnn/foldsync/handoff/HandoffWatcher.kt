package io.github.andrewhnn.foldsync.handoff

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import android.util.Log
import io.github.andrewhnn.foldsync.handoff.HandoffLogic.Current
import io.github.andrewhnn.foldsync.handoff.HandoffLogic.Observation
import io.github.andrewhnn.foldsync.notif.NotifBridge
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import java.io.ByteArrayOutputStream

/**
 * Handoff (protocol v6), app side. While the Mac is subscribed, polls the top task every 2 s through the
 * Shizuku UserService (screen on and unlocked only) and sends `handoff` on every change, plus a heartbeat
 * every 30 s while an app stays open. Home screen, FoldSync itself, lock and screen off send "nothing open".
 * On `handoff_open` it runs the deep read and answers `handoff_target`.
 *
 * Main thread, except the binder calls (ShizukuClipboard's io thread). Logs never contain links or titles.
 */
class HandoffWatcher(
    context: Context,
    private val shizuku: ShizukuClipboard,
    private val sink: NotifBridge.Sink,
) {
    companion object {
        private const val TAG = "FoldSyncHandoff"
        private const val ICON_PX = 128
        private const val HOLD = "handoff"
    }

    private val app = context.applicationContext
    private val pm = app.packageManager
    private val power = app.getSystemService(PowerManager::class.java)
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val sender = HandoffLogic.Sender()

    private var linkUp = false
    private var pollInFlight = false
    private var current: Current? = null
    /** Failed top-task reads in a row (see [HandoffLogic.UNKNOWN_GRACE]). */
    private var unknownStreak = 0
    private var iconsGeneration = -1
    private val iconsSent = HashSet<String>()
    private val iconCache = HashMap<String, String>()

    private val homePkgs: Set<String> by lazy {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val pkgs = pm.queryIntentActivities(home, PackageManager.MATCH_ALL).map { it.activityInfo.packageName }.toMutableSet()
        // Samsung's recents screen is its own task in the launcher package; keep it explicit.
        pkgs += "com.sec.android.app.launcher"
        pkgs
    }

    private val browserPkgs: Set<String> by lazy {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        pm.queryIntentActivities(view, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
            .toSet()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!linkUp) return
            poll()
            main.postDelayed(this, HandoffLogic.POLL_MS)
        }
    }

    /** Link to the Mac up/down (subscription). Any thread. */
    fun onLink(up: Boolean) {
        main.post {
            if (up == linkUp) return@post
            linkUp = up
            main.removeCallbacks(tick)
            sender.reset()
            current = null
            unknownStreak = 0
            if (up) {
                shizuku.setHold(true, HOLD)
                main.post(tick)
            } else {
                shizuku.setHold(false, HOLD)
            }
        }
    }

    /** New Mac subscription: re-send the current state (and icons) on the next poll. Any thread. */
    fun onSubscribed() {
        main.post {
            sender.reset()
            if (linkUp) {
                main.removeCallbacks(tick)
                main.post(tick)
            }
        }
    }

    fun shutdown() {
        main.post {
            linkUp = false
            main.removeCallbacks(tick)
            shizuku.setHold(false, HOLD)
        }
    }

    private fun poll() {
        if (!power.isInteractive || keyguard.isKeyguardLocked) {
            observe(Observation.Locked)
            return
        }
        if (pollInFlight) return
        pollInFlight = true
        shizuku.withService { svc ->
            val obs = try {
                val b: Bundle? = svc?.handoffTopTask()
                val pkg = b?.getString("pkg")
                if (pkg == null) Observation.Unknown
                else Observation.Task(HandoffLogic.Top(pkg, b.getString("cls"), b.getString("data")))
            } catch (t: Throwable) {
                Log.w(TAG, "top task failed: ${t.javaClass.simpleName}")
                Observation.Unknown
            }
            main.post {
                pollInFlight = false
                if (linkUp) observe(obs)
            }
        }
    }

    private fun observe(obs: Observation) {
        unknownStreak = if (obs == Observation.Unknown) unknownStreak + 1 else 0
        current = HandoffLogic.next(current, obs, homePkgs, app.packageName, unknownStreak)
        val cur = current
        if (!sender.shouldSend(cur, System.currentTimeMillis())) return
        if (sink.subscriptionGeneration != iconsGeneration) {
            iconsGeneration = sink.subscriptionGeneration
            iconsSent.clear()
        }
        val icon = if (cur != null && iconsSent.add(cur.pkg)) iconFor(cur.pkg) else null
        val msg = HandoffLogic.handoff(sink.deviceId, cur, cur?.let { labelFor(it.pkg) }, icon)
        val ok = sink.sendToMac(msg)
        if (!ok && cur != null) iconsSent.remove(cur.pkg)
        Log.i(TAG, "handoff: open=${cur != null} link=${cur?.link != null} icon=${icon != null} sent=$ok")
    }

    /** The Mac's Dock icon was clicked for [pkg]: deep read, answer `handoff_target`. Any thread. */
    fun onOpen(pkg: String) {
        main.post {
            val cur = current
            val live = cur?.pkg == pkg
            val link = if (live) cur?.link else null
            val screen = live && (pkg in browserPkgs || pkg == HandoffLogic.MAPS_PKG)
            shizuku.withService { svc ->
                val b = try {
                    svc?.handoffRead(pkg, screen)
                } catch (t: Throwable) {
                    Log.w(TAG, "deep read failed: ${t.javaClass.simpleName}")
                    null
                }
                val target = HandoffLogic.Target(
                    pkg = pkg,
                    link = link,
                    url = b?.getString("url"),
                    place = b?.getString("place"),
                    mediaTitle = b?.getString("title"),
                    mediaArtist = b?.getString("artist"),
                    domains = b?.getStringArray("domains")?.toList().orEmpty(),
                    live = live,
                )
                val ok = sink.sendToMac(HandoffLogic.target(sink.deviceId, target))
                Log.i(
                    TAG,
                    "handoff_target: live=$live screen=$screen url=${target.url != null} place=${target.place != null} " +
                        "media=${target.mediaTitle != null} web=${target.domains.size} sent=$ok",
                )
            }
        }
    }

    private fun labelFor(pkg: String): String? = try {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    /** Base64 128x128 PNG of the app icon, or null. Cached per pkg. */
    private fun iconFor(pkg: String): String? {
        iconCache[pkg]?.let { return it.ifEmpty { null } }
        val encoded = try {
            val d = pm.getApplicationIcon(pkg)
            val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, ICON_PX, ICON_PX)
            d.draw(Canvas(bmp))
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.w(TAG, "icon render failed: ${e.javaClass.simpleName}")
            null
        }
        iconCache[pkg] = encoded.orEmpty()
        return encoded
    }
}
