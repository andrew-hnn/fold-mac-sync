package io.github.andrewhnn.foldsync.screen

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import io.github.andrewhnn.foldsync.protocol.BitrateControl
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import org.json.JSONObject
import java.lang.reflect.Method

/**
 * Mirror mode, running in the Shizuku UserService process as shell (uid 2000), like scrcpy's
 * server: mirrors display 0 into a MediaCodec input surface through the hidden static
 * DisplayManager.createVirtualDisplay(name, w, h, displayIdToMirror, surface), streams H.264 to the
 * Mac, and injects the Mac's mouse and key events with InputManager(Global).injectInputEvent.
 * Shell holds CAPTURE_VIDEO_OUTPUT and INJECT_EVENTS, so there is no prompt.
 *
 * Restarts the encoder when display 0 changes size (fold/unfold, rotation).
 *
 * App mode ([app] set): instead of mirroring display 0, creates a new virtual display of its own
 * (like scrcpy --new-display), opens one app on it with [AppTarget.launch], streams that display
 * and injects input into it. Ending the session removes the display and the app's activities on it.
 */
class MirrorServer(
    private val sid: String,
    sendKey: ByteArray,
    recvKey: ByteArray,
    private val app: AppTarget? = null,
    private val onEnded: (String) -> Unit,
) {
    /** App mode: the new display's size and how to open the app on it (called with the display id). */
    class AppTarget(val w: Int, val h: Int, val dpi: Int, val launch: (Int) -> String?)

    companion object {
        private const val TAG = "FoldSyncMirror"
        private const val BIT_RATE = 12_000_000
        /** Where a session over Tailscale starts, as it may be relayed; it rises if the link allows. */
        private const val TAILNET_BIT_RATE = 3_000_000
        private const val MAX_FPS = 60
        private const val MAX_SIDE = 2560
        /** InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH */
        private const val WAIT_FOR_FINISH = 2
    }

    private val link = ScreenLink(sendKey, recvKey, ::onFrame, ::onLinkClosed)
    @Volatile private var running = false
    @Volatile private var sizeChanged = false
    @Volatile private var codec: MediaCodec? = null
    private var encodeThread: Thread? = null
    /** Encode thread only, once set in [start]. */
    private var bitrate = BitrateControl(BIT_RATE, max = BIT_RATE)
    private var blockedMs = 0L
    private var blockedSince = 0L
    private var watchThread: Thread? = null

    /** Logical size of display 0 in pixels (rotation applied), and density. */
    private data class Disp(val w: Int, val h: Int, val dpi: Int)

    @Volatile private var disp = Disp(0, 0, 0)

    // ---- touch state (pointer 0 only: the Mac has one mouse) ----
    private var downTime = 0L
    private var touchDown = false

    /** App mode: id of our own display once created (input goes there), else 0 = display 0. */
    @Volatile private var targetDisplay = 0
    private var launched = false

    /** The Mac's keyboard as a hardware keyboard on the Fold, for this session (null if UHID is refused). */
    @Volatile private var keyboard: UhidKeyboard? = null
    /** Pastes text no key can type (Vietnamese). */
    private val paster = TextPaster(::pasteKey)

    /** Blocking connect; returns null on success or an error message. */
    fun start(addrs: List<String>, port: Int): String? {
        disp = if (app != null) Disp(app.w, app.h, app.dpi) else readDisplay() ?: return "cannot read display 0"
        if (!link.connect(addrs, port)) return "could not reach the Mac on ${addrs.joinToString()}:$port"
        if (link.peerAddress?.let(BitrateControl::isTailnet) == true) {
            bitrate = BitrateControl(TAILNET_BIT_RATE, max = BIT_RATE)
        }
        Log.i(TAG, "starting at ${bitrate.rate / 1000} kbps, send queue ${if (link.queuedBytes() != null) "readable" else "not readable"}")
        running = true
        keyboard = UhidKeyboard.open()
        if (keyboard != null) HideSoftKeyboard.acquire()
        val hello = JSONObject().put("sid", sid).put("mode", if (app != null) ScreenProto.MODE_APP else ScreenProto.MODE_MIRROR)
            .put("w", disp.w).put("h", disp.h).put("dpi", disp.dpi)
        if (keyboard != null) hello.put("kbd", ScreenProto.KBD_HID)
        link.send(ScreenProto.HELLO, hello.toString().toByteArray(Charsets.UTF_8))
        link.startReading()
        wake()
        encodeThread = Thread(::encodeLoop, "mirror-encode").apply { start() }
        if (app == null) watchThread = Thread(::watchLoop, "mirror-watch").apply { isDaemon = true; start() }
        return null
    }

    fun stop(reason: String) {
        link.close(reason)
    }

    private fun onLinkClosed(reason: String) {
        running = false
        keyboard?.let { it.close(); HideSoftKeyboard.release() }
        keyboard = null
        runCatching { paster.restoreNow() }
        codec?.let { runCatching { it.signalEndOfInputStream() } }
        watchThread?.interrupt()
        onEnded(reason)
    }

    // ---- video ----

    private fun encodeLoop() {
        // The hidden createVirtualDisplay may want a Looper on the calling thread (scrcpy calls it from main).
        if (android.os.Looper.myLooper() == null) android.os.Looper.prepare()
        try {
            while (running) {
                sizeChanged = false
                val d = if (app != null) disp else readDisplay() ?: disp
                disp = d
                encodeOnce(d)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "encoder failed", t)
            link.close("encoder failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** Encodes until the display size changes or the session ends. */
    private fun encodeOnce(d: Disp) {
        // Fit within MAX_SIDE, keep aspect, multiples of 8 (some encoders need it).
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(d.w, d.h))
        val w = ((d.w * scale).toInt() / 8) * 8
        val h = ((d.h * scale).toInt() / 8) * 8
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate.rate)
            setInteger(MediaFormat.KEY_FRAME_RATE, MAX_FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            // Re-send the last frame after 100 ms of a static screen, so the Mac always has a fresh one.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setFloat("max-fps-to-encoder", MAX_FPS.toFloat())
            setInteger(MediaFormat.KEY_PRIORITY, 0) // realtime
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var surface: Surface? = null
        var vd: Any? = null
        try {
            c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = c.createInputSurface()
            vd = if (app != null) createOwnDisplay(app, w, h, surface) else createVirtualDisplay(w, h, surface)
            c.start()
            if (app != null && !launched) {
                launched = true
                val err = app.launch(targetDisplay)
                Log.i(TAG, "app display $targetDisplay: launch ${err ?: "ok"}")
                if (err != null) link.close("could not open the app: $err")
            }
            codec = c
            Log.i(TAG, "encoding ${d.w}x${d.h} -> ${w}x$h")
            val info = MediaCodec.BufferInfo()
            while (running && !sizeChanged) {
                val idx = c.dequeueOutputBuffer(info, 100_000)
                if (idx < 0) continue
                try {
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    if (info.size == 0) continue
                    val buf = c.getOutputBuffer(idx) ?: continue
                    buf.position(info.offset).limit(info.offset + info.size)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        val csd = ByteArray(info.size).also { buf.get(it) }
                        link.send(ScreenProto.VIDEO_CONFIG, ScreenProto.videoConfig(w, h, csd))
                    } else {
                        val payload = ByteArray(ScreenProto.FRAME_HEADER + info.size)
                        ScreenProto.frameHeader(payload, (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0, info.presentationTimeUs)
                        buf.get(payload, ScreenProto.FRAME_HEADER, info.size)
                        val t0 = SystemClock.elapsedRealtime()
                        if (!link.send(ScreenProto.VIDEO_FRAME, payload)) break
                        blockedMs += SystemClock.elapsedRealtime() - t0
                        adaptBitrate(c)
                    }
                } finally {
                    c.releaseOutputBuffer(idx, false)
                }
            }
        } finally {
            codec = null
            runCatching { c.stop() }
            runCatching { c.release() }
            vd?.let { v -> runCatching { v.javaClass.getMethod("release").invoke(v) } }
            surface?.release()
        }
    }

    /** After each frame: follow the link's speed. The encoder takes a new rate without restarting. */
    private fun adaptBitrate(c: MediaCodec) {
        val now = SystemClock.elapsedRealtime()
        // Without the queue's size, all we can see is whether writes block, which means it is full.
        val queued = link.queuedBytes() ?: if (blockedMs * 2 > now - blockedSince) link.sendBufferBytes() else 0L
        if (now - blockedSince >= 250) { blockedSince = now; blockedMs = 0 }
        val rate = bitrate.sample(now, link.writtenBytes, queued) ?: return
        Log.i(TAG, "bit rate ${rate / 1000} kbps (queued ${queued / 1024} KB)")
        runCatching { c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, rate) }) }
            .onFailure { Log.w(TAG, "cannot change the bit rate", it) }
    }

    private fun createVirtualDisplay(w: Int, h: Int, surface: Surface): Any {
        val m = android.hardware.display.DisplayManager::class.java.getMethod(
            "createVirtualDisplay",
            String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Surface::class.java,
        )
        return m.invoke(null, "foldsync-mirror", w, h, 0, surface)
            ?: throw IllegalStateException("createVirtualDisplay returned null")
    }

    /**
     * App mode: a new, separate display (scrcpy's NewDisplayCapture flags) that only shows what is
     * launched on it, accepts touch, and destroys its content when removed.
     */
    private fun createOwnDisplay(a: AppTarget, w: Int, h: Int, surface: Surface): Any {
        var flags = (1 shl 0) or // PUBLIC
            (1 shl 3) or // OWN_CONTENT_ONLY
            (1 shl 6) or // SUPPORTS_TOUCH
            (1 shl 7) or // ROTATES_WITH_CONTENT
            (1 shl 8) // DESTROY_CONTENT_ON_REMOVAL
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            flags = flags or (1 shl 10) or // TRUSTED
                (1 shl 11) or // OWN_DISPLAY_GROUP
                (1 shl 12) or // ALWAYS_UNLOCKED
                (1 shl 13) // TOUCH_FEEDBACK_DISABLED
        }
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            flags = flags or (1 shl 14) or // OWN_FOCUS
                (1 shl 15) // DEVICE_DISPLAY_GROUP
        }
        val dm = android.hardware.display.DisplayManager::class.java
            .getDeclaredConstructor(android.content.Context::class.java)
            .apply { isAccessible = true }
            .newInstance(ShellContext.context)
        // Scale the density with the encoded size so the app lays out for the requested size.
        val dpi = (a.dpi * w / a.w.toFloat()).toInt().coerceAtLeast(120)
        val vd = dm.createVirtualDisplay("foldsync-app", w, h, dpi, surface, flags)
            ?: throw IllegalStateException("createVirtualDisplay returned null")
        targetDisplay = vd.display.displayId
        Log.i(TAG, "own display $targetDisplay ${w}x$h dpi $dpi flags 0x${Integer.toHexString(flags)}")
        return vd
    }

    private fun watchLoop() {
        try {
            while (running) {
                Thread.sleep(400)
                val d = readDisplay() ?: continue
                if (d.w != disp.w || d.h != disp.h) {
                    Log.i(TAG, "display 0 changed ${disp.w}x${disp.h} -> ${d.w}x${d.h}")
                    disp = d
                    sizeChanged = true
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

    // ---- input from the Mac ----

    private fun onFrame(type: Byte, payload: ByteArray) {
        when (type) {
            ScreenProto.TOUCH -> ScreenProto.parseTouch(payload)?.let(::injectTouch)
            ScreenProto.SCROLL -> ScreenProto.parseScroll(payload)?.let(::injectScroll)
            ScreenProto.KEY -> ScreenProto.parseKey(payload)?.let { k ->
                val now = SystemClock.uptimeMillis()
                val action = if (k.action == 0) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
                inject(KeyEvent(now, now, action, k.keycode, 0, k.meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
            }
            ScreenProto.TEXT -> injectText(String(payload, Charsets.UTF_8))
            ScreenProto.HID_REPORT -> keyboard?.report(payload)
            ScreenProto.KEYFRAME_REQ -> codec?.let { c ->
                runCatching { c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
            }
            else -> Unit
        }
    }

    private fun injectTouch(t: ScreenProto.Touch) {
        val d = disp
        val x = t.x.coerceIn(0f, 1f) * d.w
        val y = t.y.coerceIn(0f, 1f) * d.h
        val now = SystemClock.uptimeMillis()
        val action = when (t.action) {
            ScreenProto.TOUCH_DOWN -> { downTime = now; touchDown = true; MotionEvent.ACTION_DOWN }
            ScreenProto.TOUCH_UP -> { if (!touchDown) return; touchDown = false; MotionEvent.ACTION_UP }
            ScreenProto.TOUCH_MOVE -> { if (!touchDown) return; MotionEvent.ACTION_MOVE }
            else -> { if (!touchDown) return; touchDown = false; MotionEvent.ACTION_CANCEL }
        }
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f })
        val ev = MotionEvent.obtain(downTime, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        inject(ev)
        ev.recycle()
    }

    private fun injectScroll(s: ScreenProto.Scroll) {
        val d = disp
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = s.x.coerceIn(0f, 1f) * d.w
            y = s.y.coerceIn(0f, 1f) * d.h
            setAxisValue(MotionEvent.AXIS_HSCROLL, s.dx)
            setAxisValue(MotionEvent.AXIS_VSCROLL, s.dy)
        })
        val ev = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        inject(ev)
        ev.recycle()
    }

    /**
     * Text from the Mac's input method. When every character has a key on the virtual keyboard map it is
     * typed as key events; otherwise (Vietnamese diacritics, emoji...) the whole text is pasted, keeping
     * its order with the keys around it.
     */
    private fun injectText(text: String) {
        val map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        val events = map.getEvents(text.toCharArray())
        if (events != null) {
            for (e in events) inject(e)
            return
        }
        paster.type(text)
    }

    /**
     * Paste into the focused field: Ctrl+V on the HID keyboard (what a real keyboard does, and in order with
     * the keys typed before it), else KEYCODE_PASTE, waiting until the app has handled it.
     */
    private fun pasteKey() {
        keyboard?.let { kb ->
            kb.report(byteArrayOf(0x01, 0, 0x19, 0, 0, 0, 0, 0))
            kb.report(ByteArray(8))
            return
        }
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            inject(KeyEvent(now, now, action, KeyEvent.KEYCODE_PASTE, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), WAIT_FOR_FINISH)
        }
    }

    private fun wake() {
        val now = SystemClock.uptimeMillis()
        inject(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_WAKEUP, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
        inject(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_WAKEUP, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
    }

    private val injector: Pair<Any, Method>? by lazy {
        // API 34+: InputManagerGlobal; older: InputManager.getInstance(). Mode 0 = async.
        runCatching {
            val c = Class.forName("android.hardware.input.InputManagerGlobal")
            c.getMethod("getInstance").invoke(null)!! to c.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }.recoverCatching {
            val c = android.hardware.input.InputManager::class.java
            c.getMethod("getInstance").invoke(null)!! to c.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }.onFailure { Log.e(TAG, "no injectInputEvent", it) }.getOrNull()
    }

    private val setDisplayId: Method? by lazy {
        runCatching { InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }.getOrNull()
    }

    private fun inject(ev: InputEvent, mode: Int = 0) {
        val (target, m) = injector ?: return
        if (targetDisplay != 0) runCatching { setDisplayId?.invoke(ev, targetDisplay) }
        try {
            m.invoke(target, ev, mode)
        } catch (t: Throwable) {
            Log.w(TAG, "inject failed", t)
        }
    }
}
