package io.github.andrewhnn.foldsync.screen

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A virtual USB-style boot keyboard made with the kernel's UHID driver (/dev/uhid), which the shell user
 * may open on current Android (scrcpy's `--keyboard=uhid` does the same). Android treats it as a real
 * hardware keyboard: the on-screen keyboard steps aside, shortcuts work, and the physical keyboard layout
 * from Settings applies. Exists only while a mirror/app session runs; [close] removes it.
 *
 * The Mac sends whole 8-byte boot reports (`[mods][0][k1..k6]`, ScreenProto.HID_REPORT), written as
 * UHID_INPUT2 events. Events the kernel queues for us (start, open, LED output) are read and dropped.
 */
class UhidKeyboard private constructor(private val fd: FileDescriptor) {

    companion object {
        private const val TAG = "FoldSyncUhid"
        private const val PATH = "/dev/uhid"

        private const val UHID_DESTROY = 1
        private const val UHID_CREATE2 = 11
        private const val UHID_INPUT2 = 12
        /**
         * BUS_USB, not BUS_VIRTUAL: Android's EventHub counts only USB and Bluetooth keyboards as external,
         * and only an external full keyboard tells the system a hardware keyboard is connected (so the
         * on-screen keyboard stays hidden from the start, not only after the first key).
         */
        private const val BUS_USB = 0x03
        /** Arbitrary but stable, so Android remembers the layout chosen for it. */
        private const val VENDOR = 0x18D1
        private const val PRODUCT = 0x5F0D
        const val NAME = "FoldSync Mac keyboard"

        /** Boot keyboard: 8 modifier bits, reserved byte, LED output (5 bits), 6 key slots (usages 0..0x65). */
        val REPORT_DESCRIPTOR = byteArrayOf(
            0x05, 0x01, 0x09, 0x06, 0xA1.toByte(), 0x01,
            0x05, 0x07, 0x19, 0xE0.toByte(), 0x29, 0xE7.toByte(), 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x08, 0x81.toByte(), 0x02,
            0x75, 0x08, 0x95.toByte(), 0x01, 0x81.toByte(), 0x01,
            0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x75, 0x01, 0x95.toByte(), 0x05, 0x91.toByte(), 0x02,
            0x75, 0x03, 0x95.toByte(), 0x01, 0x91.toByte(), 0x01,
            0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x15, 0x00, 0x25, 0x65, 0x75, 0x08, 0x95.toByte(), 0x06, 0x81.toByte(), 0x00,
            0xC0.toByte(),
        )

        /** struct uhid_create2_req after the u32 type: name[128] phys[64] uniq[64] rd_size u16 bus u16 vendor product version country u32, rd_data. */
        fun create2(descriptor: ByteArray = REPORT_DESCRIPTOR, name: String = NAME, product: Int = PRODUCT): ByteArray {
            val b = ByteBuffer.allocate(4 + 128 + 64 + 64 + 2 + 2 + 4 * 4 + descriptor.size).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(UHID_CREATE2)
            b.put(fixed(name, 128))
            b.put(fixed("", 64))
            b.put(fixed("foldsync-mac", 64))
            b.putShort(descriptor.size.toShort())
            b.putShort(BUS_USB.toShort())
            b.putInt(VENDOR)
            b.putInt(product)
            b.putInt(0) // version
            b.putInt(0) // country
            b.put(descriptor)
            return b.array()
        }

        /** struct uhid_input2_req: u32 type, u16 size, data. */
        fun input2(report: ByteArray): ByteArray =
            ByteBuffer.allocate(4 + 2 + report.size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(UHID_INPUT2).putShort(report.size.toShort()).put(report).array()

        fun destroy(): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(UHID_DESTROY).array()

        private fun writeAll(fd: FileDescriptor, b: ByteArray) {
            val n = Os.write(fd, b, 0, b.size)
            if (n != b.size) throw ErrnoException("write", OsConstants.EIO)
        }

        private fun fixed(s: String, len: Int): ByteArray {
            val out = ByteArray(len)
            val src = s.toByteArray(Charsets.UTF_8)
            System.arraycopy(src, 0, out, 0, minOf(src.size, len - 1))
            return out
        }

        /** Creates the keyboard, or null (logged) when /dev/uhid can't be opened or refuses it. */
        fun open(): UhidKeyboard? = try {
            val f = Os.open(PATH, OsConstants.O_RDWR or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK, 0)
            try {
                writeAll(f, create2())
            } catch (t: Throwable) {
                runCatching { Os.close(f) }
                throw t
            }
            UhidKeyboard(f).also { it.startDrain(); Log.i(TAG, "created $NAME") }
        } catch (t: Throwable) {
            Log.w(TAG, "no UHID keyboard: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    @Volatile private var closed = false
    private val empty = ByteArray(8)

    /** Writes one boot report (8 bytes; shorter is padded, longer cut). */
    @Synchronized
    fun report(r: ByteArray) {
        if (closed) return
        val fixed = if (r.size == 8) r else r.copyOf(8)
        try {
            writeAll(fd, input2(fixed))
        } catch (e: Exception) {
            Log.w(TAG, "write failed: ${e.message}")
        }
    }

    /** Releases every key and removes the device. */
    @Synchronized
    fun close() {
        if (closed) return
        runCatching { writeAll(fd, input2(empty)) }
        runCatching { writeAll(fd, destroy()) }
        closed = true
        runCatching { Os.close(fd) }
        Log.i(TAG, "removed")
    }

    private fun startDrain() {
        // The kernel queues a few events for us (start, open, LED changes); read them so the queue never fills.
        Thread({
            val buf = ByteArray(4380) // >= sizeof(struct uhid_event)
            val pfd = StructPollfd().apply { this.fd = this@UhidKeyboard.fd; events = OsConstants.POLLIN.toShort() }
            try {
                while (!closed) {
                    if (Os.poll(arrayOf(pfd), 500) > 0 && !closed) {
                        synchronized(this) { if (!closed) runCatching { Os.read(fd, buf, 0, buf.size) } }
                    }
                }
            } catch (_: Exception) {
            }
        }, "uhid-drain").apply { isDaemon = true; start() }
    }
}
