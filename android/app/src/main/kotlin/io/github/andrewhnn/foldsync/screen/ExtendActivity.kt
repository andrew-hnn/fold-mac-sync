package io.github.andrewhnn.foldsync.screen

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.window.OnBackInvokedDispatcher
import io.github.andrewhnn.foldsync.protocol.FramePacer
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import org.json.JSONObject
import kotlin.math.abs

/**
 * Extend mode: the Fold as a second display for the Mac. Full screen, keeps the screen on, shows
 * over the lock screen. Connects to the Mac's session listener once the surface has a size, tells
 * the Mac that size (HELLO, then SIZE when folding/unfolding/rotating), decodes the Mac's H.264
 * stream onto the surface and sends touches back: one finger = mouse, two fingers = scroll.
 * Back ends the session.
 *
 * A bottom bar (shown for a few seconds at the start, then from the small handle at the bottom
 * edge: tap it or swipe up from it) switches between "Extended" (the Mac's virtual display) and
 * "Mirrored" (the Mac's main screen, letterboxed) and disconnects. Touches on the bar and the handle
 * stay on the Fold; every other touch goes to the Mac. The last choice is remembered.
 */
class ExtendActivity : Activity(), SurfaceHolder.Callback {

    companion object {
        const val EXTRA_SID = "sid"
        private const val TAG = "FoldSyncExtend"
        /** Finger pixels per scroll notch (the Mac turns a notch into 30 points; HiDPI = 2 px per point). */
        private const val PX_PER_NOTCH = 60f
        private const val PREFS = "screen"
        private const val KEY_VIEW = "extend_view"
        private const val BAR_HIDE_MS = 3_000L
    }

    // bottom bar (UI thread)
    private lateinit var bar: LinearLayout
    private lateinit var handle: FrameLayout
    private lateinit var segExtend: TextView
    private lateinit var segMirror: TextView
    private var view = ScreenProto.VIEW_EXTEND
    /** The current gesture started on the bar or the handle: it stays on the Fold. */
    private var uiGesture = false
    private var handleDownY = 0f
    private val hideBar = Runnable { setBarVisible(false) }

    private var params: ScreenSessions.Params? = null
    private var link: ScreenLink? = null
    private lateinit var surfaceView: SurfaceView
    @Volatile private var holder: SurfaceHolder? = null
    @Volatile private var surfaceW = 0
    @Volatile private var surfaceH = 0
    private var helloSent = false
    private var connecting = false
    private var endedReason: String? = null

    // decoder (guarded by decoderLock)
    private val decoderLock = Object()
    private var decoder: MediaCodec? = null
    private var drainThread: Thread? = null
    @Volatile private var needKeyframe = true

    /** Keeps Wi-Fi out of power save while the session is on screen (frames otherwise arrive in bursts). */
    private var wifiLock: WifiManager.WifiLock? = null

    // stats, logged about once a second (reader thread, except rendered: drain thread)
    private var statReceived = 0
    private var statQueued = 0
    private var statSkipped = 0
    private var statInputTimeouts = 0
    @Volatile private var statRendered = 0
    /** Largest gap between consecutive show times (drain thread): what the eye sees. */
    @Volatile private var statMaxShowGapMs = 0L
    private var statMaxGapMs = 0L
    private var statLastArrival = 0L
    private var statSince = 0L

