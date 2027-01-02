package io.github.andrewhnn.foldsync.handoff

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.util.UUID

class ContinuityWireTest {
    private fun hex(text: String) = text.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    @Test fun offerIsWhatThePhoneAccepted() {
        // task 77 in package "a.b", in front, last used at 300, can be handed off
        assertArrayEquals(
            hex("0a 12 12 10 08 4d 12 03 61 2e 62 18 01 20 ac 02 2a 02 08 01"),
            ContinuityWire.offer(77, "a.b", 300),
        )
        assertArrayEquals(hex("0a 00"), ContinuityWire.nothing())
    }

    @Test fun answerCarriesTheAddress() {
        assertArrayEquals(hex("1a 0b 08 00 10 4d 1a 05 12 03 61 3a 62"), ContinuityWire.page(77, "a:b"))
        assertArrayEquals(hex("1a 04 08 02 10 4d"), ContinuityWire.failed(77, 2))
    }

    @Test fun answerCarriesTheComponent() {
        // With extras, always: without them Android's system process crashed.
        assertArrayEquals(hex("1a 0f 08 00 10 4d 1a 09 0a 03 61 2f 62 1a 02 01 02"), ContinuityWire.app(77, "a/b", byteArrayOf(1, 2)))
        assertThrows(IllegalArgumentException::class.java) { ContinuityWire.app(77, "a/b", ByteArray(0)) }
    }

    @Test fun onlyARequestNamesATask() {
        assertEquals(77, ContinuityWire.requested(hex("12 02 08 4d")))
        assertEquals(Int.MAX_VALUE, ContinuityWire.requested(hex("12 06 08 ff ff ff ff 07")))
        assertEquals("a field left out is 0", 0, ContinuityWire.requested(hex("12 00")))
        assertNull(ContinuityWire.requested(ContinuityWire.offer(77, "a.b", 300)))
        for (broken in listOf("12 05 08", "12", "ff ff", "13", "10 01")) assertNull(broken, ContinuityWire.requested(hex(broken)))
        assertNull(ContinuityWire.requested(ByteArray(0)))
    }

    @Test fun framesAreReadBackAndBadOnesRefused() {
        val two = ContinuityWire.frame(5, 1, byteArrayOf(1, 2)) + ContinuityWire.frame(6, 2, ByteArray(0))
        val input = DataInputStream(two.inputStream())
        val (type, message) = ContinuityWire.read(input)
        assertEquals(5, type)
        assertArrayEquals(byteArrayOf(1, 2), message)
        assertEquals(6, ContinuityWire.read(input).first)
        assertThrows(EOFException::class.java) { ContinuityWire.read(input) }
        assertThrows(IOException::class.java) { ContinuityWire.read(DataInputStream(hex("00 00 00 05 00 00 00 01 ff ff ff ff").inputStream())) }
    }

    @Test fun onlyBrowsersOnTheMacHandOverAPage() {
        for (name in listOf("Safari", "Google Chrome", "Google Chrome Canary", "Arc", "Firefox")) assertTrue(name, TaskbarHandoff.isBrowser(name))
        for (name in listOf("Notion", "Spotify", "Safari Notes")) assertFalse(name, TaskbarHandoff.isBrowser(name))
    }

    @Test fun otherMacAppsGoToTheTaskbarAsTheirAndroidApp() {
        val apps = listOf("notion.id" to "Notion", "com.zing.zalo" to "Zalo", "own" to "Bridge")
        fun appFor(app: String, pkg: String? = null) =
            TaskbarHandoff.appFor(MacHandoffMessages.Offer(UUID.randomUUID(), app, pkg = pkg), apps, "own")
        assertEquals("com.zing.zalo", appFor("Notion", "com.zing.zalo"))
        assertEquals("the named one isn't here", "notion.id", appFor("notion", "a.b"))
        assertEquals("com.zing.zalo", appFor("ZALO"))
        assertNull(appFor("Calculator", "com.sec.android.app.popupcalculator"))
        assertNull(appFor("Bridge"))
        assertNull(appFor("Notes", "own"))
    }
}
