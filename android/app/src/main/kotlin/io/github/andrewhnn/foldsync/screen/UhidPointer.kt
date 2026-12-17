package io.github.andrewhnn.foldsync.screen

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.FileDescriptor
import kotlin.math.roundToInt

/**
 * Universal Control's visible pointer: a virtual USB drawing tablet made with /dev/uhid (as [UhidKeyboard])
 * whose pen only ever hovers. Android 17 shows its default mouse arrow for a drawing tablet, above every
 * window, so the pointer shows on the lock screen, the notification shade and secure screens too, which
 * the app's overlay ([ControlCursor]) can't. The pen never touches: clicks, drags and scrolls stay
 * injected mouse events, so what apps see is unchanged.
 *
 * Positions are absolute, in pixels of display 0 in its natural orientation (the tablet is made the size
 * of the display), so the arrow is exactly where the Mac says, with no pointer speed or acceleration to
 * drift from. A relative (ordinary) mouse would need both turned off and its position can't be read back.
 *
 * It must be a Generic Desktop "Pointer" application, not a Digitizer/Pen one: the kernel marks a Pen
 * application direct, and Android then draws the S Pen hover dot instead of the arrow.
 */
class UhidPointer private constructor(private val fd: FileDescriptor, val width: Int, val height: Int) {

    companion object {
        private const val TAG = "FoldSyncUhid"
        private const val PATH = "/dev/uhid"
        private const val PRODUCT = 0x5F0E
        const val NAME = "FoldSync Mac pointer"

        /** Report bits: bit 0 tip switch (never set), bit 1 in range (hovering). */
        const val IN_RANGE = 0x02

        /**
         * Generic Desktop Pointer application with one stylus: tip switch, in range, 6 bits padding, then X in
         * 0..[width]-1 and Y in 0..[height]-1 as 16-bit absolute values. Report: `[bits][x lo][x hi][y lo][y hi]`.
         */
        fun descriptor(width: Int, height: Int): ByteArray {
            val xMax = (width - 1).coerceIn(1, 0x7FFF)
            val yMax = (height - 1).coerceIn(1, 0x7FFF)
            return byteArrayOf(
                0x05, 0x01, 0x09, 0x01, 0xA1.toByte(), 0x01, // generic desktop, pointer, application
                0x05, 0x0D, 0x09, 0x20, 0xA1.toByte(), 0x00, // digitizer stylus, physical
                0x09, 0x42, 0x09, 0x32, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x02, 0x81.toByte(), 0x02, // tip, in range
                0x95.toByte(), 0x06, 0x81.toByte(), 0x03, // padding
                0x05, 0x01, 0x09, 0x30, 0x15, 0x00, 0x26, xMax.toByte(), (xMax shr 8).toByte(), // X
                0x75, 0x10, 0x95.toByte(), 0x01, 0x81.toByte(), 0x02,
                0x09, 0x31, 0x15, 0x00, 0x26, yMax.toByte(), (yMax shr 8).toByte(), // Y
                0x75, 0x10, 0x95.toByte(), 0x01, 0x81.toByte(), 0x02,
                0xC0.toByte(), 0xC0.toByte(),
            )
        }

        /** One report: hovering at pixel ([x], [y]) of the natural orientation, or out of range. */
        fun report(x: Int, y: Int, inRange: Boolean): ByteArray = byteArrayOf(
            (if (inRange) IN_RANGE else 0).toByte(),
            x.toByte(), (x shr 8).toByte(), y.toByte(), (y shr 8).toByte(),
        )

        /**
         * Logical display coordinates ([x], [y] in 0..1 of the rotated display) to the natural orientation,
         * undoing the rotation Android applies to the tablet ([rotation] is Surface.ROTATION_*).
         */
        fun toNatural(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation and 3) {
            1 -> (1f - y) to x
            2 -> (1f - x) to (1f - y)
            3 -> y to (1f - x)
            else -> x to y
        }

        /** Creates the pointer, or null (logged) when /dev/uhid can't be opened or refuses it. */
        /** [width] x [height]: display 0's size in its natural orientation. */
        fun open(width: Int, height: Int): UhidPointer? = try {
            val f = Os.open(PATH, OsConstants.O_RDWR or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK, 0)
            try {
                write(f, UhidKeyboard.create2(descriptor(width, height), NAME, PRODUCT))
            } catch (t: Throwable) {
                runCatching { Os.close(f) }
                throw t
            }
            UhidPointer(f, width, height).also { it.startDrain(); Log.i(TAG, "created $NAME ${width}x$height") }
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
    fun hover(x: Float, y: Float) = send(report(
        (x.coerceIn(0f, 1f) * (width - 1)).roundToInt(), (y.coerceIn(0f, 1f) * (height - 1)).roundToInt(), inRange = true))

    /** Takes the pen out of range (the pointer hides) and removes the device. */
    @Synchronized
    fun close() {
        if (closed) return
        send(report(0, 0, inRange = false))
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
