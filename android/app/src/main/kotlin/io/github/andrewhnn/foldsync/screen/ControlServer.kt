package io.github.andrewhnn.foldsync.screen

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import io.github.andrewhnn.foldsync.BuildConfig
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import org.json.JSONObject
import java.lang.reflect.Method
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Universal Control (docs/protocol.md "Universal Control"), in the Shizuku UserService as shell: the
 * Mac's mouse and keyboard drive display 0. No video. Mouse input is injected as SOURCE_MOUSE events
 * (hover, primary button, scroll); the Mac's keyboard is a UHID hardware keyboard that exists only
 * while the pointer is on the Fold. Android draws no pointer for injected events, so a virtual UHID mouse
 * ([UhidMouse]) makes Android draw its default arrow, which shows over the lock screen too. It carries the
 * Mac's moves and button; Android owns the arrow's position, and the Fold sends the pointer back to the Mac
 * when it is pushed past the Mac-facing edge (POINTER_EXIT). Where /dev/uhid
 * isn't available, [cursor] tells the app where to draw one in its overlay (or to hide it).
 *
 * Frames come over the session's TCP link ([start]) or, when the Wi-Fi can't carry it, over BLE
 * ([startBle]): the app owns the GATT server and the BLE keys, so it decrypts the Mac's frames and hands
 * them to [frame], and encrypts what this sends.
 */
