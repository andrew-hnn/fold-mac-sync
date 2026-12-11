package io.github.andrewhnn.foldsync.screen

import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.window.OnBackInvokedDispatcher
import io.github.andrewhnn.foldsync.R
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
 * The bottom toolbar reserves space inside the system gesture insets. Its input stays on the Fold
 * unless it is sent to the Mac Touch Bar. The most recent display mode is remembered.
 */
class ExtendActivity : Activity(), SurfaceHolder.Callback {

    companion object {
        const val EXTRA_SID = "sid"
        private const val TAG = "FoldSyncExtend"
        /** Finger pixels per scroll notch (the Mac turns a notch into 30 points; HiDPI = 2 px per point). */
        private const val PX_PER_NOTCH = 60f
        private const val PREFS = "screen"
        private const val KEY_VIEW = "extend_view"
    }

    // bottom bar (UI thread)
    private lateinit var bar: LinearLayout
    private lateinit var touchBarImage: ImageView
    private lateinit var touchBarStatus: TextView
    private lateinit var displayMenu: FrameLayout
    private var touchBarAvailable = false
    private var touchBarRequested = false
    private var drawingShortcutsAvailable = false
    private var view = ScreenProto.VIEW_EXTEND
    /** The current gesture started on the bar: it stays there until release. */
    private var uiGesture = false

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
    private var penPointerId: Int? = null
    private var penHovering = false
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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(surfaceView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        buildBar(root)
        displayMenu = FrameLayout(this).apply {
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setBackgroundColor(0x22000000)
            setOnClickListener { closeDisplayMenu() }
        }
        val content = FrameLayout(this).apply {
            addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(displayMenu, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        setContentView(content)
        content.requestApplyInsets()
        hideSystemBars()
        ScreenSessions.extendCloser = { reason -> runOnUiThread { endSession(reason, notify = false) } }
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                backOrDisconnect()
            }
        }
    }

    @Deprecated("API < 33")
    override fun onBackPressed() = backOrDisconnect()

    private fun backOrDisconnect() {
        if (::displayMenu.isInitialized && displayMenu.visibility == View.VISIBLE) closeDisplayMenu()
        else endSession("closed on the Fold", notify = true)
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
                    .put("touchBar", true)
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
            ScreenProto.DISPLAY_CONTROLS -> runOnUiThread {
                drawingShortcutsAvailable = payload.firstOrNull() == 1.toByte()
                val available = payload.getOrNull(1) == 1.toByte()
                if (available && !touchBarAvailable) {
                    touchBarAvailable = true
                    requestTouchBar(true)
                } else if (!available && touchBarAvailable) {
                    touchBarAvailable = false
                    showTouchBar(false)
                }
            }
            ScreenProto.TOUCH_BAR_FRAME -> {
                if (payload.isEmpty()) {
                    runOnUiThread {
                        if (touchBarRequested && touchBarImage.visibility != View.VISIBLE) {
                            Toast.makeText(this, R.string.touch_bar_unavailable, Toast.LENGTH_SHORT).show()
                        }
                        showTouchBar(false)
                    }
                } else if (payload.size <= ScreenProto.TOUCH_BAR_MAX_IMAGE) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(payload, 0, payload.size, bounds)
                    if (bounds.outWidth in 1..2400 && bounds.outHeight in 1..200 && bounds.outMimeType == "image/jpeg") {
                        val bitmap = BitmapFactory.decodeByteArray(payload, 0, payload.size) ?: return
                        runOnUiThread {
                            if (touchBarRequested) {
                                touchBarImage.setImageBitmap(bitmap)
                                touchBarImage.visibility = View.VISIBLE
                                touchBarStatus.visibility = View.GONE
                            }
                        }
                    }
                }
            }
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

