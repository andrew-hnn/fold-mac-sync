package io.github.andrewhnn.foldsync.screen

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class UhidMouseTest {
    @Test
    fun createsAUsbMouseWithItsOwnProduct() {
        val d = UhidMouse.REPORT_DESCRIPTOR
        val b = UhidKeyboard.create2(d, UhidMouse.NAME, 0x5F0F)
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(11, buf.getInt(0)) // UHID_CREATE2
        assertEquals(UhidMouse.NAME, String(b, 4, UhidMouse.NAME.length, Charsets.UTF_8))
        assertEquals(d.size, buf.getShort(260).toInt())
        assertEquals(3, buf.getShort(262).toInt()) // BUS_USB
        assertEquals(0x5F0F, buf.getInt(268)) // product
        assertEquals(d.toList(), b.copyOfRange(280, b.size).toList())
    }

    @Test
    fun descriptorIsARelativeMouse() {
        val d = UhidMouse.REPORT_DESCRIPTOR
        assertEquals(listOf<Byte>(0x05, 0x01, 0x09, 0x02), d.take(4)) // generic desktop, mouse
        // X/Y input item: data, variable, relative.
        assertEquals(listOf<Byte>(0x81.toByte(), 0x06), d.takeLast(4).take(2))
        assertEquals(0xC0.toByte(), d.last())
    }

    @Test
    fun reportCarriesSignedLittleEndianDeltas() {
        val buf = ByteBuffer.wrap(UhidMouse.report(UhidMouse.BUTTON_PRIMARY, -3, 300)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, buf.get(0).toInt()) // primary held
        assertEquals(-3, buf.getShort(1).toInt())
        assertEquals(300, buf.getShort(3).toInt())
    }

    @Test
    fun reportClampsToSixteenBits() {
        val buf = ByteBuffer.wrap(UhidMouse.report(0, 100_000, -100_000)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(UhidMouse.MAX_STEP, buf.getShort(1).toInt())
        assertEquals(-UhidMouse.MAX_STEP, buf.getShort(3).toInt())
    }
}
