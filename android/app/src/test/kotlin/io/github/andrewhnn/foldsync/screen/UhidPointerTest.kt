package io.github.andrewhnn.foldsync.screen

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class UhidPointerTest {
    @Test
    fun createsAUsbTabletWithItsOwnProduct() {
        val d = UhidPointer.descriptor(968, 2376)
        val b = UhidKeyboard.create2(d, UhidPointer.NAME, 0x5F0E)
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(11, buf.getInt(0)) // UHID_CREATE2
        assertEquals(UhidPointer.NAME, String(b, 4, UhidPointer.NAME.length, Charsets.UTF_8))
        assertEquals(d.size, buf.getShort(260).toInt())
        assertEquals(3, buf.getShort(262).toInt()) // BUS_USB
        assertEquals(0x5F0E, buf.getInt(268)) // product
        assertEquals(d.toList(), b.copyOfRange(280, b.size).toList())
    }

    @Test
    fun descriptorIsAPointerApplicationSizedToTheDisplay() {
        val d = UhidPointer.descriptor(968, 2376)
        // Generic Desktop Pointer application (not Digitizer/Pen, which the kernel marks direct).
        assertEquals(listOf<Byte>(0x05, 0x01, 0x09, 0x01), d.take(4))
        assertEquals(0xC0.toByte(), d.last())
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        val x = d.indices.first { d[it] == 0x09.toByte() && d[it + 1] == 0x30.toByte() }
        assertEquals(967, buf.getShort(x + 5).toInt()) // logical max X
        val y = d.indices.first { d[it] == 0x09.toByte() && d[it + 1] == 0x31.toByte() }
        assertEquals(2375, buf.getShort(y + 5).toInt()) // logical max Y
    }

    @Test
    fun reportHoversInRangeWithLittleEndianAxes() {
        assertEquals(listOf<Byte>(0x02, 0xC7.toByte(), 0x03, 0, 0), UhidPointer.report(967, 0, inRange = true).toList())
        val buf = ByteBuffer.wrap(UhidPointer.report(242, 1782, inRange = true)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(242, buf.getShort(1).toInt())
        assertEquals(1782, buf.getShort(3).toInt())
    }

    @Test
    fun reportOutOfRange() {
        assertEquals(listOf<Byte>(0, 0, 0, 0, 0), UhidPointer.report(0, 0, inRange = false).toList())
    }

    @Test
    fun naturalOrientationUndoesTheRotation() {
        assertEquals(0.2f to 0.7f, UhidPointer.toNatural(0.2f, 0.7f, 0))
        assertEquals((1f - 0.7f) to 0.2f, UhidPointer.toNatural(0.2f, 0.7f, 1))
        assertEquals((1f - 0.2f) to (1f - 0.7f), UhidPointer.toNatural(0.2f, 0.7f, 2))
        assertEquals(0.7f to (1f - 0.2f), UhidPointer.toNatural(0.2f, 0.7f, 3))
    }
}
