package io.github.andrewhnn.foldsync.screen

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class UhidPointerTest {
    @Test
    fun createsAUsbPenWithItsOwnProduct() {
        val d = UhidPointer.REPORT_DESCRIPTOR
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
    fun descriptorIsADigitizerPen() {
        val d = UhidPointer.REPORT_DESCRIPTOR
        // Digitizer page, Pen application: the kernel marks it direct, so Android maps it onto the display.
        assertEquals(listOf<Byte>(0x05, 0x0D, 0x09, 0x02), d.take(4))
        assertEquals(0xC0.toByte(), d.last())
    }

    @Test
    fun reportHoversInRangeWithLittleEndianAxes() {
        assertEquals(listOf<Byte>(0x02, 0xFF.toByte(), 0x7F, 0, 0), UhidPointer.report(1f, 0f, inRange = true).toList())
        val mid = UhidPointer.report(0.5f, 0.25f, inRange = true)
        val buf = ByteBuffer.wrap(mid).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(UhidPointer.MAX / 2, buf.getShort(1).toInt())
        assertEquals(UhidPointer.MAX / 4, buf.getShort(3).toInt())
    }

    @Test
    fun reportOutOfRangeAndClamped() {
        assertEquals(listOf<Byte>(0, 0, 0, 0xFF.toByte(), 0x7F), UhidPointer.report(-1f, 2f, inRange = false).toList())
    }

    @Test
    fun naturalOrientationUndoesTheRotation() {
        assertEquals(0.2f to 0.7f, UhidPointer.toNatural(0.2f, 0.7f, 0))
        assertEquals((1f - 0.7f) to 0.2f, UhidPointer.toNatural(0.2f, 0.7f, 1))
        assertEquals((1f - 0.2f) to (1f - 0.7f), UhidPointer.toNatural(0.2f, 0.7f, 2))
        assertEquals(0.7f to (1f - 0.2f), UhidPointer.toNatural(0.2f, 0.7f, 3))
    }
}
