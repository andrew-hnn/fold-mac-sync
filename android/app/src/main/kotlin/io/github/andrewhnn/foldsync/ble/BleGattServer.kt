package io.github.andrewhnn.foldsync.ble

import android.annotation.SuppressLint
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
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import io.github.andrewhnn.foldsync.protocol.Chunker
import io.github.andrewhnn.foldsync.protocol.Reassembler
import io.github.andrewhnn.foldsync.service.SyncState
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * GATT server (peripheral) from docs/protocol.md "BLE transport". All state lives on one
 * HandlerThread; binder callbacks are posted onto it. Callers must hold BLUETOOTH_CONNECT and
 * BLUETOOTH_ADVERTISE (SyncService checks before creating this).
 */
@SuppressLint("MissingPermission")
class BleGattServer(context: Context, private val listener: Listener) {

    interface Listener {
        /** The Mac enabled notifications on tx: we can send now (hello first). Called on the BLE thread. */
        fun onSubscribed()

        /** A complete, still-encrypted envelope arrived on rx. Called on the BLE thread. */
        fun onEnvelope(envelope: ByteArray)

        /** One sealed Universal Control frame written to ctl (no chunking). Called on the BLE thread, in order. */
        fun onControlFrame(sealed: ByteArray) {}
    }

    companion object {
        private const val TAG = "FoldSyncBle"
        val SERVICE_UUID: UUID = UUID.fromString("6b0f0001-5f2e-4d4c-9a51-46d0c0a51a00")
        val RX_UUID: UUID = UUID.fromString("6b0f0002-5f2e-4d4c-9a51-46d0c0a51a00")
        val TX_UUID: UUID = UUID.fromString("6b0f0003-5f2e-4d4c-9a51-46d0c0a51a00")
        /** Universal Control frames over Bluetooth: Mac writes without response, Fold notifies. */
        val CTL_UUID: UUID = UUID.fromString("6b0f0004-5f2e-4d4c-9a51-46d0c0a51a00")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val DEFAULT_MTU = 23
        private const val ATT_HEADER = 3
        private const val MAX_ATTR_LEN = 512 // Android rejects longer notification values
        private const val MAX_NOTIFY_RETRIES = 50
        private const val RETRY_DELAY_MS = 20L
    }

    /** [seq] < 0: a control frame on ctl (one notification, no chunks). */
    private class Pending(val device: BluetoothDevice, val seq: Int, val chunk: ByteArray)

    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(BluetoothManager::class.java)
    private val thread = HandlerThread("foldsync-ble").apply { start() }
    private val handler = Handler(thread.looper)

    private var server: BluetoothGattServer? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var ctl: BluetoothGattCharacteristic? = null
    /** The peer also subscribed to ctl (a Mac that can run Universal Control over Bluetooth). */
    @Volatile private var ctlAddr: String? = null
    private val ctlSubscribed: Boolean get() = peer?.address?.let { it == ctlAddr } == true
    val canSendControl: Boolean get() = ctlSubscribed
    private var advertising = false
    private var started = false

    private val mtus = HashMap<String, Int>()
    private val reassemblers = HashMap<String, Reassembler>()
    private val preparedWrites = HashMap<String, ByteArrayOutputStream>()
    private val connected = HashMap<String, BluetoothDevice>()

    /** The central that subscribed to tx (the Mac). One peer in v1. */
    @Volatile private var peer: BluetoothDevice? = null
    val isSubscribed: Boolean get() = peer != null