    // touch
    private var mode = 0 // 0 idle, 1 mouse, 2 scroll
    private var lastCx = 0f
    private var lastCy = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sid = intent.getStringExtra(EXTRA_SID)
        val p = ScreenSessions.current
        if (p == null || p.sid != sid || p.mode != ScreenProto.MODE_EXTEND) {
            Log.i(TAG, "no matching session for $sid, closing")
            finish()
            return
        }
        params = p
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        runCatching {
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            val lockMode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                           else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = wm.createWifiLock(lockMode, "FoldSync:extend").apply { setReferenceCounted(false); acquire() }
        }.onFailure { Log.w(TAG, "no Wi-Fi lock", it) }
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        window.setDecorFitsSystemWindows(false)
        // No background on the SurfaceView itself: a SurfaceView's background is drawn in the window,
        // over the video surface, and hides it. Black comes from the window instead.
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        this.view = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_VIEW, ScreenProto.VIEW_EXTEND)!!
        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)
        val root = FrameLayout(this)
        root.addView(surfaceView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        buildBar(root)
        setContentView(root)
        hideSystemBars()
        setBarVisible(true)
        ScreenSessions.extendCloser = { reason -> runOnUiThread { endSession(reason, notify = false) } }
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                endSession("closed on the Fold", notify = true)
            }
        }
    }

    @Deprecated("API < 33")
    override fun onBackPressed() {
        endSession("closed on the Fold", notify = true)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onDestroy() {
        if (ScreenSessions.extendCloser != null && params != null) ScreenSessions.extendCloser = null
        if (params != null && endedReason == null) endSession("closed on the Fold", notify = true)
        releaseDecoder()
        runCatching { wifiLock?.release() }
        wifiLock = null
        super.onDestroy()
    }

    // ---- surface ----

    override fun surfaceCreated(h: SurfaceHolder) {
        holder = h
    }

    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {
        holder = h
        surfaceW = width
        surfaceH = height
        Log.i(TAG, "surface ${width}x$height")
        // A new surface needs a fresh decoder; the Mac re-sends VIDEO_CONFIG and a key frame on SIZE.
        releaseDecoder()
        val l = link
        when {
            l != null && helloSent -> sendJson(ScreenProto.SIZE, sizeJson())
            !connecting && endedReason == null -> connect()
        }
    }

    override fun surfaceDestroyed(h: SurfaceHolder) {
        holder = null
        releaseDecoder()
    }

    private fun sizeJson(): JSONObject {
        val dm = resources.displayMetrics
        return JSONObject().put("w", surfaceW).put("h", surfaceH).put("dpi", dm.xdpi.toInt())
    }

    // ---- link ----

    private fun connect() {
        val p = params ?: return
        connecting = true
        val l = ScreenLink(p.sendKey, p.recvKey, ::onFrame) { reason ->
            runOnUiThread { endSession(reason, notify = true) }
        }
        link = l
        Thread({
            if (!l.connect(p.addrs, p.port)) {
                runOnUiThread { endSession("could not reach the Mac on ${p.addrs.joinToString()}:${p.port}", notify = true) }
                return@Thread
            }
            runOnUiThread {
                if (endedReason != null) { l.close(); return@runOnUiThread }
                val hello = sizeJson().put("sid", p.sid).put("mode", ScreenProto.MODE_EXTEND).put("view", view)
                helloSent = true
                sendJson(ScreenProto.HELLO, hello)
                startPacing()
                l.startReading()
            }
        }, "extend-connect").start()
    }

    private fun sendJson(type: Byte, o: JSONObject) {
        val l = link ?: return
        val bytes = o.toString().toByteArray(Charsets.UTF_8)
        Thread { l.send(type, bytes) }.start()
    }

    private fun sendAsync(type: Byte, payload: ByteArray) {
        val l = link ?: return
        sendQueue.execute { l.send(type, payload) }
    }

    /** Input frames keep their order on one thread and never block the UI thread. */
    private val sendQueue = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "extend-send") }

    private fun endSession(reason: String, notify: Boolean) {
        if (endedReason != null) return
        endedReason = reason
        paceThread?.interrupt()
        paceThread = null
        link?.close(reason)
        link = null
        params?.let { ScreenSessions.ended(it.sid, reason, notifyMac = notify) }
        sendQueue.shutdown()
        if (!isFinishing) finish()
    }

    // ---- video (reader thread) ----

    private fun onFrame(type: Byte, payload: ByteArray) {
        when (type) {
            ScreenProto.VIDEO_CONFIG -> ScreenProto.parseVideoConfig(payload)?.let { cfg ->
                val p = pacer
                if (p == null) configure(cfg) else { p.reset(); paceQueue.put(Paced(cfg, null, 0)) }
            }
            ScreenProto.VIDEO_FRAME -> {
                val now = SystemClock.elapsedRealtime()
                if (statLastArrival != 0L) statMaxGapMs = maxOf(statMaxGapMs, now - statLastArrival)
                statLastArrival = now
                statReceived++
                ScreenProto.parseVideoFrame(payload)?.let { f ->
                    val p = pacer
                    if (p == null) decode(f)
                    else paceQueue.put(Paced(null, f, p.schedule(f.ptsUs, System.nanoTime() / 1000) * 1000))
                }
                logStats(now)
            }
            else -> Unit
        }
    }

    private fun configure(cfg: ScreenProto.VideoConfig) {
        val surface = holder?.surface?.takeIf { it.isValid } ?: return
        synchronized(decoderLock) {
            releaseDecoderLocked()
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, cfg.w, cfg.h).apply {
                    if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                }
                val d = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                d.configure(format, surface, null, 0)
                d.start()
                // SPS + PPS as one codec-config buffer.
                val idx = d.dequeueInputBuffer(500_000)
                if (idx >= 0) {
                    d.getInputBuffer(idx)!!.apply { clear(); put(cfg.csd) }
                    d.queueInputBuffer(idx, 0, cfg.csd.size, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                }
                decoder = d
                needKeyframe = true
                drainThread = Thread({ drain(d) }, "extend-drain").apply { isDaemon = true; start() }
                Log.i(TAG, "decoder ${cfg.w}x${cfg.h}")
            } catch (t: Throwable) {
                Log.e(TAG, "decoder configure failed", t)
                decoder = null
            }
        }
    }

    // ---- smooth playback ----
    // Frames wait here (compressed) until their show time and only then go to the decoder, which
    // renders each one as soon as it is decoded. Holding decoded frames instead (releaseOutputBuffer
    // with a future timestamp) ties up the decoder's few output buffers and makes it stall and burst.

    private class Paced(val cfg: ScreenProto.VideoConfig?, val frame: ScreenProto.VideoFrame?, val dueNs: Long)

    /** Smooth playback only (reader thread). */
    private val pacer: FramePacer? by lazy {
        params?.bufferMs?.takeIf { it > 0 }?.let { FramePacer(it * 1000L) }
    }
    private val paceQueue = java.util.concurrent.LinkedBlockingQueue<Paced>()
    private var paceThread: Thread? = null

    private fun startPacing() {
        if (pacer == null || paceThread != null) return
        paceThread = Thread({
            try {
                while (true) {
                    val item = paceQueue.take()
                    while (true) {
                        val wait = item.dueNs - System.nanoTime()
                        if (wait <= 0) break
                        java.util.concurrent.locks.LockSupport.parkNanos(wait)
                        if (Thread.interrupted()) return@Thread
                    }
                    item.cfg?.let(::configure)
                    item.frame?.let(::decode)
                }
            } catch (_: InterruptedException) {
            }
        }, "extend-pace").apply { isDaemon = true; start() }
    }

    private fun logStats(now: Long) {
        if (statSince == 0L) { statSince = now; return }
        val dt = now - statSince
        if (dt < 1000) return
        Log.i(TAG, "stats ${dt}ms: received $statReceived queued $statQueued skipped $statSkipped " +
            "inputTimeouts $statInputTimeouts rendered $statRendered maxGap ${statMaxGapMs}ms " +
            "maxShowGap ${statMaxShowGapMs}ms buffer ${params?.bufferMs ?: 0}ms")
        statReceived = 0; statQueued = 0; statSkipped = 0; statInputTimeouts = 0; statRendered = 0; statMaxGapMs = 0
        statMaxShowGapMs = 0
        statSince = now
    }

    private fun decode(f: ScreenProto.VideoFrame) {
        synchronized(decoderLock) {
            val d = decoder ?: return
            if (needKeyframe && !f.key) { statSkipped++; return }
            try {
                val idx = d.dequeueInputBuffer(50_000)
                if (idx < 0) {
                    statInputTimeouts++
                    // Decoder backed up: drop and resync on the next key frame.
                    needKeyframe = true
                    link?.let { l -> sendQueue.execute { l.send(ScreenProto.KEYFRAME_REQ) } }
                    return
                }
                val len = f.data.size - f.offset
                d.getInputBuffer(idx)!!.apply { clear(); put(f.data, f.offset, len) }
                d.queueInputBuffer(idx, 0, len, f.ptsUs, 0)
                statQueued++
                needKeyframe = false
            } catch (t: Throwable) {
                Log.w(TAG, "decode failed", t)
                needKeyframe = true
            }
        }
    }

    private fun drain(d: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var first = true
        var lastShowUs = 0L
        try {
            while (true) {
                val idx = d.dequeueOutputBuffer(info, 20_000)
                if (idx >= 0) {
                    val showUs = System.nanoTime() / 1000
                    d.releaseOutputBuffer(idx, true)
                    if (lastShowUs != 0L) statMaxShowGapMs = maxOf(statMaxShowGapMs, (showUs - lastShowUs) / 1000)
                    lastShowUs = showUs
                    statRendered++
                    if (first) { first = false; Log.i(TAG, "first frame rendered") }
                }
            }
        } catch (_: IllegalStateException) {
            // released
        }
    }

    private fun releaseDecoder() = synchronized(decoderLock) { releaseDecoderLocked() }

    private fun releaseDecoderLocked() {
        val d = decoder ?: return
        decoder = null
        runCatching { d.stop() }
        runCatching { d.release() }
        drainThread = null
    }

    // ---- bottom bar ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildBar(root: FrameLayout) {
        fun pill(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
        fun label(text: String) = TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        segExtend = label("Extended").apply { setOnClickListener { chooseView(ScreenProto.VIEW_EXTEND) } }
        segMirror = label("Mirrored").apply { setOnClickListener { chooseView(ScreenProto.VIEW_MIRROR) } }
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = pill(0x33FFFFFF, 18)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            addView(segExtend)
            addView(segMirror)
        }
        val disconnect = label("Disconnect").apply {
            setTextColor(0xFFFF6B6B.toInt())
            setOnClickListener { endSession("closed on the Fold", notify = true) }
        }
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pill(0xE6202124.toInt(), 22)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            elevation = dp(6).toFloat()
            addView(seg)
            addView(disconnect, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
        }
        root.addView(bar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(20) })
        // Handle: a faint pill in a slightly larger touch target at the bottom centre.
        handle = FrameLayout(this).apply {
            addView(View(context).apply { background = pill(0x59FFFFFF, 3) },
                FrameLayout.LayoutParams(dp(56), dp(5), Gravity.CENTER))
        }
        root.addView(handle, FrameLayout.LayoutParams(dp(112), dp(24), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        updateSegments()
    }

    private fun updateSegments() {
        val on = GradientDrawable().apply { setColor(0xFF3A6FF7.toInt()); cornerRadius = dp(15).toFloat() }
        segExtend.background = if (view == ScreenProto.VIEW_EXTEND) on else null
        segMirror.background = if (view == ScreenProto.VIEW_MIRROR) on else null
    }

    private fun setBarVisible(visible: Boolean) {
        bar.removeCallbacks(hideBar)
        bar.animate().cancel()
        if (visible) {
            bar.visibility = View.VISIBLE
            bar.animate().alpha(1f).translationY(0f).setDuration(150).start()
            handle.visibility = View.INVISIBLE
            bar.postDelayed(hideBar, BAR_HIDE_MS)
        } else {
            bar.animate().alpha(0f).translationY(dp(16).toFloat()).setDuration(150)
                .withEndAction { bar.visibility = View.GONE }.start()
            handle.visibility = View.VISIBLE
        }
    }

    private fun chooseView(v: String) {
        setBarVisible(true)
        if (v == view) return
        view = v
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_VIEW, v).apply()
        updateSegments()
        Log.i(TAG, "view $v")
        if (helloSent) sendAsync(ScreenProto.VIEW, ScreenProto.view(v))
    }

    private fun hits(v: View, ev: MotionEvent): Boolean {
        if (v.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return ev.rawX >= loc[0] && ev.rawX < loc[0] + v.width && ev.rawY >= loc[1] && ev.rawY < loc[1] + v.height
    }

    /** Gestures on the bar go to its buttons; on the handle, a tap or a swipe up opens the bar. */
    private fun dispatchUi(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            uiGesture = hits(bar, ev) || hits(handle, ev)
            handleDownY = ev.rawY
            if (uiGesture && bar.visibility == View.VISIBLE) bar.removeCallbacks(hideBar)
        }
        if (!uiGesture) return false
        if (bar.visibility == View.VISIBLE) {
            super.dispatchTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                bar.removeCallbacks(hideBar)
                bar.postDelayed(hideBar, BAR_HIDE_MS)
            }
        } else if (ev.actionMasked == MotionEvent.ACTION_UP || (ev.actionMasked == MotionEvent.ACTION_MOVE && handleDownY - ev.rawY > dp(24))) {
            setBarVisible(true)
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) uiGesture = false
        return true
    }

    // ---- touch -> Mac ----

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (dispatchUi(ev)) return true
        if (surfaceW == 0 || surfaceH == 0 || link == null) return true
        val w = surfaceW.toFloat()
        val h = surfaceH.toFloat()
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = 1
                sendAsync(ScreenProto.TOUCH, ScreenProto.touch(ScreenProto.TOUCH_DOWN, 0, ev.x / w, ev.y / h))
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (ev.pointerCount == 2) {
                // Second finger: lift the mouse button where it is and switch to scrolling.
                if (mode == 1) sendAsync(ScreenProto.TOUCH, ScreenProto.touch(ScreenProto.TOUCH_CANCEL, 0, ev.getX(0) / w, ev.getY(0) / h))
                mode = 2
                lastCx = (ev.getX(0) + ev.getX(1)) / 2
                lastCy = (ev.getY(0) + ev.getY(1)) / 2
            }
            MotionEvent.ACTION_MOVE -> when (mode) {
                1 -> sendAsync(ScreenProto.TOUCH, ScreenProto.touch(ScreenProto.TOUCH_MOVE, 0, ev.x / w, ev.y / h))
                2 -> if (ev.pointerCount >= 2) {
                    val cx = (ev.getX(0) + ev.getX(1)) / 2
                    val cy = (ev.getY(0) + ev.getY(1)) / 2
                    val dx = cx - lastCx
                    val dy = cy - lastCy
                    if (abs(dx) >= 1f || abs(dy) >= 1f) {
                        lastCx = cx
                        lastCy = cy
                        // Content follows the fingers: fingers down = wheel up (dy > 0); fingers right = wheel left (dx < 0).
                        sendAsync(ScreenProto.SCROLL, ScreenProto.scroll(cx / w, cy / h, -dx / PX_PER_NOTCH, dy / PX_PER_NOTCH))
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (mode == 1) sendAsync(ScreenProto.TOUCH, ScreenProto.touch(ScreenProto.TOUCH_UP, 0, ev.x / w, ev.y / h))
                mode = 0
            }
            MotionEvent.ACTION_CANCEL -> {
                if (mode == 1) sendAsync(ScreenProto.TOUCH, ScreenProto.touch(ScreenProto.TOUCH_CANCEL, 0, ev.x / w, ev.y / h))
                mode = 0
            }
        }
        return true
    }
}
