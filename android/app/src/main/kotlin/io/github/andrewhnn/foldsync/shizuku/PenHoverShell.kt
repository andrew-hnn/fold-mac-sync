package io.github.andrewhnn.foldsync.shizuku

import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * S Pen hover for the hover highlight, shell side (in [ClipUserService], uid 2000). Android sends stylus
 * hover only to the window under the pen, and an app's accessibility service can only take stylus events
 * away from apps, not watch them (watching needs a system permission). Shell is in the `input` group, so
 * this reads the pen digitizer's evdev node directly (found with `getevent -p`, PenLogic), maps its raw
 * axes to display 0 and reports hover positions to the app. Positions only, at most ~60 per second; logs
 * counts and the device name, never positions.
 */
class PenHoverShell {

    companion object {
        private const val TAG = "FoldSyncPen"
        private const val MIN_INTERVAL_MS = 16L
        private const val DISPLAY_REFRESH_MS = 500L
    }

    private class Disp(val w: Int, val h: Int, val rotation: Int)

    private val lock = Any()
    private var thread: Thread? = null
    private var input: InputStream? = null
    @Volatile private var callback: IPenCallback? = null
    private val death = IBinder.DeathRecipient { stop() }

    /** "ok <device>", "already running" or "error <reason>". */
    fun start(cb: IPenCallback): String = synchronized(lock) {
        callback?.let { runCatching { it.asBinder().unlinkToDeath(death, 0) } }
        callback = cb
        runCatching { cb.asBinder().linkToDeath(death, 0) }
        if (thread?.isAlive == true) return "already running"
        val listing = try {
            val p = ProcessBuilder("getevent", "-p").redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor(5, TimeUnit.SECONDS)
            text
        } catch (t: Throwable) {
            return "error getevent: ${t.javaClass.simpleName}"
        }
        val pen = PenLogic.pickPen(PenLogic.parseDevices(listing)) ?: return "error no pen digitizer"
        val (xCode, yCode) = pen.axes ?: return "error no pen axes"
        val stream = try {
            FileInputStream(pen.path)
        } catch (t: Throwable) {
            return "error open ${pen.path}: ${t.javaClass.simpleName}"
        }
        input = stream
        val xr = pen.abs.getValue(xCode)
        val yr = pen.abs.getValue(yCode)
        Log.i(TAG, "pen \"${pen.name}\" at ${pen.path}, x ${xr.min}..${xr.max}, y ${yr.min}..${yr.max}")
        thread = Thread({ readLoop(stream, xCode, yCode, xr, yr) }, "pen-hover").apply { isDaemon = true; start() }
        "ok ${pen.name}"
    }

    fun stop() {
        val (t, s) = synchronized(lock) {
            callback?.let { runCatching { it.asBinder().unlinkToDeath(death, 0) } }
            callback = null
            val r = thread to input
            thread = null
            input = null
            r
        }
        runCatching { s?.close() }
        t?.interrupt()
    }

    private fun readLoop(stream: InputStream, xCode: Int, yCode: Int, xr: PenLogic.Range, yr: PenLogic.Range) {
        // struct input_event: timeval (2 longs), u16 type, u16 code, s32 value.
        val size = if (android.os.Process.is64Bit()) 24 else 16
        val buf = ByteArray(size * 64)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        val tracker = PenLogic.Tracker(xCode, yCode)
        var disp: Disp? = null
        var dispAt = 0L
        var sentAt = 0L
        var shown = false
        var frames = 0
        try {
            while (!Thread.currentThread().isInterrupted) {
                var n = 0
                val read = stream.read(buf, 0, buf.size)
                if (read <= 0) break
                while (n + size <= read) {
                    val type = bb.getShort(n + size - 8).toInt() and 0xFFFF
                    val code = bb.getShort(n + size - 6).toInt() and 0xFFFF
                    val value = bb.getInt(n + size - 4)
                    n += size
                    val f = tracker.feed(type, code, value) ?: continue
                    val cb = callback ?: return
                    val now = SystemClock.uptimeMillis()
                    if (!f.hovering) {
                        if (shown) { shown = false; runCatching { cb.onPen(0f, 0f, false) } }
                        continue
                    }
                    if (shown && now - sentAt < MIN_INTERVAL_MS) continue
                    if (disp == null || now - dispAt > DISPLAY_REFRESH_MS) {
                        disp = readDisplay() ?: disp
                        dispAt = now
                    }
                    val d = disp ?: continue
                    val (x, y) = PenLogic.toDisplay(f.rawX, f.rawY, xr, yr, d.rotation, d.w, d.h)
                    shown = true
                    sentAt = now
                    frames++
                    runCatching { cb.onPen(x, y, true) }
                }
            }
        } catch (t: Throwable) {
            if (callback != null) Log.w(TAG, "pen read ended: ${t.javaClass.simpleName}")
        } finally {
            if (shown) callback?.let { cb -> runCatching { cb.onPen(0f, 0f, false) } }
            Log.i(TAG, "pen hover stopped after $frames reports")
        }
    }

    private fun readDisplay(): Disp? = try {
        val dmg = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val g = dmg.getMethod("getInstance").invoke(null)
        val info = dmg.getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(g, 0)
        if (info == null) null else {
            val c = info.javaClass
            Disp(
                c.getDeclaredField("logicalWidth").getInt(info),
                c.getDeclaredField("logicalHeight").getInt(info),
                c.getDeclaredField("rotation").getInt(info),
            )
        }
    } catch (t: Throwable) {
        null
    }
}
