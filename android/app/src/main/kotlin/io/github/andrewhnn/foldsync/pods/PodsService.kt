package io.github.andrewhnn.foldsync.pods

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import io.github.andrewhnn.foldsync.FoldSyncApp
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.notif.QuietNotices
import io.github.andrewhnn.foldsync.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach

/**
 * Runs while AirPods Max are connected to the phone: noise control, pause and play by ear detection, and their battery
 * for the phone's widget. Needs no Mac and no pairing with one. Its notification carries the noise control buttons.
 */
@SuppressLint("MissingPermission") // canRun checks BLUETOOTH_CONNECT
class PodsService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var ear: EarPause
    private lateinit var sound: SoundPlan
    private lateinit var prefs: PodsPrefs
    private lateinit var audio: AudioManager
    private var device: BluetoothDevice? = null
    private var link: PodsLink? = null
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = PodsPrefs(this)
        ear = EarPause(prefs.pausedAt) { prefs.pausedAt = it }
        sound = SoundPlan(prefs.soundMoved) { prefs.soundMoved = it }
        audio = getSystemService(AudioManager::class.java)
        PodsBattery.onShizuku = { if (soundFailed) move(sound.again()) }
        foreground = try {
            startForeground(ID, notification(PodsState.status.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            true
        } catch (e: Exception) {
            Log.w(TAG, "can't run in the foreground", e)
            false
        }
        QuietNotices.apply(this)
        ContextCompat.registerReceiver(
            this, disconnects,
            IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED).apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(ACTION_ACTIVE_CHANGED)
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
        audio.registerAudioPlaybackCallback(playback, main)
        merge(PodsState.status.drop(1), QuietNotices.postAgain.map { PodsState.status.value }).onEach {
            if (device != null) getSystemService(NotificationManager::class.java).notify(ID, notification(it))
        }.launchIn(scope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foreground || !canRun(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_MODE) NoiseMode.of(intent.getIntExtra(EXTRA_MODE, 0))?.let(::setMode)
        if (intent?.action == ACTION_SOUND) move(sound.lookAgain(prefs.soundToPhone, sentByAndroid = false))
        if (device == null) {
            val found = connectedAirPods(this)
            if (found == null) {
                stopSelf()
                return START_NOT_STICKY
            }
            attach(found)
        }
        // Switched off in the card: take the value out again. Switched on: write what we know.
        showBattery()
        keepPage.run()
        return START_STICKY
    }

    override fun onDestroy() {
        PodsBattery.onShizuku = null
        // Bridge was switched off while the sound is on the phone: leave nothing behind.
        val d = device
        if (d != null && prefs.soundMoved && !prefs.enabled && PodsLink.isConnected(d)) {
            PodsBattery.moveSound(this, d.address, toAirPods = true) {}
        }
        detach()
        PodsState.update { if (it.link == PodsState.Link.UNSUPPORTED) it else PodsState.Status() }
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(disconnects) }
        audio.unregisterAudioPlaybackCallback(playback)
        super.onDestroy()
    }

    private fun attach(d: BluetoothDevice) {
        device = d
        attachedAt = SystemClock.elapsedRealtime()
        sentBack = 0
        PodsState.update { PodsState.Status(link = PodsState.Link.CONNECTING, address = d.address, name = d.alias ?: d.name) }
        lateinit var l: PodsLink
        // Events of a link that was replaced or closed are dropped.
        l = PodsLink(
            d,
            onEvent = { e -> main.post { if (link === l) onEvent(e) } },
            onReady = { ok -> main.post { if (link === l) onReady(ok) } },
        )
        link = l
        // After a process death: something may have started to play meanwhile.
        if (audio.isMusicActive) ear.onMediaPlaying(SystemClock.elapsedRealtime())
        l.start()
    }

    private fun detach() {
        link?.close()
        link = null
        device = null
        main.removeCallbacks(unconfirmed)
        main.removeCallbacks(stale)
        main.removeCallbacks(keepPage)
        main.removeCallbacks(toPhone)
        main.removeCallbacks(play)
        otherActive = null
        soundFailed = false
        ear.reset()
        sound.reset()
        PodsBattery.clear(this)
    }

    /** The next connected AirPods Max, or the end. */
    private fun attachNext(except: BluetoothDevice? = null) {
        val next = connectedAirPods(this, except)
        if (next != null) attach(next) else stopSelf()
    }

    /** The channel stayed closed, so the last battery level is only a memory. */
    private val stale = Runnable {
        PodsState.update { it.copy(battery = null, charging = false) }
        PodsBattery.clear(this)
    }

    private fun onReady(ok: Boolean) {
        main.removeCallbacks(unconfirmed)
        if (!ok && PodsState.status.value.battery != null && !main.hasCallbacks(stale)) main.postDelayed(stale, STALE_MS)
        // Ready for commands once the model is known.
        if (!ok) PodsState.update {
            it.copy(link = PodsState.Link.FAILED, mode = null, asked = null, unconfirmed = null, worn = null)
        }
    }

    private fun onEvent(e: PodsEvent) {
        when (e) {
            is PodsEvent.Model -> {
                device?.let { prefs.setModel(it.address, e.number) }
                if (Aap.isMax(e.number)) {
                    PodsState.update { it.copy(link = PodsState.Link.READY) }
                    keepPage.restart()
                } else {
                    Log.i(TAG, "model ${e.number} is not supported yet")
                    PodsState.update { PodsState.Status(link = PodsState.Link.UNSUPPORTED, name = it.name) }
                    detach()
                    attachNext()
                }
            }
            is PodsEvent.Mode -> {
                val asked = PodsState.status.value.asked
                if (asked == null || asked == e.mode) main.removeCallbacks(unconfirmed)
                PodsState.update {
                    it.copy(mode = e.mode, asked = it.asked.takeIf { a -> a != e.mode }, unconfirmed = null)
                }
            }
            is PodsEvent.Battery -> {
                main.removeCallbacks(stale)
                // A new level is also a good moment to look at the page entry: it comes now and then, for hours.
                if (e.level != PodsState.status.value.battery) keepPage.run()
                PodsState.update { it.copy(battery = e.level, charging = e.charging) }
                showBattery()
            }
            is PodsEvent.Worn -> {
                PodsState.update { it.copy(worn = e.worn) }
                val action = ear.onWorn(
                    e.worn, SystemClock.elapsedRealtime(),
                    // Going on: whatever plays on the speaker keeps the floor too.
                    playing = if (e.worn) audio.isMusicActive else playsOnAirPods(),
                    free = audio.mode == AudioManager.MODE_NORMAL, enabled = prefs.earPause,
                )
                val move = sound.onWorn(e.worn, prefs.soundToPhone)
                Log.i(TAG, "worn=${e.worn} action=$action sound=$move")
                if (!e.worn) main.removeCallbacks(play)
                if (action == EarPause.Action.PAUSE) mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
                val resume = action == EarPause.Action.PLAY
                move(move, resume)
            }
        }
    }

    /** [resume]: play once the sound is on the AirPods. */
    private fun move(action: SoundPlan.Action, resume: Boolean = false) {
        when (action) {
            SoundPlan.Action.TO_PHONE -> {
                main.removeCallbacks(toPhone)
                main.postDelayed(toPhone, SETTLE_MS)
            }
            SoundPlan.Action.TO_AIRPODS ->
                if (main.hasCallbacks(toPhone)) {
                    // Only lifted for a moment: the sound never left.
                    main.removeCallbacks(toPhone)
                    sound.isBack()
                    if (resume) playSoon()
                } else {
                    val address = device?.address ?: return
                    PodsBattery.moveSound(this, address, toAirPods = true) { result ->
                        if (device?.address != address) return@moveSound
                        soundFailed = result.startsWith("error")
                        if (!soundFailed) sound.isBack()
                        if (resume && PodsState.status.value.worn == true) playSoon()
                    }
                }
            SoundPlan.Action.NONE -> if (resume) playSoon()
        }
    }

    /** The last move failed; Shizuku coming back tries again. */
    private var soundFailed = false

    private val toPhone = Runnable {
        val address = device?.address ?: return@Runnable
        PodsBattery.moveSound(this, address, toAirPods = false) { result ->
            if (device?.address != address) return@moveSound
            soundFailed = result.startsWith("error")
            if (result == "elsewhere") sound.wasElsewhere()
        }
    }

    /** The Bluetooth device that had the media before, if it was another one. */
    private var otherActive: BluetoothDevice? = null
    private var attachedAt = 0L

    /** How often Android sent the media back to the AirPods by itself. Bridge gives up rather than fight over it. */
    private var sentBack = 0

    /**
     * The media now goes to [now]. When that is the AirPods, Android may have done it by itself: just after they
     * connected, or because the other device went away. Otherwise the owner picked them, and that stays.
     */
    private fun onActive(now: BluetoothDevice?) {
        if (now == null) return
        if (now != device) {
            otherActive = now
            return
        }
        val fresh = SystemClock.elapsedRealtime() - attachedAt < CONNECTING_MS
        val fallback = otherActive?.let { !PodsLink.isConnected(it) } == true
        otherActive = null
        // Bringing it back ourselves is no news either.
        if ((fresh || fallback) && sentBack++ < 3) move(sound.lookAgain(prefs.soundToPhone, sentByAndroid = true))
    }

    /** Plays once the sound goes to the AirPods, so that it never starts on the phone's speaker. */
    private val play = object : Runnable {
        var tries = 0
        override fun run() {
            // Music that Bridge just paused can still be fading out.
            if (!audio.isMusicActive && goesToAirPods()) mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
            else if (tries++ < 20) main.postDelayed(this, 100)
            else Log.i(TAG, "not played: something plays, or the sound is not on the AirPods")
        }
    }

    private fun playSoon() {
        main.removeCallbacks(play)
        play.tries = 0
        play.run()
    }

    private fun setMode(mode: NoiseMode) {
        if (PodsState.status.value.link != PodsState.Link.READY || link?.send(Aap.setMode(mode)) != true) return
        PodsState.update { it.copy(asked = mode, unconfirmed = null) }
        main.removeCallbacks(unconfirmed)
        main.postDelayed(unconfirmed, CONFIRM_MS)
    }

    private val unconfirmed = Runnable { PodsState.update { it.copy(asked = null, unconfirmed = it.asked) } }

    /** Google Play services puts its own page back some time after a connection, so look a few times. */
    private val keepPage = object : Runnable {
        private var looks = 0
        fun restart() {
            looks = 0
            run()
        }
        override fun run() {
            main.removeCallbacks(this)
            val address = device?.address ?: return
            if (PodsState.status.value.link != PodsState.Link.READY) return
            if (prefs.settingsPage) PodsBattery.takePage(this@PodsService, address)
            PAGE_LOOKS_S.getOrNull(looks++)?.let { main.postDelayed(this, it * 1_000L) }
        }
    }

    private fun showBattery() {
        val address = device?.address ?: return
        val s = PodsState.status.value
        val level = s.battery
        if (!prefs.widget) PodsBattery.clear(this)
        else if (level != null) PodsBattery.show(this, address, level, s.charging)
    }

    /** Media plays, and it comes out of these AirPods, not the speaker or a cast. */
    private fun playsOnAirPods(): Boolean = audio.isMusicActive && goesToAirPods()

    private fun goesToAirPods(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        val address = device?.address ?: return false
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        return audio.getAudioDevicesForAttributes(media).any {
            // The first half of the address is hidden from apps.
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP &&
                (it.address.isEmpty() || it.address.takeLast(5).equals(address.takeLast(5), ignoreCase = true))
        }
    }

    private fun mediaKey(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            val media = configs.orEmpty().any {
                it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA || it.audioAttributes.usage == AudioAttributes.USAGE_GAME
            }
            if (media && audio.isMusicActive) ear.onMediaPlaying(SystemClock.elapsedRealtime())
        }
    }

    private val disconnects = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val current = device ?: return
            if (intent.action == ACTION_ACTIVE_CHANGED) {
                onActive(intent.device())
                return
            }
            val gone = when (intent.action) {
                BluetoothDevice.ACTION_ACL_DISCONNECTED ->
                    // They can have a Low Energy connection too; that one ending changes nothing.
                    intent.device() == current && !PodsLink.isConnected(current)
                // "Disconnect" in Settings, or another device took them, ends the audio. Our own channel would keep the
                // Bluetooth link up, so let go of it.
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED ->
                    intent.device() == current &&
                        intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_DISCONNECTED
                BluetoothAdapter.ACTION_STATE_CHANGED ->
                    intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) != BluetoothAdapter.STATE_ON
                else -> false
            }
            if (gone) {
                detach()
                // While Bluetooth turns off, AirPods can still count as connected, and so can the ones just let go.
                if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) stopSelf() else attachNext(except = current)
            }
        }
    }

    private fun notification(s: PodsState.Status): Notification {
        val title = listOfNotNull(
            s.name ?: "AirPods",
            s.battery?.let { "$it%" + if (s.charging) ", charging" else "" },
        ).joinToString(" · ")
        val b = Notification.Builder(this, FoldSyncApp.CHANNEL_PODS)
            .setSmallIcon(R.drawable.ic_headphones)
            .setContentTitle(title)
            .setContentText(describe(s))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
        if (s.link == PodsState.Link.READY) {
            for (mode in NoiseMode.entries) {
                val intent = Intent(this, PodsService::class.java).setAction(ACTION_MODE).putExtra(EXTRA_MODE, mode.wire)
                val pending = PendingIntent.getService(
                    this, mode.wire, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                b.addAction(
                    Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_headphones), mode.label, pending)
                        .build(),
                )
            }
        }
        return b.build()
    }

    companion object {
        private const val TAG = "BridgePods"
        private const val ID = 7
        private const val ACTION_MODE = "io.github.andrewhnn.foldsync.pods.MODE"
        private const val EXTRA_MODE = "mode"
        private const val ACTION_SOUND = "io.github.andrewhnn.foldsync.pods.SOUND"
        /** BluetoothA2dp.ACTION_ACTIVE_DEVICE_CHANGED, hidden from apps but sent to them. */
        private const val ACTION_ACTIVE_CHANGED = "android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED"
        /** After a connection Android sends the sound to the AirPods within this time. */
        private const val CONNECTING_MS = 15_000L
        private const val CONFIRM_MS = 2_500L
        /** Lifting one side for a moment should not move the sound. */
        private const val SETTLE_MS = 1_000L
        /** Seconds between two looks at the page entry. */
        private val PAGE_LOOKS_S = intArrayOf(5, 15, 60)
        /** Long enough for a channel that dropped to come back. */
        private const val STALE_MS = 20_000L

        /** One line on noise control, for the notification and the card. */
        fun describe(s: PodsState.Status): String = when (s.link) {
            PodsState.Link.NONE -> "Not connected"
            PodsState.Link.CONNECTING -> "Connecting…"
            PodsState.Link.FAILED -> "No control connection. Trying again."
            PodsState.Link.UNSUPPORTED -> "These AirPods aren't supported yet"
            PodsState.Link.READY -> when {
                s.asked != null -> "Switching to ${s.asked.label}…"
                s.unconfirmed != null -> "The AirPods didn't confirm ${s.unconfirmed.label}"
                s.mode != null -> s.mode.label
                else -> "Connected"
            }
        }

        private fun Intent.device(): BluetoothDevice? =
            IntentCompat.getParcelableExtra(this, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

        private fun canRun(context: Context) =
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                PodsPrefs(context).enabled

        private fun bonded(context: Context): List<BluetoothDevice> =
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) emptyList()
            else context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
                .filter(PodsLink::looksLikeAirPods)

        private fun connected(context: Context) = bonded(context).filter(PodsLink::isConnected)

        /** Leaves out models that said they are something else than AirPods Max. */
        private fun connectedAirPods(context: Context, except: BluetoothDevice? = null): BluetoothDevice? {
            val prefs = PodsPrefs(context)
            return connected(context).firstOrNull { d -> d != except && prefs.model(d.address)?.let(Aap::isMax) != false }
        }

        /** AirPods are paired with this phone, so the card is worth showing. */
        fun hasAirPods(context: Context): Boolean = bonded(context).isNotEmpty()

        /** Starts for AirPods that are connected now. Otherwise tidies up after a process that died. */
        fun startIfConnected(context: Context) {
            givePageBackIfOff(context)
            if (canRun(context) && connectedAirPods(context) != null) {
                launch(context, Intent(context, PodsService::class.java))
                return
            }
            val other = connected(context).firstOrNull { d -> PodsPrefs(context).model(d.address)?.let(Aap::isMax) == false }
            PodsState.update {
                if (other == null) PodsState.Status()
                else PodsState.Status(link = PodsState.Link.UNSUPPORTED, name = other.alias ?: other.name)
            }
            PodsPrefs(context).pausedAt = null
            PodsPrefs(context).soundMoved = false
            PodsBattery.clear(context)
        }

        /** Also when Bridge was switched off while the AirPods were away, or while Shizuku was. */
        private fun givePageBackIfOff(context: Context) {
            val prefs = PodsPrefs(context)
            if (prefs.enabled && prefs.settingsPage) return
            PodsBattery.giveBackPage(context, connected(context).firstOrNull { d -> prefs.model(d.address)?.let(Aap::isMax) == true }?.address)
        }

        /** After a change in the card. */
        fun settingsChanged(context: Context) {
            if (PodsPrefs(context).enabled) startIfConnected(context)
            else {
                context.stopService(Intent(context, PodsService::class.java))
                givePageBackIfOff(context)
            }
        }

        /** The owner switched "sound on the phone" in the card. */
        fun soundChanged(context: Context) {
            if (canRun(context) && connectedAirPods(context) != null) {
                launch(context, Intent(context, PodsService::class.java).setAction(ACTION_SOUND))
            }
        }

        fun setMode(context: Context, mode: NoiseMode) =
            launch(context, Intent(context, PodsService::class.java).setAction(ACTION_MODE).putExtra(EXTRA_MODE, mode.wire))

        private fun launch(context: Context, intent: Intent) {
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "start refused: ${e.message}")
            }
        }
    }

    /**
     * AirPods connected to or left the phone. Android lets these broadcasts start a foreground service. During a first
     * pairing ACL_CONNECTED comes before the bond; the audio connection that follows comes after it.
     */
    class ConnectReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> {}
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED ->
                    if (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED) return
                else -> return
            }
            val device = intent.device() ?: return
            if (!PodsLink.looksLikeAirPods(device)) return
            startIfConnected(context)
            // Removing the battery value goes through Shizuku, which needs this process awake a little longer.
            if (intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED && PodsPrefs(context).batteryLeft.isNotEmpty()) {
                val pending = goAsync()
                Handler(Looper.getMainLooper()).postDelayed({ pending.finish() }, 8_000)
            }
        }
    }
}