class ControlServer(
    val sid: String,
    sendKey: ByteArray,
    recvKey: ByteArray,
    private val cursor: (x: Float, y: Float, visible: Boolean) -> Unit,
    private val onEnded: (String) -> Unit,
) {
    companion object {
        private const val TAG = "FoldSyncControl"
        /** Start of [start]'s error when no address answered; the app then falls back to BLE. */
        const val UNREACHABLE = "could not reach the Mac"
        /** Pushing this far (Android dp) past the Mac-facing edge sends the pointer back, as entering needs. */
        private const val EXIT_PUSH_DP = 24f
    }

    private data class Disp(val w: Int, val h: Int, val dpi: Int)

    private val link = ScreenLink(sendKey, recvKey, ::onFrame, ::onLinkClosed)
    @Volatile private var running = false
    /** BLE mode: where frames to the Mac go (the app). Null on the TCP link. */
    @Volatile private var bleOut: ((Byte, ByteArray) -> Unit)? = null
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var disp = Disp(0, 0, 0)
    private var watchThread: Thread? = null

    // Pointer state: reader thread, and the closing thread at the end (under [lock]).
    private val lock = Any()
    private var onFold = false
    private var buttonDown = false
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f

    /** Creating/removing the keyboard runs `settings` commands; keep that off the reader thread, in order. */
    private val kbdExec = Executors.newSingleThreadExecutor { r -> Thread(r, "control-kbd").apply { isDaemon = true } }
    @Volatile private var keyboard: UhidKeyboard? = null
    /** Android's arrow (a virtual mouse) while the pointer is on the Fold; null until made, or if it can't be. */
    @Volatile private var arrow: UhidMouse? = null
    /** The app's overlay cursor is showing (no [arrow]). */
    private var overlayShown = false
    /** The part of a mouse count not sent yet. Under [lock]. */
    private var remX = 0f
    private var remY = 0f
    /** The Mac sends POINTER_MOVE: Android owns the arrow's position and the Fold decides when it goes back. */
    private var macMoves = false
    /** Where the Fold sits next to the Mac (POINTER_MOVE side: 0 left, 1 right, 2 above, 3 below), -1 unknown. */
    private var side = -1
    /** How far the pointer has been pushed past the Mac-facing edge (px). */
    private var exitPush = 0f
    /** POINTER_EXIT sent; moves are ignored until the Mac's POINTER_LEAVE. */
    private var exiting = false

    /** Pixels Android moves its arrow per mouse count: its density scaling ([FlatMouse] turns acceleration off). */
    private val pxPerCount get() = maxOf(1f, disp.dpi / 160f)

    /** Blocking connect; null on success, else why not. */
    fun start(addrs: List<String>, port: Int): String? {
        disp = readDisplay() ?: return "cannot read display 0"
        allowOverlay()
        if (!link.connect(addrs, port)) return "$UNREACHABLE on ${addrs.joinToString()}:$port"
        running = true
        sendHello()
        link.startReading()
        watchThread = Thread(::watchLoop, "control-watch").apply { isDaemon = true; start() }
        Log.i(TAG, "control session $sid over Wi-Fi: ${disp.w}x${disp.h} dpi ${disp.dpi}")
        return null
    }

    /** BLE mode: no socket; [out] carries frames to the Mac and [frame] brings the Mac's. */
    fun startBle(out: (Byte, ByteArray) -> Unit): String? {
        disp = readDisplay() ?: return "cannot read display 0"
        allowOverlay()
        bleOut = out
        running = true
        sendHello()
        watchThread = Thread(::watchLoop, "control-watch").apply { isDaemon = true; start() }
        Log.i(TAG, "control session $sid over Bluetooth: ${disp.w}x${disp.h} dpi ${disp.dpi}")
        return null
    }

    /** BLE mode: one frame from the Mac, decrypted by the app (binder thread, in order). */
    fun frame(type: Byte, payload: ByteArray) {
        if (bleOut != null) onFrame(type, payload)
    }

    fun stop(reason: String) {
        if (bleOut != null) onLinkClosed(reason) else link.close(reason)
    }

    private fun sendHello() =
        send(ScreenProto.HELLO, sizeJson(disp).put("sid", sid).put("mode", ScreenProto.MODE_CONTROL)
            .put("exit", ScreenProto.EXIT_FOLD).toString().toByteArray(Charsets.UTF_8))

    private fun send(type: Byte, payload: ByteArray) {
        val out = bleOut
        if (out != null) runCatching { out(type, payload) } else link.send(type, payload)
    }

    private fun onLinkClosed(reason: String) {
        if (!closed.compareAndSet(false, true)) return
        running = false
        watchThread?.interrupt()
        synchronized(lock) { if (onFold) leave() }
        kbdExec.shutdown()
        onEnded(reason)
    }

    // ---- frames from the Mac (reader thread) ----

    private fun onFrame(type: Byte, payload: ByteArray): Unit = synchronized(lock) {
        if (!running) return@synchronized
        when (type) {
            ScreenProto.POINTER -> ScreenProto.parsePointer(payload)?.let(::pointer)
            ScreenProto.POINTER_MOVE -> if (onFold) ScreenProto.parsePointerMove(payload)?.let(::pointerMove)
            ScreenProto.POINTER_LEAVE -> if (onFold) leave()
            ScreenProto.SCROLL -> if (onFold) ScreenProto.parseScroll(payload)?.let(::scroll)
            ScreenProto.KEY -> if (onFold) ScreenProto.parseKey(payload)?.let { k ->
                val now = SystemClock.uptimeMillis()
                val action = if (k.action == 0) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
                inject(KeyEvent(now, now, action, k.keycode, 0, k.meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
            }
            ScreenProto.HID_REPORT -> if (onFold) keyboard?.report(payload)
            else -> Unit
        }
    }

    /** The Mac's whole pointer state: its position on entry (and from older Macs, every move), and the button. */
    private fun pointer(p: ScreenProto.Pointer) {
        val d = disp
        val x = p.x.coerceIn(0f, 1f) * (d.w - 1)
        val y = p.y.coerceIn(0f, 1f) * (d.h - 1)
        val entering = !onFold
        if (entering) enter()
        val primary = (p.buttons and ScreenProto.BUTTON_PRIMARY) != 0
        val m = arrow
        if (m != null) {
            // An older Mac moves the pointer with POINTER only: follow its moves. A newer one sends POINTER_MOVE.
            if (!macMoves && !entering) moveArrow(m, x - lastX, y - lastY)
            lastX = x
            lastY = y
            setButton(m, primary)
            return
        }
        // No virtual mouse (yet): the newer Mac's moves come as POINTER_MOVE, so keep only its entry position.
        if (!macMoves || entering) {
            lastX = x
            lastY = y
        }
        inject(lastX, lastY, primary)
    }

    /** A newer Mac's mouse move (Fold pixels): Android's arrow moves by it, and the Fold watches for the way back. */
    private fun pointerMove(mv: ScreenProto.PointerMove) {
        macMoves = true
        side = mv.side
        if (exiting) return
        val primary = (mv.buttons and ScreenProto.BUTTON_PRIMARY) != 0
        val m = arrow
        if (m != null) {
            moveArrow(m, mv.dx, mv.dy)
            setButton(m, primary)
            checkExit(mv.dx, mv.dy, primary) { UhidMouse.cursorPosition(0)?.let { it.x to it.y } }
        } else {
            val d = disp
            lastX = (lastX + mv.dx).coerceIn(0f, (d.w - 1).toFloat())
            lastY = (lastY + mv.dy).coerceIn(0f, (d.h - 1).toFloat())
            inject(lastX, lastY, primary)
            checkExit(mv.dx, mv.dy, primary) { lastX to lastY }
        }
    }

    /** Moves Android's arrow by ([dx], [dy]) pixels' worth of mouse counts. Android owns where it ends up. */
    private fun moveArrow(m: UhidMouse, dx: Float, dy: Float) {
        val g = pxPerCount
        val fx = dx / g + remX
        val fy = dy / g + remY
        val ix = fx.toInt()
        val iy = fy.toInt()
        remX = fx - ix
        remY = fy - iy
        m.move(ix, iy)
    }

    private fun setButton(m: UhidMouse, primary: Boolean) {
        if (primary == buttonDown) return
        buttonDown = primary
        m.buttons(if (primary) UhidMouse.BUTTON_PRIMARY else 0)
    }

    /**
     * Sends POINTER_EXIT once the pointer, already at the Fold's edge that faces the Mac, has been pushed
     * [EXIT_PUSH_DP] further with no button held. [position] is where the pointer is (display 0 pixels).
     */
    private inline fun checkExit(dx: Float, dy: Float, primary: Boolean, position: () -> Pair<Float, Float>?) {
        val toward = when (side) {
            0 -> dx // the Fold is left of the Mac: its right edge faces it
            1 -> -dx
            2 -> dy // above: its bottom edge
            3 -> -dy
            else -> 0f
        }
        if (toward <= 0f || primary) {
            exitPush = 0f
            return
        }
        val (px, py) = position() ?: return
        val d = disp
        val atEdge = when (side) {
            0 -> px >= d.w - 1.5f
            1 -> px <= 0.5f
            2 -> py >= d.h - 1.5f
            else -> py <= 0.5f
        }
        if (!atEdge) {
            exitPush = 0f
            return
        }
        exitPush += toward
        if (exitPush < EXIT_PUSH_DP * pxPerCount) return
        val f = if (side < 2) py / maxOf(1, d.h - 1) else px / maxOf(1, d.w - 1)
        exiting = true
        Log.i(TAG, "pointer pushed back to the Mac at ${"%.2f".format(f)}")
        send(ScreenProto.POINTER_EXIT, ScreenProto.pointerExit(f.coerceIn(0f, 1f)))
    }

    /** No virtual mouse: injected mouse events at ([x], [y]) and the app's overlay cursor. */
    private fun inject(x: Float, y: Float, primary: Boolean) {
        val now = SystemClock.uptimeMillis()
        when {
            primary && !buttonDown -> {
                buttonDown = true
                downTime = now
                mouse(MotionEvent.ACTION_DOWN, x, y, MotionEvent.BUTTON_PRIMARY, now)
                mouse(MotionEvent.ACTION_BUTTON_PRESS, x, y, MotionEvent.BUTTON_PRIMARY, now, actionButton = MotionEvent.BUTTON_PRIMARY)
            }
            !primary && buttonDown -> release(x, y, now)
            buttonDown -> mouse(MotionEvent.ACTION_MOVE, x, y, MotionEvent.BUTTON_PRIMARY, now)
            else -> mouse(MotionEvent.ACTION_HOVER_MOVE, x, y, 0, now, down = now)
        }
        cursor(x, y, true)
        overlayShown = true
    }

    private fun release(x: Float, y: Float, now: Long) {
        buttonDown = false
        mouse(MotionEvent.ACTION_BUTTON_RELEASE, x, y, 0, now, actionButton = MotionEvent.BUTTON_PRIMARY)
        mouse(MotionEvent.ACTION_UP, x, y, 0, now)
        mouse(MotionEvent.ACTION_HOVER_MOVE, x, y, 0, now, down = now)
    }

    private fun enter() {
        onFold = true
        exiting = false
        exitPush = 0f
        remX = 0f
        remY = 0f
        Log.i(TAG, "pointer entered")
        wake()
        kbdExec.execute {
            if (!running) return@execute
            if (keyboard == null) keyboard = UhidKeyboard.open()?.also { HideSoftKeyboard.acquire() }
            if (arrow == null) {
                FlatMouse.acquire()
                val m = UhidMouse.open() ?: return@execute FlatMouse.release()
                place(m)
                synchronized(lock) {
                    if (!running || !onFold) { m.close(); FlatMouse.release(); return@execute }
                    // A press injected before the mouse existed ends here; the mouse takes the button from now on.
                    if (buttonDown) release(lastX, lastY, SystemClock.uptimeMillis())
                    arrow = m
                    remX = 0f
                    remY = 0f
                    if (overlayShown) {
                        cursor(lastX, lastY, false)
                        overlayShown = false
                    }
                }
            }
        }
    }

    /**
     * Puts the new arrow where the pointer came in, once (kbdExec, before it takes moves): into the top left
     * corner, across to the entry point, then one fix from where Android actually put it.
     */
    private fun place(m: UhidMouse) {
        val g = pxPerCount
        m.move(-UhidMouse.MAX_STEP, -UhidMouse.MAX_STEP)
        Thread.sleep(20)
        val (tx, ty) = synchronized(lock) { lastX to lastY }
        m.move((tx / g).roundToInt(), (ty / g).roundToInt())
        Thread.sleep(30)
        val pos = UhidMouse.cursorPosition(0) ?: return
        val (fx, fy) = synchronized(lock) { lastX to lastY }
        m.move(((fx - pos.x) / g).roundToInt(), ((fy - pos.y) / g).roundToInt())
    }

    private fun leave() {
        val now = SystemClock.uptimeMillis()
        val held = arrow
        if (held != null) {
            if (buttonDown) held.buttons(0)
            buttonDown = false
        } else if (buttonDown) {
            release(lastX, lastY, now)
        }
        mouse(MotionEvent.ACTION_HOVER_EXIT, lastX, lastY, 0, now, down = now)
        onFold = false
        exiting = false
        cursor(lastX, lastY, false)
        overlayShown = false
        arrow = null
        Log.i(TAG, "pointer left")
        val close = Runnable {
            held?.let { it.close(); FlatMouse.release() }
            keyboard?.let { it.close(); HideSoftKeyboard.release() }
            keyboard = null
        }
        // Runs even after shutdown() started (onLinkClosed calls leave() first).
        if (!kbdExec.isShutdown) kbdExec.execute(close) else close.run()
    }

    private fun scroll(s: ScreenProto.Scroll) {
        val now = SystemClock.uptimeMillis()
        val at = if (arrow != null) UhidMouse.cursorPosition(0) else null
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = at?.x ?: lastX
            y = at?.y ?: lastY
            setAxisValue(MotionEvent.AXIS_HSCROLL, s.dx)
            setAxisValue(MotionEvent.AXIS_VSCROLL, s.dy)
        })
        val ev = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, props, coords, 0,
            if (buttonDown) MotionEvent.BUTTON_PRIMARY else 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        inject(ev)
        ev.recycle()
    }

    /** One mouse event at ([x], [y]) on display 0, as scrcpy injects them. */
    private fun mouse(action: Int, x: Float, y: Float, buttonState: Int, now: Long, actionButton: Int = 0, down: Long = downTime) {
        // With the virtual mouse, Android sends hover events for the arrow itself; a second stream would jitter.
        if (arrow != null && (action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_HOVER_EXIT)) return
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x; this.y = y
            pressure = if (buttonState != 0) 1f else 0f
            size = 1f
        })
        val ev = MotionEvent.obtain(down, now, action, 1, props, coords, 0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        if (actionButton != 0) runCatching { setActionButton?.invoke(ev, actionButton) }
        inject(ev)
        ev.recycle()
    }

    private fun wake() {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            inject(KeyEvent(now, now, action, KeyEvent.KEYCODE_WAKEUP, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
        }
    }

    // ---- display 0 ----


    private fun sizeJson(d: Disp) = JSONObject().put("w", d.w).put("h", d.h).put("dpi", d.dpi)

    private fun watchLoop() {
        try {
            while (running) {
                Thread.sleep(400)
                val d = readDisplay() ?: continue
                if (d != disp) {
                    Log.i(TAG, "display 0 changed ${disp.w}x${disp.h} -> ${d.w}x${d.h}")
                    disp = d
                    send(ScreenProto.SIZE, sizeJson(d).toString().toByteArray(Charsets.UTF_8))
                }
            }
        } catch (_: InterruptedException) {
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
                c.getDeclaredField("logicalDensityDpi").getInt(info),
            )
        }
    } catch (t: Throwable) {
        Log.w(TAG, "getDisplayInfo failed", t)
        null
    }

    /** The app draws the pointer in an overlay; shell may grant that without a prompt. */
    private fun allowOverlay() {
        try {
            val p = ProcessBuilder("appops", "set", BuildConfig.APPLICATION_ID, "SYSTEM_ALERT_WINDOW", "allow")
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(5, TimeUnit.SECONDS) || p.exitValue() != 0) Log.w(TAG, "appops SYSTEM_ALERT_WINDOW: $out")
        } catch (t: Throwable) {
            Log.w(TAG, "appops SYSTEM_ALERT_WINDOW: ${t.message}")
        }
    }

    // ---- injection (as MirrorServer) ----

    private val injector: Pair<Any, Method>? by lazy {
        runCatching {
            val c = Class.forName("android.hardware.input.InputManagerGlobal")
            c.getMethod("getInstance").invoke(null)!! to c.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }.recoverCatching {
            val c = android.hardware.input.InputManager::class.java
            c.getMethod("getInstance").invoke(null)!! to c.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }.onFailure { Log.e(TAG, "no injectInputEvent", it) }.getOrNull()
    }

    private val setActionButton: Method? by lazy {
        runCatching { MotionEvent::class.java.getMethod("setActionButton", Int::class.javaPrimitiveType) }
            .onFailure { Log.w(TAG, "no MotionEvent.setActionButton") }.getOrNull()
    }

    private fun inject(ev: InputEvent) {
        val (target, m) = injector ?: return
        try {
            m.invoke(target, ev, 0)
        } catch (t: Throwable) {
            Log.w(TAG, "inject failed", t)
        }
    }
}
