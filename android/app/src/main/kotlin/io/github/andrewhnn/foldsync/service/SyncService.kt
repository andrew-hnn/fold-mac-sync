package io.github.andrewhnn.foldsync.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import io.github.andrewhnn.foldsync.BuildConfig
import io.github.andrewhnn.foldsync.FoldSyncApp
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.ble.BleGattServer
import io.github.andrewhnn.foldsync.call.CallAudioLink
import io.github.andrewhnn.foldsync.call.CallMessages
import io.github.andrewhnn.foldsync.call.CallMirror
import io.github.andrewhnn.foldsync.clip.ClipboardBridge
import io.github.andrewhnn.foldsync.data.PairingStore
import io.github.andrewhnn.foldsync.handoff.HandoffLogic
import io.github.andrewhnn.foldsync.handoff.HandoffWatcher
import io.github.andrewhnn.foldsync.handoff.MacHandoffInbox
import io.github.andrewhnn.foldsync.handoff.MacHandoffMessages
import io.github.andrewhnn.foldsync.handoff.TaskbarHandoff
import io.github.andrewhnn.foldsync.hotspot.HotspotManager
import io.github.andrewhnn.foldsync.hotspot.HotspotMessages
import io.github.andrewhnn.foldsync.macbattery.MacBatteryWidget
import io.github.andrewhnn.foldsync.notif.NotifBridge
import io.github.andrewhnn.foldsync.notif.QuietNotices
import io.github.andrewhnn.foldsync.notif.LiveMessages
import io.github.andrewhnn.foldsync.notif.NotifListener
import io.github.andrewhnn.foldsync.notif.NotifMessages
import io.github.andrewhnn.foldsync.protocol.AudioOffer
import io.github.andrewhnn.foldsync.protocol.ClipSource
import io.github.andrewhnn.foldsync.protocol.Crypto
import io.github.andrewhnn.foldsync.protocol.Dedup
import io.github.andrewhnn.foldsync.protocol.MacBatteryMessages
import io.github.andrewhnn.foldsync.protocol.Message
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import io.github.andrewhnn.foldsync.screen.ScreenSessions
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import io.github.andrewhnn.foldsync.ui.MainActivity
import io.github.andrewhnn.foldsync.files.FilesWire
import io.github.andrewhnn.foldsync.files.MacFiles
import io.github.andrewhnn.foldsync.transfer.TransferWire
import io.github.andrewhnn.foldsync.transfer.Transfers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import org.json.JSONObject

/**
 * Foreground service (type connectedDevice) that hosts the BLE GATT server while paired.
 * No Wi-Fi locks, no multicast lock, no listening sockets.
 */
class SyncService : Service(), BleGattServer.Listener {