    // ---- display controls ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildBar(root: LinearLayout) {
        val lane = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                cornerRadius = dp(9).toFloat()
            }
            clipToOutline = true
        }
        touchBarImage = ImageView(this).apply {
            contentDescription = getString(R.string.touch_bar)
            visibility = View.INVISIBLE
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnTouchListener { _, event -> routeTouchBarInput(event) }
        }
        lane.addView(touchBarImage, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        touchBarStatus = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(0xFFC1C4CA.toInt())
            textSize = 13f
            visibility = View.GONE
            setOnClickListener { if (touchBarAvailable && !touchBarRequested) requestTouchBar(true) }
        }
        lane.addView(touchBarStatus, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        val menuButton = TextView(this).apply {
            text = "⋯"
            textSize = 23f
            contentDescription = getString(R.string.display_controls)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(0xFF292C32.toInt())
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), 0xFF3B3E46.toInt())
            }
            setOnClickListener { showDisplayMenu() }
        }
        bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF17191D.toInt())
            addView(lane, LinearLayout.LayoutParams(0, dp(44), 1f))
            addView(menuButton, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                marginStart = dp(6)
            })
        }
        root.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.setOnApplyWindowInsetsListener { _, insets ->
            val safe = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.displayCutout() or WindowInsets.Type.systemGestures()
                    or WindowInsets.Type.navigationBars()
            )
            bar.setPadding(safe.left + dp(4), dp(4), safe.right + dp(4), safe.bottom + dp(2))
            insets
        }
    }

    private fun showDisplayMenu() {
        val items = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        fun option(label: Int, selected: Boolean = false, action: () -> Unit) {
            items.addView(TextView(this).apply {
                setText(label)
                setTextColor(Color.WHITE)
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                isSelected = selected
                setPadding(dp(12), 0, dp(12), 0)
                if (selected) {
                    background = GradientDrawable().apply {
                        setColor(0xFF414750.toInt())
                        cornerRadius = dp(6).toFloat()
                    }
                }
                setOnClickListener {
                    closeDisplayMenu()
                    action()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)))
        }
        option(R.string.display_extended, view == ScreenProto.VIEW_EXTEND) { chooseView(ScreenProto.VIEW_EXTEND) }
        option(R.string.display_mirrored, view == ScreenProto.VIEW_MIRROR) { chooseView(ScreenProto.VIEW_MIRROR) }
        if (touchBarAvailable) {
            option(if (touchBarRequested) R.string.touch_bar_hide else R.string.touch_bar_show) {
                requestTouchBar(!touchBarRequested)
            }
        }
        fun shortcut(label: Int, key: Byte) = option(label) {
            sendAsync(ScreenProto.DISPLAY_SHORTCUT, byteArrayOf(key))
        }
        shortcut(R.string.display_undo, ScreenProto.SHORTCUT_UNDO)
        shortcut(R.string.display_redo, ScreenProto.SHORTCUT_REDO)
        shortcut(R.string.display_escape, ScreenProto.SHORTCUT_ESCAPE)
        if (drawingShortcutsAvailable) {
            shortcut(R.string.display_paint, ScreenProto.SHORTCUT_PAINT)
            shortcut(R.string.display_erase, ScreenProto.SHORTCUT_ERASE)
            shortcut(R.string.display_smaller_brush, ScreenProto.SHORTCUT_BRUSH_SMALLER)
            shortcut(R.string.display_larger_brush, ScreenProto.SHORTCUT_BRUSH_LARGER)
        }
        option(R.string.display_disconnect) { endSession("closed on the Fold", notify = true) }
        val menu = ScrollView(this).apply {
            accessibilityPaneTitle = getString(R.string.display_controls)
            background = GradientDrawable().apply {
                setColor(0xFF292C32.toInt())
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), 0xFF3B3E46.toInt())
            }
            clipToOutline = true
            elevation = dp(8).toFloat()
            isFillViewport = true
            addView(items)
        }
        val availableHeight = (window.decorView.height - bar.height - dp(16)).coerceAtLeast(dp(44))
        displayMenu.addView(menu, FrameLayout.LayoutParams(dp(200),
            minOf(items.childCount * dp(44) + dp(12), availableHeight), Gravity.BOTTOM or Gravity.END
        ).apply {
            marginEnd = bar.paddingEnd
            bottomMargin = bar.height + dp(4)
        })
        bar.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        displayMenu.visibility = View.VISIBLE
    }

    private fun closeDisplayMenu() {
        displayMenu.visibility = View.GONE
        bar.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        displayMenu.removeAllViews()
    }

    private fun requestTouchBar(show: Boolean) {
        showTouchBar(show)
        sendAsync(ScreenProto.TOUCH_BAR_TOGGLE, byteArrayOf(if (show) 1 else 0))
    }

    private fun showTouchBar(show: Boolean) {
        touchBarRequested = show
        touchBarStatus.setText(if (show) R.string.touch_bar_starting else R.string.touch_bar_show)
        touchBarStatus.isEnabled = !show
        touchBarStatus.visibility = if (touchBarAvailable) View.VISIBLE else View.GONE
        touchBarImage.visibility = View.INVISIBLE
        touchBarImage.setImageDrawable(null)
    }

    private fun routeTouchBarInput(event: MotionEvent): Boolean {
        val image = touchBarImage.drawable ?: return false
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> ScreenProto.TOUCH_DOWN
            MotionEvent.ACTION_MOVE -> ScreenProto.TOUCH_MOVE
            MotionEvent.ACTION_UP -> ScreenProto.TOUCH_UP
            MotionEvent.ACTION_CANCEL -> ScreenProto.TOUCH_CANCEL
            else -> return true
        }
        // Map through the same aspect-fit bounds ImageView uses, including its letterboxing.
        val w = touchBarImage.width.toFloat()
        val h = touchBarImage.height.toFloat()
        val scale = minOf(w / image.intrinsicWidth, h / image.intrinsicHeight)
        val imageWidth = image.intrinsicWidth * scale
        val imageHeight = image.intrinsicHeight * scale
        val x = ((event.x - (w - imageWidth) / 2) / imageWidth).coerceIn(0f, 0.9999f)
        val y = ((event.y - (h - imageHeight) / 2) / imageHeight).coerceIn(0.0001f, 1f)
        sendAsync(ScreenProto.TOUCH_BAR_INPUT, ScreenProto.touch(action, 0, x, y))
        return true
    }

    private fun chooseView(v: String) {
        if (v == view) return
        view = v
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_VIEW, v).apply()
        Log.i(TAG, "view $v")
        if (helloSent) sendAsync(ScreenProto.VIEW, ScreenProto.view(v))
    }

    private fun hits(v: View, ev: MotionEvent): Boolean {
        if (v.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return ev.rawX >= loc[0] && ev.rawX < loc[0] + v.width && ev.rawY >= loc[1] && ev.rawY < loc[1] + v.height
    }

    /** Keep each gesture on the same side for its whole lifetime. */
    private fun dispatchUi(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            uiGesture = displayMenu.visibility == View.VISIBLE || hits(bar, ev)
        }
        if (!uiGesture) return false
        super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            uiGesture = false
        }
        return true
    }

    // ---- touch -> Mac ----

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (dispatchUi(ev)) return true
        if (surfaceW == 0 || surfaceH == 0 || link == null) return true
        if (dispatchPenTouch(ev)) return true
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

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (!isPen(ev, 0) || surfaceW == 0 || surfaceH == 0 || link == null) {
            return super.dispatchGenericMotionEvent(ev)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val overControls = displayMenu.visibility == View.VISIBLE || hits(bar, ev)
                if (overControls) {
                    endPenHover(ev)
                } else {
                    if (!penHovering) Log.d(TAG, "S Pen hover entered")
                    penHovering = true
                    sendPen(ev, 0, ScreenProto.TOUCH_HOVER)
                }
            }
            MotionEvent.ACTION_HOVER_EXIT -> endPenHover(ev)
            else -> return super.dispatchGenericMotionEvent(ev)
        }
        return true
    }

    private fun endPenHover(ev: MotionEvent) {
        if (!penHovering) return
        penHovering = false
        sendPen(ev, 0, ScreenProto.TOUCH_PROXIMITY_EXIT)
    }

    private fun isPen(ev: MotionEvent, index: Int): Boolean {
        val tool = ev.getToolType(index)
        return tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER ||
            (tool == MotionEvent.TOOL_TYPE_UNKNOWN && ev.isFromSource(InputDevice.SOURCE_STYLUS))
    }

    private fun dispatchPenTouch(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            penPointerId = ev.getPointerId(0).takeIf { isPen(ev, 0) }
        }
        val id = penPointerId ?: return false
        val index = ev.findPointerIndex(id)
        if (index < 0) return true // Ignore finger contacts until the pen gesture ends.
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> sendPen(ev, index, ScreenProto.TOUCH_DOWN)
            MotionEvent.ACTION_MOVE -> {
                // As in Fold Review, use the native stylus events before the view handles them.
                // Preserve recent batched samples so brief changes in pressure and tilt aren't lost.
                for (sample in (ev.historySize - 8).coerceAtLeast(0) until ev.historySize) {
                    sendPen(ev, index, ScreenProto.TOUCH_MOVE, sample)
                }
                sendPen(ev, index, ScreenProto.TOUCH_MOVE)
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> if (ev.actionIndex == index) {
                sendPen(ev, index, if (ev.flags and MotionEvent.FLAG_CANCELED != 0)
                    ScreenProto.TOUCH_CANCEL else ScreenProto.TOUCH_UP)
            }
            MotionEvent.ACTION_CANCEL -> sendPen(ev, index, ScreenProto.TOUCH_CANCEL)
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            penPointerId = null
        }
        return true
    }

    private fun sendPen(ev: MotionEvent, index: Int, action: Int, sample: Int = -1) {
        val tool = if (ev.getToolType(index) == MotionEvent.TOOL_TYPE_ERASER) {
            ScreenProto.TOOL_ERASER
        } else ScreenProto.TOOL_PEN
        val x = if (sample < 0) ev.getX(index) else ev.getHistoricalX(index, sample)
        val y = if (sample < 0) ev.getY(index) else ev.getHistoricalY(index, sample)
        val pressure = if (sample < 0) ev.getPressure(index) else ev.getHistoricalPressure(index, sample)
        val tilt = if (sample < 0) ev.getAxisValue(MotionEvent.AXIS_TILT, index)
            else ev.getHistoricalAxisValue(MotionEvent.AXIS_TILT, index, sample)
        val orientation = if (sample < 0) ev.getOrientation(index) else ev.getHistoricalOrientation(index, sample)
        sendAsync(ScreenProto.TOUCH, ScreenProto.penTouch(
            action, x / surfaceW, y / surfaceH, tool, pressure, tilt, orientation,
        ))
    }
}
