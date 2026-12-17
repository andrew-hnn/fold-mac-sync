package io.github.andrewhnn.foldsync.screen

import android.graphics.PointF
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.FileDescriptor
import java.lang.reflect.Method

/**
 * Universal Control's visible pointer: a plain virtual USB mouse made with /dev/uhid (as [UhidKeyboard]).
 * Android draws its default arrow for it, above every window, so the pointer shows on the lock screen, the
 * notification shade and secure screens too, which the app's overlay ([ControlCursor]) can't.
 *
 * It carries the motion and the buttons, so Android handles clicks, drags and gestures as from a real mouse,
 * under its arrow (injected events from another device would cancel the mouse's, and the other way round).
 * Android owns where the arrow is (it scales and accelerates the motion as for any mouse); [cursorPosition]
 * reads it back, for placing the arrow on entry and for sending the pointer back to the Mac at the edge.
 */
class UhidMouse private constructor(private val fd: FileDescriptor) {

    companion object {
        private const val TAG = "FoldSyncUhid"
        private const val PATH = "/dev/uhid"
        private const val PRODUCT = 0x5F0F
        const val NAME = "FoldSync Mac mouse"
        const val MAX_STEP = 0x7FFF

        /** Mouse: 3 buttons, 5 bits padding, X and Y as 16-bit relative values. */
        val REPORT_DESCRIPTOR = byteArrayOf(
            0x05, 0x01, 0x09, 0x02, 0xA1.toByte(), 0x01, // generic desktop, mouse, application
            0x09, 0x01, 0xA1.toByte(), 0x00, // pointer, physical
            0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01, 0x95.toByte(), 0x03, 0x75, 0x01, 0x81.toByte(), 0x02, // buttons
            0x95.toByte(), 0x01, 0x75, 0x05, 0x81.toByte(), 0x03, // padding
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x16, 0x01, 0x80.toByte(), 0x26, 0xFF.toByte(), 0x7F, // X, Y -32767..32767
            0x75, 0x10, 0x95.toByte(), 0x02, 0x81.toByte(), 0x06, // relative
            0xC0.toByte(), 0xC0.toByte(),
        )

        const val BUTTON_PRIMARY = 0x01

        /** One report: [buttons] held, moved by ([dx], [dy]) counts (clamped to 16 bits). */
        fun report(buttons: Int, dx: Int, dy: Int): ByteArray {
            val x = dx.coerceIn(-MAX_STEP, MAX_STEP)
            val y = dy.coerceIn(-MAX_STEP, MAX_STEP)
            return byteArrayOf((buttons and 0x07).toByte(), x.toByte(), (x shr 8).toByte(), y.toByte(), (y shr 8).toByte())
        }

        /** Creates the mouse, or null (logged) when /dev/uhid can't be opened or refuses it. */
        fun open(): UhidMouse? = try {
            val f = Os.open(PATH, OsConstants.O_RDWR or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK, 0)
            try {
                write(f, UhidKeyboard.create2(REPORT_DESCRIPTOR, NAME, PRODUCT))
            } catch (t: Throwable) {
                runCatching { Os.close(f) }
                throw t
            }
            UhidMouse(f).also { it.startDrain(); Log.i(TAG, "created $NAME") }
        } catch (t: Throwable) {
            Log.w(TAG, "no UHID mouse: ${t.javaClass.simpleName}: ${t.message}")
            null
        }

        private val positionGetter: Pair<Any, Method>? by lazy {
            runCatching {
                val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                    .invoke(null, "input") as android.os.IBinder
                val im = Class.forName("android.hardware.input.IInputManager\$Stub")
                    .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)!!
                im to im.javaClass.getMethod("getCursorPositionInLogicalDisplay", Int::class.javaPrimitiveType)
            }.onFailure { Log.w(TAG, "no cursor position: ${it.message}") }.getOrNull()
        }

        /** Where Android shows the mouse arrow on [displayId], in its logical pixels; null if unknown. */
        fun cursorPosition(displayId: Int = 0): PointF? {
            val (im, m) = positionGetter ?: return null
            return runCatching { m.invoke(im, displayId) as? PointF }.getOrNull()
                ?.takeIf { !it.x.isNaN() && !it.y.isNaN() }
        }

        private fun write(fd: FileDescriptor, b: ByteArray) {
            if (Os.write(fd, b, 0, b.size) != b.size) throw ErrnoException("write", OsConstants.EIO)
        }
    }

    @Volatile private var closed = false
    private var buttons = 0

    /** Moves the arrow by ([dx], [dy]) counts, buttons as they are. */
    @Synchronized
    fun move(dx: Int, dy: Int) {
        if (dx != 0 || dy != 0) send(report(buttons, dx, dy))
    }

    /** Presses or releases the buttons in [mask] (where the arrow is). */
    @Synchronized
    fun buttons(mask: Int) {
        if (mask == buttons) return
        buttons = mask
        send(report(buttons, 0, 0))
    }

    private fun send(r: ByteArray) {
        if (closed) return
        try {
            write(fd, UhidKeyboard.input2(r))
        } catch (e: Exception) {
            Log.w(TAG, "mouse write failed: ${e.message}")
        }
    }

    /** Removes the device (the arrow goes away with it). */
    @Synchronized
    fun close() {
        if (closed) return
        if (buttons != 0) send(report(0, 0, 0))
        runCatching { write(fd, UhidKeyboard.destroy()) }
        closed = true
        runCatching { Os.close(fd) }
        Log.i(TAG, "removed $NAME")
    }

    private fun startDrain() {
        // As UhidKeyboard: read what the kernel queues for us (start, open) so the queue never fills.
        Thread({
            val buf = ByteArray(4380)
            val pfd = StructPollfd().apply { this.fd = this@UhidMouse.fd; events = OsConstants.POLLIN.toShort() }
            try {
                while (!closed) {
                    if (Os.poll(arrayOf(pfd), 500) > 0 && !closed) {
                        synchronized(this) { if (!closed) runCatching { Os.read(fd, buf, 0, buf.size) } }
                    }
                }
            } catch (_: Exception) {
            }
        }, "uhid-mouse-drain").apply { isDaemon = true; start() }
    }
}
