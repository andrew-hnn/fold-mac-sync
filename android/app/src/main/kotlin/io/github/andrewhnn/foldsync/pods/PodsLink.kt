package io.github.andrewhnn.foldsync.pods

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * The control channel to one pair of AirPods. Android's public API refuses this kind of socket
 * (BluetoothSocketSettings: "invalid socketType - 3"), so the hidden createL2capSocket opens it. Works without root
 * from Android 17; before that the channel opens on few phones. Only one app can hold it at a time.
 *
 * Keeps trying while the AirPods are connected. Callbacks come on background threads.
 */
@SuppressLint("MissingPermission")
class PodsLink(
    private val device: BluetoothDevice,
    private val onEvent: (PodsEvent) -> Unit,
    /** True once the AirPods answer, false when the channel is gone and a new try follows. */
    private val onReady: (Boolean) -> Unit,
) {
    @Volatile private var closed = false
    @Volatile private var socket: BluetoothSocket? = null
    private val writer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "pods-write") }
    private val reader = Thread({ run() }, "pods-read")

    fun start() = reader.start()

    fun close() {
        closed = true
        writer.shutdownNow()
        reader.interrupt()
        runCatching { socket?.close() }
    }

    /** Sends [frame]; false if the channel is not open. */
    fun send(frame: ByteArray): Boolean {
        val s = socket ?: return false
        return runCatching { writer.execute { write(s, frame) } }.isSuccess
    }

    private fun write(s: BluetoothSocket, frame: ByteArray) {
        try {
            s.outputStream.write(frame)
            s.outputStream.flush()
        } catch (e: Exception) {
            Log.w(TAG, "write failed: ${e.message}")
            runCatching { s.close() }
        }
    }

    private fun run() {
        var failures = 0
        while (!closed) {
            val answered = try {
                session()
            } catch (t: Throwable) {
                if (!closed) Log.w(TAG, "channel failed: ${t.javaClass.simpleName} ${t.message}")
                false
            }
            socket = null
            if (closed) return
            failures = if (answered) 0 else failures + 1
            onReady(false)
            try {
                Thread.sleep(RETRY_S[failures.coerceAtMost(RETRY_S.lastIndex)] * 1_000L)
            } catch (e: InterruptedException) {
                return
            }
        }
    }

    /** One connection, until it ends. True if the AirPods said anything. */
    private fun session(): Boolean {
        val s = open()
        socket = s
        var answered = false
        try {
            // close() may have run before the socket was there to close.
            if (closed) return false
            s.connect()
            write(s, Aap.HANDSHAKE)
            // They answer at once. Silence means another app holds the channel or it is stuck.
            val silence = writer.schedule({ runCatching { s.close() } }, SILENT_S, TimeUnit.SECONDS)
            val buffer = ByteArray(4096)
            while (!closed) {
                val n = s.inputStream.read(buffer)
                if (n <= 0) break
                if (!answered) {
                    answered = true
                    silence.cancel(false)
                    send(Aap.SUBSCRIBE)
                    onReady(true)
                }
                Aap.parse(buffer.copyOf(n)).forEach(onEvent)
            }
        } catch (e: java.io.IOException) {
            // A channel that worked and then closed is a normal end.
            if (!answered) throw e
        } finally {
            runCatching { s.close() }
        }
        return answered
    }

    private fun open(): BluetoothSocket {
        allowHiddenBluetooth()
        try {
            return BluetoothDevice::class.java.getDeclaredMethod("createL2capSocket", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .invoke(device, Aap.PSM) as BluetoothSocket
        } catch (e: InvocationTargetException) {
            throw e.cause ?: e
        }
    }

    companion object {
        private const val TAG = "BridgePods"
        private const val SILENT_S = 6L
        /** By failures in a row: a channel that worked comes back quickly, a refused one is tried ever less often. */
        private val RETRY_S = intArrayOf(2, 3, 10, 30, 120)

        private val allowed by lazy {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("Landroid/bluetooth/BluetoothDevice;") }.getOrDefault(false)
        }

        private fun allowHiddenBluetooth() {
            if (!allowed) Log.w(TAG, "hidden Bluetooth calls are not allowed")
        }

        /** Connected to this phone right now (hidden BluetoothDevice.isConnected). */
        fun isConnected(device: BluetoothDevice): Boolean = try {
            allowHiddenBluetooth()
            BluetoothDevice::class.java.getMethod("isConnected").invoke(device) as Boolean
        } catch (t: Throwable) {
            false
        }

        /** By the service AirPods announce, which a new name doesn't change, or by name before services are known. */
        fun looksLikeAirPods(device: BluetoothDevice): Boolean = try {
            val uuids = device.uuids
            if (uuids.isNullOrEmpty()) device.name?.startsWith("AirPods") == true
            else uuids.any { it.uuid.toString().equals(Aap.SERVICE_UUID, ignoreCase = true) }
        } catch (e: SecurityException) {
            false
        }
    }
}
