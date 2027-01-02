package io.github.andrewhnn.foldsync.watch.unlock

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.util.Log
import io.github.andrewhnn.foldsync.watch.BatterySend
import io.github.andrewhnn.foldsync.watch.MainActivity
import io.github.andrewhnn.foldsync.watch.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.SecureRandom
import java.util.UUID

/** What the app shows. */
data class UnlockState(
    val running: Boolean = false,
    val paired: Boolean = false,
    /** The Mac asks to be unlocked. */
    val asking: Boolean = false,
    /** Lock Mac works right now. */
    val canLock: Boolean = false,
    val pairing: Boolean = false,
    val code: String? = null,
    val codeConfirmed: Boolean = false,
    /** Pairing was asked for, but the watch has no PIN or pattern. */
    val needsScreenLock: Boolean = false,
)

/**
 * GATT server the Mac connects to. It advertises while the watch is unlocked, because a locked watch could only
 * refuse, and does nothing else until the Mac connects. All state lives on the main thread; Bluetooth callbacks are posted there.
 */
@SuppressLint("MissingPermission") // started only once the Bluetooth permissions are granted
class UnlockService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val mac by lazy { PairedMac(this) }
    private val bluetooth by lazy { getSystemService(BluetoothManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val wakeLock by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "foldsync:unlock-answer") }

    private var server: BluetoothGattServer? = null
    private var reply: BluetoothGattCharacteristic? = null
    private var advertising = false

    /** The one conversation at a time. */
    private var peer: BluetoothDevice? = null
    private var subscribed: BluetoothDevice? = null
    private var question: Wire.Request.Challenge? = null
    private var sessionNonce: ByteArray? = null
    private var pairKey: ByteArray? = null
    private var pairNonce: ByteArray? = null

    private val endPairing = Runnable { setPairing(false) }

    private val adapterState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                BluetoothAdapter.STATE_ON -> open()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> close()
            }
        }
    }

    private val lockState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshAdvertising()
    }

    /** The battery for the phone. This broadcast only reaches a running app, and comes often. */
    private val batteryState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = BatterySend.send(context, onlyChanged = true)
    }

    /** In case a broadcast is missed. Doesn't wake the watch. */
    private val checkLockState = object : Runnable {
        override fun run() {
            refreshAdvertising()
            main.postDelayed(this, LOCK_CHECK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        notifications.createNotificationChannel(NotificationChannel(QUIET, "Mac unlock running", NotificationManager.IMPORTANCE_MIN))
        notifications.createNotificationChannel(
            NotificationChannel(ASK, "Mac unlock requests", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        registerReceiver(adapterState, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        registerReceiver(
            lockState,
            IntentFilter(Intent.ACTION_USER_PRESENT).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
        )
        registerReceiver(batteryState, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        main.postDelayed(checkLockState, LOCK_CHECK_MS)
        update { it.copy(running = true, paired = mac.key != null) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = Notification.Builder(this, QUIET)
            .setSmallIcon(R.drawable.ic_unlock)
            .setContentTitle("Ready to unlock your Mac")
            .setContentIntent(openApp())
            .setOngoing(true)
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        open()
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        unregisterReceiver(adapterState)
        unregisterReceiver(lockState)
        unregisterReceiver(batteryState)
        main.removeCallbacksAndMessages(null)
        close()
        state.value = UnlockState(paired = mac.key != null)
        super.onDestroy()
    }

    // region Bluetooth

    private fun open() {
        val adapter = bluetooth.adapter ?: return
        if (!adapter.isEnabled) return
        if (server == null) {
            val opened = bluetooth.openGattServer(this, callback) ?: return
            val replyCharacteristic = BluetoothGattCharacteristic(
                UUID.fromString(Wire.REPLY), BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0,
            ).apply { addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE)) }
            val service = BluetoothGattService(UUID.fromString(Wire.SERVICE), BluetoothGattService.SERVICE_TYPE_PRIMARY)
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    UUID.fromString(Wire.REQUEST), BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE,
                ),
            )
            service.addCharacteristic(replyCharacteristic)
            server = opened
            reply = replyCharacteristic
            opened.addService(service) // advertising starts once it is there
        } else {
            advertise()
        }
    }

    private fun close() {
        if (advertising) runCatching { bluetooth.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiser) }
        advertising = false
        runCatching { server?.close() }
        server = null
        reply = null
        disconnected()
    }

    /** About four packets a second, so the Mac finds the watch quickly; more while the pairing screen is open. */
    private fun advertise() {
        val advertiserService = bluetooth.adapter?.bluetoothLeAdvertiser ?: return
        if (advertising) advertiserService.stopAdvertising(advertiser)
        advertising = shouldAdvertise()
        Log.i(TAG, if (advertising) "advertising" else "not advertising: the watch is locked")
        if (!advertising) return
        advertiserService.startAdvertising(
            AdvertiseSettings.Builder()
                .setAdvertiseMode(if (state.value.pairing) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY else AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(true)
                .build(),
            AdvertiseData.Builder().addServiceUuid(ParcelUuid.fromString(Wire.SERVICE)).build(),
            advertiser,
        )
    }

    private fun shouldAdvertise() = state.value.pairing || !getSystemService(KeyguardManager::class.java).isDeviceLocked

    private fun refreshAdvertising() {
        if (server != null && advertising != shouldAdvertise()) advertise()
    }

    private val advertiser = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            Log.w(TAG, "advertising failed: $errorCode")
            if (errorCode != ADVERTISE_FAILED_ALREADY_STARTED) advertising = false // the next check tries again
        }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            main.post { if (server != null) advertise() }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            // Without this a dozing watch can take longer to answer than the Mac waits.
            if (newState == BluetoothProfile.STATE_CONNECTED) wakeLock.acquire(10_000)
            main.post {
                if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (device == subscribed) subscribed = null
                    if (device == peer) disconnected()
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            val ok = !preparedWrite && offset == 0 // every message fits one write
            if (responseNeeded) {
                server?.sendResponse(device, requestId, if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
            }
            if (!ok) return
            wakeLock.acquire(5_000)
            main.post { received(device, value) }
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            main.post { subscribed = if (value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) device else null }
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }
    }

    private fun refuse(why: Wire.Refusal) {
        Log.i(TAG, "refused: $why")
        send(Wire.refused(why))
    }

    private fun send(data: ByteArray) {
        val device = peer ?: return
        val characteristic = reply ?: return
        if (device == subscribed) server?.notifyCharacteristicChanged(device, characteristic, false, data)
    }

    private fun disconnected() {
        peer = null
        sessionNonce = null
        dismissQuestion()
        update { it.copy(canLock = false) }
        if (state.value.code != null) setPairing(false)
        pairKey = null
        pairNonce = null
    }

    // endregion
    // region Conversation

    private fun received(device: BluetoothDevice, data: ByteArray) {
        // A stranger must not be able to take over a question or a session that is under way.
        if (peer != null && peer != device && (question != null || sessionNonce != null || state.value.code != null)) return
        peer = device
        when (val request = Wire.parse(data)) {
            is Wire.Request.PairHello -> pairHello(request)
            is Wire.Request.PairNonce -> pairNonce(request)
            is Wire.Request.Challenge -> {
                val refusal = refusal { Wire.verifyChallenge(request, it) }
                if (refusal != null) refuse(refusal) else ask(request)
            }
            is Wire.Request.Attach -> {
                val refusal = refusal { Wire.verifyAttach(request, it) }
                if (refusal != null) refuse(refusal) else if (say(Wire.Statement.ATTACHED, request.nonce)) attached(request.nonce)
            }
            null -> refuse(Wire.Refusal.FAILED)
        }
        refreshAdvertising() // it may have locked since the last check
    }

    private fun refusal(verified: (ByteArray) -> Boolean): Wire.Refusal? {
        val key = mac.key ?: return Wire.Refusal.NOT_PAIRED
        val keyguard = getSystemService(KeyguardManager::class.java)
        return when {
            !verified(key) -> Wire.Refusal.BAD_SIGNATURE
            !keyguard.isDeviceSecure -> Wire.Refusal.NO_SCREEN_LOCK
            keyguard.isDeviceLocked -> Wire.Refusal.WATCH_LOCKED
            else -> null
        }
    }

    /** Signs and sends. The Keystore has the last word on whether the watch is unlocked. */
    private fun say(statement: Wire.Statement, nonce: ByteArray): Boolean {
        val signature = mac.key?.let { WatchKey.sign(statement.bytes(nonce, it)) }
        if (signature == null) refuse(Wire.Refusal.WATCH_LOCKED) else send(statement.reply(signature))
        return signature != null
    }

    private fun attached(nonce: ByteArray) {
        sessionNonce = nonce
        update { it.copy(canLock = true) }
    }

    /** A notification that stays until it is answered or the Mac takes the question back by disconnecting. */
    private fun ask(challenge: Wire.Request.Challenge) {
        question = challenge
        sessionNonce = null
        update { it.copy(asking = true, canLock = false) }
        val notification = Notification.Builder(this, ASK)
            .setSmallIcon(R.drawable.ic_unlock)
            .setContentTitle("Mac is locked")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action("Unlock", true))
            .addAction(action("Not now", false))
            .extend(Notification.WearableExtender().setContentAction(0)) // Unlock right on the card
            .build()
        notifications.notify(ASK_ID, notification)
    }

    fun answer(yes: Boolean) {
        val challenge = question ?: return
        dismissQuestion()
        if (!yes) return refuse(Wire.Refusal.DECLINED)
        if (say(Wire.Statement.UNLOCK, challenge.nonce)) attached(challenge.nonce)
    }

    private fun dismissQuestion() {
        question = null
        notifications.cancel(ASK_ID)
        update { it.copy(asking = false) }
    }

    /** False if there is no line to an unlocked Mac. */
    fun lockMac(): Boolean = peer != null && peer == subscribed && sessionNonce?.let { say(Wire.Statement.LOCK, it) } == true

    // endregion
    // region Pairing

    fun setPairing(on: Boolean) {
        val blocked = on && !getSystemService(KeyguardManager::class.java).isDeviceSecure
        update { it.copy(needsScreenLock = blocked) }
        if (blocked || state.value.pairing == on) return
        pairKey = null
        pairNonce = null
        update { it.copy(pairing = on, code = null, codeConfirmed = false) }
        main.removeCallbacks(endPairing)
        if (on) main.postDelayed(endPairing, PAIRING_MS)
        if (server != null) advertise()
    }

    private fun pairHello(request: Wire.Request.PairHello) {
        // First, so the Mac can say so: without a screen lock the pairing mode doesn't open.
        if (!getSystemService(KeyguardManager::class.java).isDeviceSecure) return refuse(Wire.Refusal.NO_SCREEN_LOCK)
        if (!state.value.pairing || pairKey != null) return refuse(Wire.Refusal.PAIRING_CLOSED)
        val valid = runCatching { Wire.decodeKey(request.macKey) }.isSuccess
        val watchKey = runCatching { WatchKey.publicKey() }.onFailure { Log.w(TAG, "no key", it) }.getOrNull()
        if (!valid || watchKey == null) return refuse(Wire.Refusal.FAILED)
        val nonce = ByteArray(Wire.NONCE).also(SecureRandom()::nextBytes)
        pairKey = request.macKey
        pairNonce = nonce
        send(Wire.pairCommit(watchKey, Wire.commitment(watchKey, request.macKey, nonce)))
    }

    private fun pairNonce(request: Wire.Request.PairNonce) {
        val key = pairKey
        val nonce = pairNonce
        if (key == null || nonce == null || state.value.code != null) return refuse(Wire.Refusal.PAIRING_CLOSED)
        send(Wire.pairReveal(nonce))
        // The Mac shows its code for 60 s, however long pairing has been open here.
        main.removeCallbacks(endPairing)
        main.postDelayed(endPairing, CODE_MS)
        update { it.copy(code = Wire.code(WatchKey.publicKey(), key, request.nonce, nonce)) }
    }

    /** The wearer says the codes match. */
    fun confirmCode() {
        val key = pairKey ?: return
        if (state.value.code == null) return
        mac.key = key
        send(Wire.pairConfirmed())
        update { it.copy(paired = true, codeConfirmed = true) }
    }

    // endregion

    private fun action(title: String, yes: Boolean): Notification.Action {
        val intent = Intent(this, AnswerReceiver::class.java).putExtra("yes", yes)
        val pending = PendingIntent.getBroadcast(this, if (yes) 1 else 2, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null, title, pending)
            .setAuthenticationRequired(yes)
            .extend(Notification.Action.WearableExtender().setHintDisplayActionInline(true))
            .build()
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    companion object {
        private const val TAG = "FoldSyncUnlock"
        private const val QUIET = "running"
        private const val ASK = "ask"
        private const val ASK_ID = 2
        private const val LOCK_CHECK_MS = 15_000L
        private const val PAIRING_MS = 120_000L
        private const val CODE_MS = 60_000L
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val PERMISSIONS = arrayOf(
            android.Manifest.permission.BLUETOOTH_ADVERTISE,
            android.Manifest.permission.BLUETOOTH_CONNECT,
            android.Manifest.permission.POST_NOTIFICATIONS,
        )

        private val state = MutableStateFlow(UnlockState())
        val current: StateFlow<UnlockState> get() = state
        private fun update(change: (UnlockState) -> UnlockState) { state.value = change(state.value) }

        var instance: UnlockService? = null
            private set

        /** False if a Bluetooth permission is missing. */
        fun start(context: Context): Boolean {
            if (PERMISSIONS.take(2).any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) return false
            context.startForegroundService(Intent(context, UnlockService::class.java))
            return true
        }
    }
}

class AnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        UnlockService.instance?.answer(intent.getBooleanExtra("yes", false))
    }
}

/** Starts again after a restart or an update, once a Mac is paired. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        BatterySend.schedule(context)
        if (PairedMac(context).key != null) UnlockService.start(context)
    }
}
