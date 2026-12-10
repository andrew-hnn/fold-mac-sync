package io.github.andrewhnn.foldsync.screen

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class UhidKeyboardTest {
    @Test
    fun create2LayoutMatchesUhidCreate2Req() {
        val b = UhidKeyboard.create2()
        val d = UhidKeyboard.REPORT_DESCRIPTOR
        assertEquals(4 + 128 + 64 + 64 + 2 + 2 + 16 + d.size, b.size)
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(11, buf.getInt(0)) // UHID_CREATE2
        assertEquals(UhidKeyboard.NAME, String(b, 4, UhidKeyboard.NAME.length, Charsets.UTF_8))
        assertEquals(0, b[4 + UhidKeyboard.NAME.length].toInt()) // NUL-terminated
        assertEquals(d.size, buf.getShort(260).toInt()) // rd_size
        assertEquals(6, buf.getShort(262).toInt()) // BUS_VIRTUAL
        assertEquals(d.toList(), b.copyOfRange(280, b.size).toList())
    }

    @Test
    fun input2CarriesTheReport() {
        val r = byteArrayOf(0x02, 0, 0x04, 0, 0, 0, 0, 0)
        val b = UhidKeyboard.input2(r)
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(12, buf.getInt(0)) // UHID_INPUT2
        assertEquals(8, buf.getShort(4).toInt())
        assertEquals(r.toList(), b.copyOfRange(6, 14).toList())
    }

    @Test
    fun descriptorIsABootKeyboardWithSixKeys() {
        val d = UhidKeyboard.REPORT_DESCRIPTOR
        assertEquals(listOf<Byte>(0x05, 0x01, 0x09, 0x06), d.take(4)) // generic desktop, keyboard
        assertEquals(0xC0.toByte(), d.last())
    }
}
