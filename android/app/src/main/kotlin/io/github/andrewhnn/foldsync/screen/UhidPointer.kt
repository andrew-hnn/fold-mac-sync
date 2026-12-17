package io.github.andrewhnn.foldsync.screen

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.FileDescriptor

/**
 * Universal Control's visible pointer: a virtual USB pen digitizer made with /dev/uhid (as [UhidKeyboard])
 * that only ever hovers. Android draws its own stylus hover pointer for it, above every window, so the
 * pointer shows on the lock screen, the notification shade and secure screens too, which the app's
 * overlay ([ControlCursor]) can't. The pen never touches: clicks, drags and scrolls stay injected mouse
 * events, so what apps see is unchanged.
 *
 * Positions are absolute (0..[MAX] on both axes, in the display's natural orientation), so the pointer is
 * exactly where the Mac says, with no pointer speed or acceleration to drift from. Android maps an
 * external pen digitizer onto the default display (display 0), the one ControlServer drives.
 */
class UhidPointer private constructor(private val fd: FileDescriptor) {

    companion object {
        private const val TAG = "FoldSyncUhid"
        private const val PATH = "/dev/uhid"
        private const val PRODUCT = 0x5F0E
        const val NAME = "FoldSync Mac pointer"
        const val MAX = 0x7FFF

        /** Report bits: bit 0 tip switch (never set), bit 1 in range (hovering). */
        const val IN_RANGE = 0x02

        /**
         * Digitizer / Pen application (so the kernel marks it a direct input device and Android maps it to
         * the display) with one stylus: tip switch, in range, 6 bits padding, X and Y as 16-bit absolute
         * values 0..[MAX]. Report: `[bits][x lo][x hi][y lo][y hi]`.
         */
        val REPORT_DESCRIPTOR = byteArrayOf(
            0x05, 0x0D, 0x09, 0x02, 0xA1.toByte(), 0x01, // digitizer, pen, application
            0x09, 0x20, 0xA1.toByte(), 0x00, // stylus, physical
            0x09, 0x42, 0x09, 0x32, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x02, 0x81.toByte(), 0x02, // tip, in range
            0x95.toByte(), 0x06, 0x81.toByte(), 0x03, // padding
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15, 0x00, 0x26, 0xFF.toByte(), 0x7F, // X, Y 0..0x7FFF
            0x35, 0x00, 0x46, 0xFF.toByte(), 0x7F, 0x75, 0x10, 0x95.toByte(), 0x02, 0x81.toByte(), 0x02,
            0xC0.toByte(), 0xC0.toByte(),
        )

        /** One report: hovering at ([x], [y]) in 0..1 of the natural orientation, or out of range. */
        fun report(x: Float, y: Float, inRange: Boolean): ByteArray {
            val rx = (x.coerceIn(0f, 1f) * MAX).toInt()
            val ry = (y.coerceIn(0f, 1f) * MAX).toInt()
            return byteArrayOf(
                (if (inRange) IN_RANGE else 0).toByte(),
                rx.toByte(), (rx shr 8).toByte(), ry.toByte(), (ry shr 8).toByte(),
            )
        }

        /**
         * Logical display coordinates ([x], [y] in 0..1 of the rotated display) to the digitizer's natural
         * orientation, undoing the rotation Android applies to a direct input device ([rotation] is
         * Surface.ROTATION_*).
         */
        fun toNatural(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation and 3) {
            1 -> (1f - y) to x
            2 -> (1f - x) to (1f - y)
            3 -> y to (1f - x)
            else -> x to y
        }

        /** Creates the pointer, or null (logged) when /dev/uhid can't be opened or refuses it. */
        fun open(): UhidPointer? = try {
            val f = Os.open(PATH, OsConstants.O_RDWR or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK, 0)
            try {
                write(f, UhidKeyboard.create2(REPORT_DESCRIPTOR, NAME, PRODUCT))
            } catch (t: Throwable) {
                runCatching { Os.close(f) }
                throw t
            }
            UhidPointer(f).also { it.startDrain(); Log.i(TAG, "created $NAME") }
        } catch (t: Throwable) {
            Log.w(TAG, "no UHID pointer: ${t.javaClass.simpleName}: ${t.message}")
            null
        }

        private fun write(fd: FileDescriptor, b: ByteArray) {
            if (Os.write(fd, b, 0, b.size) != b.size) throw ErrnoException("write", OsConstants.EIO)
        }
    }

    @Volatile private var closed = false

    /** Hovers at ([x], [y]) in 0..1 of the natural orientation. */
    @Synchronized
    fun hover(x: Float, y: Float) = send(report(x, y, inRange = true))

    /** Takes the pen out of range (the pointer hides) and removes the device. */
    @Synchronized
    fun close() {
        if (closed) return
        send(report(0f, 0f, inRange = false))
        runCatching { write(fd, UhidKeyboard.destroy()) }
        closed = true
        runCatching { Os.close(fd) }
        Log.i(TAG, "removed $NAME")
    }

    private fun send(r: ByteArray) {
        if (closed) return
        try {
            write(fd, UhidKeyboard.input2(r))
        } catch (e: Exception) {
            Log.w(TAG, "pointer write failed: ${e.message}")
        }
    }

    private fun startDrain() {
        // As UhidKeyboard: read what the kernel queues for us (start, open) so the queue never fills.
        Thread({
            val buf = ByteArray(4380)
            val pfd = StructPollfd().apply { this.fd = this@UhidPointer.fd; events = OsConstants.POLLIN.toShort() }
            try {
                while (!closed) {
                    if (Os.poll(arrayOf(pfd), 500) > 0 && !closed) {
                        synchronized(this) { if (!closed) runCatching { Os.read(fd, buf, 0, buf.size) } }
                    }
                }
            } catch (_: Exception) {
            }
        }, "uhid-pointer-drain").apply { isDaemon = true; start() }
    }
}