    private val queue = ArrayDeque<Pending>()
    private var inFlight = false
    private var retries = 0
    private var msgSeq = 0

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> handler.post { if (started) openServer() }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> handler.post {
                    teardown()
                    setState(SyncState.Ble.BLUETOOTH_OFF)
                }
            }
        }
    }

    fun start() = handler.post {
        if (started) return@post
        started = true
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(stateReceiver, filter)
        }
        openServer()
    }

    /** Stops advertising, closes the server and ends the BLE thread. Not restartable. */
    fun release() {
        handler.post {
            if (started) {
                started = false
                runCatching { appContext.unregisterReceiver(stateReceiver) }
            }
            teardown()
            setState(SyncState.Ble.STOPPED)
            thread.quitSafely()
        }
    }

    /** Chunks and queues one envelope for the subscribed Mac. Drops it if nobody is subscribed. */
    fun send(envelope: ByteArray) = handler.post {
        val dev = peer
        if (dev == null) {
            Log.w(TAG, "send: no subscribed central, dropping")
            return@post
        }
        val mtu = mtus[dev.address] ?: DEFAULT_MTU
        val maxChunk = minOf(mtu - ATT_HEADER, MAX_ATTR_LEN)
        val seq = msgSeq
        val chunks = Chunker.split(envelope, seq, maxChunk)
        if (chunks == null) {
            Log.w(TAG, "send: ${envelope.size} bytes needs >255 chunks at MTU $mtu, not sent")
            SyncState.update { it.copy(lastEvent = "Too large for BLE at MTU $mtu") }
            return@post
        }
        msgSeq = (msgSeq + 1) and 0xFF
        chunks.forEach { queue.addLast(Pending(dev, seq, it)) }
        pump()
    }

    /** Queues one sealed control frame for the Mac on ctl. Returns false if it can't go (not subscribed, too long). */
    fun sendControl(sealed: ByteArray): Boolean {
        val dev = peer ?: return false
        if (!ctlSubscribed) return false
        handler.post {
            if (dev != peer || !ctlSubscribed) return@post
            val mtu = mtus[dev.address] ?: DEFAULT_MTU
            if (sealed.size > minOf(mtu - ATT_HEADER, MAX_ATTR_LEN)) {
                Log.w(TAG, "control frame of ${sealed.size} bytes too long for MTU $mtu")
                return@post
            }
            queue.addLast(Pending(dev, -1, sealed))
            pump()
        }
        return true
    }

    // ---- internals (BLE thread only) ----

    private fun openServer() {
        if (server != null) return
        val m = manager
        val adapter = m?.adapter
        if (m == null || adapter == null || !adapter.isEnabled) {
            setState(SyncState.Ble.BLUETOOTH_OFF)
            return
        }
        setState(SyncState.Ble.STARTING)
        val s = m.openGattServer(appContext, callback)
        if (s == null) {
            setState(SyncState.Ble.ERROR, "openGattServer failed")
            return
        }
        server = s
        val txChar = BluetoothGattCharacteristic(
            TX_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            0,
        ).apply {
            addDescriptor(
                BluetoothGattDescriptor(
                    CCCD_UUID,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
                ),
            )
        }
        val rxChar = BluetoothGattCharacteristic(
            RX_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        val ctlChar = BluetoothGattCharacteristic(
            CTL_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        ).apply {
            addDescriptor(
                BluetoothGattDescriptor(
                    CCCD_UUID,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
                ),
            )
        }
        tx = txChar
        ctl = ctlChar
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(rxChar)
            addCharacteristic(txChar)
            addCharacteristic(ctlChar)
        }
        // Advertising starts from onServiceAdded.
        if (!s.addService(service)) setState(SyncState.Ble.ERROR, "addService failed")
    }

    private fun teardown() {
        stopAdvertising()
        server?.let { s ->
            connected.values.forEach { runCatching { s.cancelConnection(it) } }
            runCatching { s.close() }
        }
        server = null
        tx = null
        ctl = null
        peer = null
        ctlAddr = null
        connected.clear()
        mtus.clear()
        reassemblers.clear()
        preparedWrites.clear()
        queue.clear()
        inFlight = false
    }

    private fun startAdvertising() {
        if (advertising || server == null) return
        val advertiser = manager?.adapter?.bluetoothLeAdvertiser ?: run {
            setState(SyncState.Ble.ERROR, "No BLE advertiser")
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        // Service UUID only: no name, no TX power (keeps the advert small).
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()
        advertising = true
        advertiser.startAdvertising(settings, data, advertiseCallback)
    }

    private fun stopAdvertising() {
        if (!advertising) return
        advertising = false
        runCatching { manager?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            handler.post { if (connected.isEmpty()) setState(SyncState.Ble.ADVERTISING) }
        }

        override fun onStartFailure(errorCode: Int) {
            handler.post {
                if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) return@post
                advertising = false
                setState(SyncState.Ble.ERROR, "Advertise failed ($errorCode)")
            }
        }
    }

    private fun handleChunk(device: BluetoothDevice, chunk: ByteArray) {
        val r = reassemblers.getOrPut(device.address) { Reassembler() }
        val envelope = r.accept(chunk, SystemClock.elapsedRealtime()) ?: return
        try {
            listener.onEnvelope(envelope)
        } catch (e: Exception) {
            Log.e(TAG, "onEnvelope failed", e)
        }
    }

    private fun pump() {
        if (inFlight) return
        val p = queue.firstOrNull() ?: return
        val s = server
        val c = if (p.seq < 0) ctl else tx
        if (s == null || c == null || p.device != peer) {
            queue.clear()
            return
        }
        if (notify(s, c, p.device, p.chunk)) {
            queue.removeFirst()
            inFlight = true
            retries = 0
        } else if (++retries > MAX_NOTIFY_RETRIES) {
            Log.w(TAG, "notify keeps failing; dropping message seq ${p.seq}")
            if (p.seq < 0) queue.removeFirst() else queue.removeAll { it.seq == p.seq }
            retries = 0
            pump()
        } else {
            handler.postDelayed({ pump() }, RETRY_DELAY_MS)
        }
    }

    @Suppress("DEPRECATION")
    private fun notify(
        s: BluetoothGattServer,
        c: BluetoothGattCharacteristic,
        device: BluetoothDevice,
        value: ByteArray,
    ): Boolean = try {
        if (Build.VERSION.SDK_INT >= 33) {
            s.notifyCharacteristicChanged(device, c, false, value) == BluetoothStatusCodes.SUCCESS
        } else {
            c.value = value
            s.notifyCharacteristicChanged(device, c, false)
        }
    } catch (e: Exception) {
        Log.w(TAG, "notify threw", e)
        false
    }

    private fun respond(device: BluetoothDevice, requestId: Int, status: Int, offset: Int, value: ByteArray?) {
        runCatching { server?.sendResponse(device, requestId, status, offset, value) }
    }

    private fun setState(ble: SyncState.Ble, detail: String? = null) {
        SyncState.update { it.copy(ble = ble, detail = detail) }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            handler.post {
                if (status == BluetoothGatt.GATT_SUCCESS) startAdvertising()
                else setState(SyncState.Ble.ERROR, "Service add failed ($status)")
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            handler.post {
                val addr = device.address
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connected[addr] = device
                    if (peer == null) setState(SyncState.Ble.CONNECTED)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connected.remove(addr)
                    mtus.remove(addr)
                    reassemblers.remove(addr)
                    preparedWrites.remove(addr)
                    if (ctlAddr == addr) ctlAddr = null
                    if (peer?.address == addr) {
                        peer = null
                        queue.clear()
                        inFlight = false
                    }
                    if (connected.isEmpty()) {
                        setState(SyncState.Ble.ADVERTISING)
                        // The controller may stop a connectable advert on connect: restart it.
                        stopAdvertising()
                        startAdvertising()
                    }
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            handler.post { mtus[device.address] = mtu }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            handler.post {
                val data = value ?: ByteArray(0)
                if (characteristic.uuid == CTL_UUID && !preparedWrite) {
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                    if (device.address == peer?.address) {
                        try {
                            listener.onControlFrame(data)
                        } catch (e: Exception) {
                            Log.e(TAG, "onControlFrame failed", e)
                        }
                    }
                    return@post
                }
                if (characteristic.uuid != RX_UUID) {
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED, offset, null)
                    return@post
                }
                if (preparedWrite) {
                    // Long write (macOS may write up to 512 bytes with response): buffer until execute.
                    val buf = preparedWrites.getOrPut(device.address) { ByteArrayOutputStream() }
                    if (offset != buf.size()) {
                        if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                        return@post
                    }
                    buf.write(data)
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, data)
                    return@post
                }
                if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                handleChunk(device, data)
            }
        }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
            handler.post {
                val buf = preparedWrites.remove(device.address)
                respond(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                if (execute && buf != null && buf.size() > 0) handleChunk(device, buf.toByteArray())
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            handler.post {
                if (descriptor.uuid == CCCD_UUID && descriptor.characteristic?.uuid == CTL_UUID) {
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                    val on = value != null && value.isNotEmpty() && (value[0].toInt() and 0x03) != 0
                    ctlAddr = if (on) device.address else ctlAddr.takeIf { it != device.address }
                    return@post
                }
                if (descriptor.uuid != CCCD_UUID || descriptor.characteristic?.uuid != TX_UUID) {
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED, offset, null)
                    return@post
                }
                if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                val enabled = value != null && value.isNotEmpty() && (value[0].toInt() and 0x03) != 0
                if (enabled) {
                    if (peer?.address != device.address) {
                        queue.clear()
                        inFlight = false
                    }
                    peer = device
                    setState(SyncState.Ble.SUBSCRIBED)
                    try {
                        listener.onSubscribed()
                    } catch (e: Exception) {
                        Log.e(TAG, "onSubscribed failed", e)
                    }
                } else if (peer?.address == device.address) {
                    peer = null
                    queue.clear()
                    inFlight = false
                    setState(SyncState.Ble.CONNECTED)
                }
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor,
        ) {
            handler.post {
                val on = if (descriptor.characteristic?.uuid == CTL_UUID) ctlAddr == device.address else peer?.address == device.address
                val value = if (descriptor.uuid == CCCD_UUID && on) {
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                } else {
                    BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                }
                respond(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, value)
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            handler.post {
                inFlight = false
                if (status != BluetoothGatt.GATT_SUCCESS) Log.w(TAG, "notification status $status")
                pump()
            }
        }
    }
}