    companion object {
        internal var transfers: Transfers? = null
            private set

        /** The Shizuku UserService binding while the sync service runs; AirPlay uses it for output audio. */
        internal var shizuku: ShizukuClipboard? = null
            private set

        /** The running service, for in-process callers (AppFunctions, assistant/FoldSyncFunctions.kt). */
        @Volatile internal var running: SyncService? = null
            private set

        private const val TAG = "FoldSyncService"
        private const val CLEANUP_PREFS = "cleanup"
        private const val KEY_HOVER_SERVICE_REMOVED = "hover_service_removed"
        private const val NOTIFICATION_ID = 1
        private const val KEY_WANTED = "sync"
        private const val ACTION_SEND_CLIP = "io.github.andrewhnn.foldsync.SEND_CLIP"
        private const val ACTION_SEND_HELLO = "io.github.andrewhnn.foldsync.SEND_HELLO"
        private const val ACTION_SHIZUKU_REFRESH = "io.github.andrewhnn.foldsync.SHIZUKU_REFRESH"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_SOURCE = "source"
        private const val PENDING_MAX_AGE_MS = 10 * 60 * 1000L

        val RUNTIME_PERMISSIONS: Array<String> = buildList {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()

        /** BLE permissions the service needs (notifications are optional). */
        fun hasBlePermissions(context: Context): Boolean =
            listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE).all {
                context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
            }

        /** True if the service can run: paired and BLE permissions granted. */
        fun canRun(context: Context): Boolean =
            PairingStore.get(context).isPaired && hasBlePermissions(context)

        /** Must be called while the app may start a foreground service (foreground UI, boot, etc.). */
        fun start(context: Context) {
            if (canRun(context) && isWanted(context)) context.startForegroundService(Intent(context, SyncService::class.java))
        }

        /** The owner's switch. Off also keeps opening Bridge, folding the phone and a restart from starting the service. */
        fun setWanted(context: Context, on: Boolean) = ui(context).edit().putBoolean(KEY_WANTED, on).apply()

        private fun isWanted(context: Context) = ui(context).getBoolean(KEY_WANTED, true)

        private fun ui(context: Context) = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

        fun stop(context: Context) {
            context.stopService(Intent(context, SyncService::class.java))
        }

        fun sendHello(context: Context) {
            if (canRun(context)) {
                context.startForegroundService(Intent(context, SyncService::class.java).setAction(ACTION_SEND_HELLO))
            }
        }

        /** Re-reads the Shizuku toggle/permission and attaches or detaches the clipboard listener. */
        fun refreshShizuku(context: Context) {
            if (canRun(context) && isWanted(context)) {
                context.startForegroundService(Intent(context, SyncService::class.java).setAction(ACTION_SHIZUKU_REFRESH))
            }
        }

        /** Sends a clip to the Mac. Returns false (and shows why) if it cannot be queued. */
        fun sendClip(context: Context, text: String, source: String): Boolean {
            val reason = when {
                !PairingStore.get(context).isPaired -> R.string.toast_not_paired
                !hasBlePermissions(context) -> R.string.toast_no_permission
                text.toByteArray(Charsets.UTF_8).size > Message.CLIP_MAX_BYTES -> R.string.toast_too_large
                else -> null
            }
            if (reason != null) {
                Toast.makeText(context, reason, Toast.LENGTH_SHORT).show()
                return false
            }
            context.startForegroundService(
                Intent(context, SyncService::class.java)
                    .setAction(ACTION_SEND_CLIP)
                    .putExtra(EXTRA_TEXT, text)
                    .putExtra(EXTRA_SOURCE, source),
            )
            return true
        }
    }

    private lateinit var store: PairingStore
    private var ble: BleGattServer? = null
    private val dedup = Dedup()
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val transferManager by lazy {
        Transfers(applicationContext, scope) { type, body ->
            ble?.isSubscribed == true && sendMessage(Message.new(type, store.deviceId, body))
        }
    }

    /** Latest clip queued while the Mac was not subscribed; flushed on subscribe. */
    @Volatile private var pendingClip: Message? = null
    private var inForeground = false
    private var shizukuClipboard: ShizukuClipboard? = null
    /** Call mirroring (protocol v3); inactive unless READ_PHONE_STATE was granted via adb. */
    @Volatile private var callMirror: CallMirror? = null
    private var hoverCleanupTried = false
    /** Instant hotspot (Mac asks, Fold turns on via Shizuku); never turns on by itself. */
    @Volatile private var hotspot: HotspotManager? = null
    /** Call audio to the Mac over Wi-Fi (protocol v5), streamed by the Shizuku UserService on `audio_offer`. */
    @Volatile private var callAudio: CallAudioLink? = null
    /** Handoff (protocol v6): the app open on the Fold, for the Mac's Dock icon. */
    @Volatile private var handoff: HandoffWatcher? = null

    /** The Mac's open page in Android's own taskbar. Ends with [scope]. */
    private var taskbarHandoff: TaskbarHandoff? = null

    /** Incremented per Mac subscription (BLE thread); NotifListener re-sends app icons per generation. */
    @Volatile private var subscriptionGeneration = 0

    /** Hands mirrored notifications (NotifListener) to BLE. Only sends while subscribed; never queues. */
    private val notifSink = object : NotifBridge.Sink {
        override val deviceId: String get() = store.deviceId
        override val macSubscribed: Boolean get() = ble?.isSubscribed == true
        override val subscriptionGeneration: Int get() = this@SyncService.subscriptionGeneration
        override fun sendToMac(msg: Message): Boolean {
            val subscribed = ble?.isSubscribed == true
            val ok = subscribed && sendMessage(msg)
            // No notification content in the log, only the type and outcome.
            Log.i(TAG, "${msg.t}: subscribed=$subscribed sent=$ok")
            return ok
        }
    }

