package io.github.andrewhnn.foldsync.screen

import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.Log
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.FileDescriptor
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The Fold's end of one screen-sharing session: an outgoing TCP connection to the Mac's session
 * listener, with encrypted frames both ways. The Fold never listens. Used in the app process
 * (extend) and in the Shizuku shell process (mirror), so it takes keys, not the pairing store.
 *
 * [onFrame] runs on the reader thread. [onClosed] runs once, with a reason, when the session ends
 * for any cause (BYE, EOF, decrypt failure, peer timeout, [close]).
 */
class ScreenLink(
    private val sendKey: ByteArray,
    private val recvKey: ByteArray,
    private val onFrame: (type: Byte, payload: ByteArray) -> Unit,
    private val onClosed: (reason: String) -> Unit,
) {
    companion object {
        private const val TAG = "FoldSyncScreenLink"
        private const val CONNECT_TIMEOUT_MS = 2_000
        /** SIOCOUTQ (= TIOCOUTQ): bytes in a TCP socket's send queue that the peer has not acknowledged. */
        private const val SIOCOUTQ = 0x5411
        /** Frame overhead on the wire: length, type and GCM tag. */
        private const val OVERHEAD = 4 + 1 + 16
    }

    private var socket: Socket? = null
    @Volatile private var writer: ScreenProto.FrameWriter? = null
    private val closed = AtomicBoolean(false)
    @Volatile private var lastHeard = 0L
    private var pinger: Thread? = null
    private val written = AtomicLong(0)
    @Volatile private var queueFd: ParcelFileDescriptor? = null

    /** The Mac's address this session connected to. */
    @Volatile var peerAddress: String? = null
        private set

    /** Bytes given to the socket so far. */
    val writtenBytes: Long get() = written.get()

    val isOpen: Boolean get() = writer != null && !closed.get()

    /** Blocking: tries each address in order. Returns false if none connected. */
    fun connect(addrs: List<String>, port: Int): Boolean {
        for (a in addrs) {
            if (closed.get()) return false
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.sendBufferSize = 1 shl 20
                s.connect(InetSocketAddress(a, port), CONNECT_TIMEOUT_MS)
                socket = s
                peerAddress = a
                writer = ScreenProto.FrameWriter(BufferedOutputStream(s.getOutputStream(), 64 * 1024), ScreenProto.CounterCipher(sendKey))
                Log.i(TAG, "connected to $a:$port")
                return true
            } catch (e: IOException) {
                Log.i(TAG, "connect $a:$port failed: ${e.message}")
                runCatching { s.close() }
            }
        }
        return false
    }

    /** Starts the reader and ping threads. Call after [connect] and after sending HELLO. */
    fun startReading() {
        val s = socket ?: return
        lastHeard = System.currentTimeMillis()
        Thread({
            val reader = ScreenProto.FrameReader(BufferedInputStream(s.getInputStream(), 64 * 1024), ScreenProto.CounterCipher(recvKey))
            var reason = "closed"
            try {
                while (!closed.get()) {
                    val (type, payload) = reader.read()
                    lastHeard = System.currentTimeMillis()
                    when (type) {
                        // A PING with a payload asks for it back (control sessions measure the Wi-Fi).
                        ScreenProto.PING -> if (payload.isNotEmpty()) send(ScreenProto.PONG, payload)
                        ScreenProto.BYE -> { reason = "Mac ended the session"; break }
                        else -> onFrame(type, payload)
                    }
                }
            } catch (e: IOException) {
                reason = e.message ?: e.javaClass.simpleName
            } catch (t: Throwable) {
                Log.e(TAG, "frame handler failed", t)
                reason = "error: ${t.javaClass.simpleName}"
            }
            finish(reason, sendBye = false)
        }, "screen-reader").apply { isDaemon = true }.start()
        pinger = Thread({
            try {
                while (!closed.get()) {
                    Thread.sleep(ScreenProto.PING_INTERVAL_MS)
                    if (System.currentTimeMillis() - lastHeard > ScreenProto.PEER_TIMEOUT_MS) {
                        finish("Mac stopped responding", sendBye = false)
                        break
                    }
                    send(ScreenProto.PING)
                }
            } catch (_: InterruptedException) {
            }
        }, "screen-ping").apply { isDaemon = true; start() }
    }

    /** Hidden Os.ioctlInt(fd, cmd); null if this Android doesn't have it. */
    private val ioctlInt by lazy {
        runCatching { Os::class.java.getMethod("ioctlInt", FileDescriptor::class.java, Int::class.javaPrimitiveType) }.getOrNull()
    }

    /** Bytes written but not yet acknowledged by the Mac, or null if the system won't say. */
    fun queuedBytes(): Long? = runCatching {
        val s = socket ?: return null
        val fd = queueFd ?: ParcelFileDescriptor.fromSocket(s).also { queueFd = it }
        (ioctlInt?.invoke(null, fd.fileDescriptor, SIOCOUTQ) as? Int)?.toLong()
    }.getOrNull()

    /** The socket's real send buffer size (the system may not grant what was asked). */
    fun sendBufferBytes(): Long = runCatching { socket?.sendBufferSize?.toLong() }.getOrNull() ?: 0L

    /** Returns false (and ends the session) if the write fails. Blocks while the socket is full. */
    fun send(type: Byte, payload: ByteArray = ByteArray(0)): Boolean {
        val w = writer ?: return false
        if (closed.get()) return false
        return try {
            w.write(type, payload)
            written.addAndGet((payload.size + OVERHEAD).toLong())
            true
        } catch (e: IOException) {
            finish("send failed: ${e.message}", sendBye = false)
            false
        }
    }

    fun close(reason: String = "stopped on the Fold") = finish(reason, sendBye = true)

    private fun finish(reason: String, sendBye: Boolean) {
        if (!closed.compareAndSet(false, true)) return
        Log.i(TAG, "session closed: $reason")
        if (sendBye) {
            // The writer may be blocked on a full socket; give BYE a moment, then close regardless.
            val w = writer
            val t = Thread { runCatching { w?.write(ScreenProto.BYE) } }.apply { isDaemon = true; start() }
            runCatching { t.join(300) }
        }
        pinger?.interrupt()
        runCatching { socket?.close() }
        runCatching { queueFd?.close() }
        socket = null
        writer = null
        onClosed(reason)
    }
}
