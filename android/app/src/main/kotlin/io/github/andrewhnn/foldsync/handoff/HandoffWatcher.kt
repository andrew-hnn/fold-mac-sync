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
 * Handoff (protocol v6), app side. While the Mac is subscribed, polls the top task every 0.5 s through the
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
    /** Rendered icons by "pkg@lastUpdateTime" (null = could not render). */
    private val iconCache = HashMap<String, Icon?>()

    private class Icon(val hash: String, val b64: String)

    private val homePkgs: Set<String> by lazy {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val pkgs = HandoffLogic.homePackages(
            pm.queryIntentActivities(home, PackageManager.MATCH_ALL).map { it.activityInfo.packageName to it.activityInfo.name },
        ).toMutableSet()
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
        // Only the icon's hash goes with `handoff` (small, sent at once); the Mac asks for the bytes if it lacks them.
        val icon = cur?.let { iconFor(it.pkg) }
        val msg = HandoffLogic.handoff(sink.deviceId, cur, cur?.let { labelFor(it.pkg) }, icon?.hash)
        val ok = sink.sendToMac(msg)
        Log.i(TAG, "handoff: open=${cur != null} link=${cur?.link != null} iconHash=${icon != null} sent=$ok")
    }

    /** The Mac lacks the icon for [pkg]: send it (`handoff_icon`). Any thread. */
    fun onIconRequest(pkg: String) {
        main.post {
            // A request for an app that is not open is still answered: the Mac may be catching up.
            val icon = iconFor(pkg)
            val ok = icon != null && sink.sendToMac(HandoffLogic.icon(sink.deviceId, pkg, icon.hash, icon.b64))
            Log.i(TAG, "handoff_icon: rendered=${icon != null} bytes=${icon?.b64?.length ?: 0} sent=$ok")
        }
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

    /** 128x128 PNG of the app icon (hash + base64), or null. Cached per pkg; an app update re-renders it. */
    private fun iconFor(pkg: String): Icon? {
        val version = try {
            pm.getPackageInfo(pkg, 0).lastUpdateTime
        } catch (e: PackageManager.NameNotFoundException) {
            return null
        }
        val key = "$pkg@$version"
        if (iconCache.containsKey(key)) return iconCache[key]
        val icon = try {
            val d = pm.getApplicationIcon(pkg)
            val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, ICON_PX, ICON_PX)
            d.draw(Canvas(bmp))
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            val png = out.toByteArray()
            Icon(HandoffLogic.iconHash(png), Base64.encodeToString(png, Base64.NO_WRAP))
        } catch (e: Exception) {
            Log.w(TAG, "icon render failed: ${e.javaClass.simpleName}")
            null
        }
        iconCache.keys.removeAll { it.startsWith("$pkg@") }
        iconCache[key] = icon
        return icon
    }
}