    /** Screen sharing sends screen_stop to the Mac through this (BLE). */
    private val screenSink = object : ScreenSessions.Sink {
        override val deviceId: String get() = store.deviceId
        override fun sendToMac(msg: Message): Boolean = ble?.isSubscribed == true && sendMessage(msg)
        override val canSendControl: Boolean get() = ble?.canSendControl == true
        override fun sendControl(sealed: ByteArray): Boolean = ble?.sendControl(sealed) == true
    }

    /** Last text the automatic listener sent, to drop repeat callbacks for one copy. */
    private var lastAutoText: String? = null
    private var lastAutoAt = 0L

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) ScreenSessions.onScreenOff()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = PairingStore.get(this)
        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(SyncState.status.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: Exception) {
            // Missing BLUETOOTH_* permission or a disallowed background start.
            Log.e(TAG, "startForeground failed", e)
            stopSelf()
            return
        }
        ContextCompat.registerReceiver(
            this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        inForeground = true
        QuietNotices.apply(this)
        transfers = transferManager
        running = this
        SyncState.status.map { it.ble }.distinctUntilChanged().onEach {
            if (it != SyncState.Ble.SUBSCRIBED && ble?.isSubscribed != true) transferManager.setSupported(false)
        }.launchIn(scope)
        SyncState.update { it.copy(serviceRunning = true) }
        merge(SyncState.status, QuietNotices.postAgain.map { SyncState.status.value })
            .onEach { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(it)) }
            .launchIn(scope)
    }

    /**
     * Once per install: takes the hover highlight's accessibility service (older builds) out of secure
     * settings through Shizuku, then lets the UserService unbind again if nothing else needs it.
     */
    private fun removeOldHoverService() {
        if (hoverCleanupTried) return
        hoverCleanupTried = true
        val prefs = getSharedPreferences(CLEANUP_PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_HOVER_SERVICE_REMOVED, false)) return
        val clip = shizukuClipboard ?: return
        if (!ShizukuClipboard.usable()) {
            hoverCleanupTried = false
            return
        }
        clip.withService { svc ->
            val result = if (svc == null) "no service" else
                runCatching { svc.removeHoverService() }.getOrElse { "error ${it.javaClass.simpleName}" }
            Log.i(TAG, "old hover accessibility service: $result")
            if (result == "removed" || result == "absent") {
                prefs.edit().putBoolean(KEY_HOVER_SERVICE_REMOVED, true).apply()
            } else {
                main.post { hoverCleanupTried = false }
            }
            main.post { shizukuClipboard?.refresh() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!inForeground || !canRun(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (ble == null) {
            ble = BleGattServer(this, this).also { it.start() }
            NotifBridge.sink = notifSink
            ScreenSessions.sink = screenSink
        }
        if (shizukuClipboard == null) {
            // Automatic Fold -> Mac clipboard. Silently inactive unless Shizuku runs, permission is
            // granted and the toggle is on; tile and share target keep working regardless.
            shizukuClipboard = ShizukuClipboard(this, ::onShizukuClip, transferManager::clipboardChanged,
                { fd, revision ->
                    pendingClip = null
                    transferManager.enqueue(listOf(Transfers.SharedFile(fd, "Clipboard", "image/*")),
                        TransferWire.Purpose.CLIPBOARD, revision)
                }, { fd, name, mime, revision ->
                    pendingClip = null
                    transferManager.enqueue(listOf(Transfers.SharedFile(fd, name, mime)),
                        TransferWire.Purpose.FILE_CLIPBOARD, revision)
                }).also { it.start() }
            shizuku = shizukuClipboard
        }
        removeOldHoverService()
        if (hotspot == null) {
            val h = HotspotManager(this, shizukuClipboard!!, notifSink)
            hotspot = h
            // Link to the Mac up/down drives the 2-minute auto-off.
            SyncState.status
                .map { it.ble == SyncState.Ble.SUBSCRIBED }
                .distinctUntilChanged()
                .onEach { h.onLink(it) }
                .launchIn(scope)
        }
        if (handoff == null) {
            val w = HandoffWatcher(this, shizukuClipboard!!, notifSink)
            handoff = w
            SyncState.status
                .map { it.ble == SyncState.Ble.SUBSCRIBED }
                .distinctUntilChanged()
                .onEach { connected ->
                    w.onLink(connected)
                    if (!connected) MacHandoffInbox.clear(applicationContext)
                }
                .launchIn(scope)
        }
        if (taskbarHandoff == null) taskbarHandoff = TaskbarHandoff(applicationContext, shizukuClipboard!!, scope).also { it.start() }
        // Re-checked on every start command so a `pm grant` takes effect on the next app open.
        if (callAudio == null) {
            callAudio = CallAudioLink(shizukuClipboard!!, store) { callMirror?.activeCallId }
        }
        (callMirror ?: CallMirror(this, notifSink) { callAudio?.stop("call ended") }.also { callMirror = it }).ensureStarted()
        when (intent?.action) {
            ACTION_SEND_CLIP -> {
                val text = intent?.getStringExtra(EXTRA_TEXT)
                val source = intent?.getStringExtra(EXTRA_SOURCE) ?: ClipSource.TILE
                if (!text.isNullOrEmpty()) sendClip(text, source)
            }
            ACTION_SEND_HELLO -> if (ble?.isSubscribed == true) sendMessage(helloMessage())
            ACTION_SHIZUKU_REFRESH -> shizukuClipboard?.refresh()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (running === this) running = null
        if (inForeground) unregisterReceiver(screenOffReceiver)
        if (transfers === transferManager) transfers = null
        transferManager.setSupported(false)
        scope.cancel()
        MacHandoffInbox.clear(applicationContext)
        if (NotifBridge.sink === notifSink) NotifBridge.sink = null
        if (ScreenSessions.sink === screenSink) ScreenSessions.sink = null
        // Before the Shizuku stop, so a hotspot the Mac asked for is turned off first.
        hotspot?.shutdown()
        hotspot = null
        handoff?.shutdown()
        handoff = null
        callAudio?.stop("service stopping")
        callAudio = null
        shizukuClipboard?.stop()
        shizukuClipboard = null
        shizuku = null
        callMirror?.stop()
        callMirror = null
        ble?.release()
        ble = null
        SyncState.update { it.copy(serviceRunning = false) }
        super.onDestroy()
    }

    // ---- sending ----

    // ---- assistant (AppFunctions) ----

    /** The Mac is connected and listening right now. */
    internal val isMacSubscribed: Boolean get() = ble?.isSubscribed == true

    internal val macName: String? get() = store.macName?.takeIf { it.isNotBlank() }

    /** Main thread. Puts [text] on the Mac's clipboard; queued until the Mac reconnects. False if over the cap. */
    internal fun sendTextToMac(text: String): Boolean {
        if (Message.clip(store.deviceId, text, ClipSource.ASSISTANT) == null) return false
        sendClip(text, ClipSource.ASSISTANT)
        return true
    }

    /** Asks the Mac to start or stop screen sharing (`screen_ask`, docs/protocol.md). False if not connected. */
    internal fun askMacScreen(mode: String): Boolean =
        ble?.isSubscribed == true &&
            sendMessage(Message.new(ScreenProto.T_SCREEN_ASK, store.deviceId, JSONObject().put("mode", mode)))

    /** Main thread: the Shizuku listener saw a new non-sensitive text clip (already <= 32 KiB). */
    private fun onShizukuClip(text: String) {
        val now = System.currentTimeMillis()
        if (text == lastAutoText && now - lastAutoAt < 2_000) {
            Log.i(TAG, "shizuku clip: duplicate, dropped")
            return
        }
        lastAutoText = text
        lastAutoAt = now
        sendClip(text, ClipSource.SHIZUKU)
    }

    private fun sendClip(text: String, source: String) {
        val automatic = source == ClipSource.WATCHER || source == ClipSource.SHIZUKU
        // Loop guard: automatic sources must not echo what we just applied from the Mac.
        if (automatic && ClipboardBridge.isEcho(text)) {
            Log.i(TAG, "sendClip($source): echo of Mac clip, dropped")
            return
        }
        val msg = Message.clip(store.deviceId, text, source)
            ?: run { Log.i(TAG, "sendClip($source): over size cap, dropped"); return }
        if (ble?.isSubscribed == true) {
            val ok = sendMessage(msg)
            Log.i(TAG, "sendClip($source): ${text.length} chars, sent=$ok")
        } else {
            Log.i(TAG, "sendClip($source): Mac not subscribed, queued")
            pendingClip = msg
        }
        if (automatic) SyncState.update { it.copy(lastEvent = "Clipboard to Mac (${text.length} chars)") }
    }

    private fun sendMessage(msg: Message): Boolean {
        val pairing = store.load() ?: return false
        val envelope = Crypto.seal(pairing.keys.foldToMac, msg.toBytes())
        val b = ble ?: return false
        b.send(envelope)
        SyncState.update { it.copy(lastEvent = "Sent ${msg.t}") }
        return true
    }

    private fun helloMessage(): Message {
        val name = Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
        return Message.hello(store.deviceId, name, BuildConfig.VERSION_NAME).apply {
            body.put("macHandoff", true).put("macHandoffIconBytes", MacHandoffMessages.ICON_MAX_BYTES)
                .put(TransferWire.CAPABILITY, true)
                .put(TransferWire.FILE_CLIPBOARD_CAPABILITY, true)
        }
    }

    // ---- BleGattServer.Listener (BLE thread) ----

    override fun onSubscribed() {
        subscriptionGeneration++
        sendMessage(helloMessage())
        pendingClip?.let { msg ->
            pendingClip = null
            if (System.currentTimeMillis() - msg.ts < PENDING_MAX_AGE_MS) sendMessage(msg)
        }
        callMirror?.resendCurrent()
        hotspot?.resendCurrent()
        handoff?.onSubscribed()
        NotifListener.resendLive()
    }

    override fun onControlFrame(sealed: ByteArray) = ScreenSessions.onControlFrame(sealed)

    override fun onEnvelope(envelope: ByteArray) {
        val pairing = store.load() ?: return
        val plain = Crypto.open(pairing.keys.macToFold, envelope)
        if (plain == null) {
            Log.w(TAG, "dropping envelope that failed to decrypt (${envelope.size} bytes)")
            return
        }
        val msg = Message.parse(plain) ?: return
        if (!dedup.accept(msg.id, msg.ts, System.currentTimeMillis())) return
        when (msg.t) {
            Message.T_HELLO -> {
                val supportsTransfers = msg.body.optBoolean(TransferWire.CAPABILITY, false)
                val supportsFileClipboard = msg.body.optBoolean(TransferWire.FILE_CLIPBOARD_CAPABILITY, false)
                main.post { if (ble?.isSubscribed == true) {
                    transferManager.setSupported(supportsTransfers)
                    transferManager.setFileClipboardSupported(supportsTransfers && supportsFileClipboard)
                } }
                store.updateMacName(msg.body.optString("name"))
                SyncState.update { it.copy(lastEvent = "Hello from ${msg.body.optString("name")}") }
            }
            FilesWire.STATE -> if (msg.from == pairing.macDeviceId) MacFiles.onState(this, msg.from, msg.body.optBoolean("on"))
            FilesWire.OFFER -> {
                if (msg.from != pairing.macDeviceId ||
                    kotlin.math.abs(System.currentTimeMillis().toDouble() - msg.ts) > TransferWire.IDLE_MS) return
                MacFiles.onOffer(msg.body, pairing.keys)
            }
            TransferWire.OFFER -> {
                if (msg.from != pairing.macDeviceId ||
                    kotlin.math.abs(System.currentTimeMillis().toDouble() - msg.ts) > TransferWire.IDLE_MS) return
                val revision = transferManager.currentRevision
                main.post { transferManager.onOffer(msg.body, pairing.keys, revision) }
            }
            TransferWire.CANCEL -> main.post {
                transferManager.cancel(msg.body.optString("id"), msg.body.optBoolean("busy"))
            }
            Message.T_CLIP -> {
                val text = msg.body.optString("text")
                if (text.isNotEmpty()) {
                    transferManager.clipboardChanged()
                    ClipboardBridge.applyReceived(this, text)
                    sendMessage(Message.ack(store.deviceId, msg.id))
                    SyncState.update { it.copy(lastEvent = "Clipboard from Mac (${text.length} chars)") }
                }
            }
            Message.T_NOTIF_DISMISS -> {
                // The Mac dismissed a mirrored notification: clear it here (no-op without listener access).
                NotifListener.cancelFromMac(msg.body.optString("key"))
            }
            Message.T_LIVE_ACTION -> {
                // A live card's button (e.g. Pause, Lap, Stop) pressed on the Mac.
                val a = LiveMessages.parseAction(msg.body)
                if (a == null) Log.i(TAG, "live_action: bad key or index, ignored")
                else NotifListener.liveActionFromMac(a.first, a.second)
            }
            Message.T_NOTIF_REPLY -> {
                // Quick reply typed on the Mac: fill the notification's RemoteInput and fire its action.
                val reply = NotifMessages.parseReply(msg.body)
                if (reply == null) Log.i(TAG, "notif_reply: empty key or text, ignored")
                else NotifListener.replyFromMac(reply.first, reply.second)
            }
            ScreenProto.T_SCREEN_START -> ScreenSessions.onStartFromMac(this, msg.body, pairing.keys)
            ScreenProto.T_SCREEN_STOP -> ScreenSessions.onStopFromMac(msg.body)
            Message.T_CALL_ACTION -> {
                // Answer/decline/hang up pressed on the Mac.
                val action = CallMessages.parseAction(msg.body)
                val mirror = callMirror
                when {
                    action == null -> Log.i(TAG, "call_action: bad id or action, ignored")
                    mirror == null -> Log.i(TAG, "call_action: call mirroring not running")
                    else -> mirror.onAction(action.first, action.second)
                }
            }
            Message.T_MAC_BATTERY -> {
                if (msg.from != pairing.macDeviceId) return
                val report = MacBatteryMessages.parse(msg.body)
                if (report == null && !MacBatteryMessages.isOff(msg.body)) {
                    Log.i(TAG, "mac_battery: bad body, ignored")
                    return
                }
                main.post {
                    MacBatteryWidget.onReport(applicationContext, report) { marked, error ->
                        val body = MacBatteryMessages.state(marked, error)
                        if (ble?.isSubscribed == true) sendMessage(Message.new(Message.T_MAC_BATTERY_STATE, store.deviceId, body))
                    }
                }
            }
            Message.T_HOTSPOT -> {
                // Instant hotspot on/off from the Mac (only over this encrypted link).
                val on = HotspotMessages.parseRequest(msg.body)
                val h = hotspot
                when {
                    on == null -> Log.i(TAG, "hotspot: bad body, ignored")
                    h == null -> Log.i(TAG, "hotspot: not running")
                    else -> {
                        Log.i(TAG, "hotspot: Mac asked on=$on")
                        h.onRequest(on)
                    }
                }
            }
            AudioOffer.T_AUDIO_OFFER -> {
                // The Mac listens for this call's audio (only sent over this encrypted link).
                val offer = AudioOffer.parse(msg.body)
                val link = callAudio
                when {
                    offer == null -> Log.i(TAG, "audio_offer: bad body, ignored")
                    link == null -> Log.i(TAG, "audio_offer: not running")
                    else -> link.onOffer(offer)
                }
            }
            MacHandoffMessages.OFFER -> main.post {
                MacHandoffInbox.receiveOffer(applicationContext, msg.body)
            }
            MacHandoffMessages.TARGET -> main.post { MacHandoffInbox.receiveTarget(msg.body) }
            HandoffLogic.T_HANDOFF_OPEN -> {
                // The Mac's Handoff Dock icon was clicked: deep read and answer handoff_target.
                val pkg = HandoffLogic.parseOpen(msg.body)
                val w = handoff
                when {
                    pkg == null -> Log.i(TAG, "handoff_open: no pkg, ignored")
                    w == null -> Log.i(TAG, "handoff_open: not running")
                    else -> w.onOpen(pkg)
                }
            }
            HandoffLogic.T_HANDOFF_ICON_REQ -> {
                // The Mac lacks the icon for the app in its Dock tile: send it once.
                val pkg = HandoffLogic.parseOpen(msg.body)
                val w = handoff
                if (pkg != null && w != null) w.onIconRequest(pkg)
            }
            Message.T_ACK, Message.T_PING -> Unit
            else -> Unit // unknown types are ignored (forward compatibility)
        }
    }

    // ---- UI helpers ----


    private fun buildNotification(status: SyncState.Status): Notification {
        val macName = store.macName?.takeIf { it.isNotBlank() } ?: getString(R.string.mac_default_name)
        val text = when (status.ble) {
            SyncState.Ble.SUBSCRIBED -> getString(R.string.notif_connected, macName)
            SyncState.Ble.CONNECTED -> getString(R.string.notif_connecting, macName)
            SyncState.Ble.BLUETOOTH_OFF -> getString(R.string.notif_bt_off)
            SyncState.Ble.ERROR -> status.detail ?: getString(R.string.notif_error)
            else -> getString(R.string.notif_waiting, macName)
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, FoldSyncApp.CHANNEL_SYNC)
            .setSmallIcon(R.drawable.ic_sync)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(open)
            .build()
    }
}
