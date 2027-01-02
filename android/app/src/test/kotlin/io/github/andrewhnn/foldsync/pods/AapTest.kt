package io.github.andrewhnn.foldsync.pods

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Frames as AirPods Max sent them on 2 Jan 2027, unless a test says otherwise. */
class AapTest {
    private fun hex(s: String) = s.trim().split(" ").map { it.toInt(16).toByte() }.toByteArray()
    private fun parse(s: String) = Aap.parse(hex(s))

    @Test fun battery() {
        assertEquals(listOf(PodsEvent.Battery(9, false)), parse("04 00 04 00 04 00 01 01 01 09 02 01"))
        assertEquals(listOf(PodsEvent.Battery(71, true)), parse("04 00 04 00 04 00 01 01 01 47 01 01"))
    }

    @Test fun batteryThatMakesNoSenseIsIgnored() {
        assertTrue(parse("04 00 04 00 04 00 01 01 01 FF 02 01").isEmpty()) // 255 percent
        assertTrue(parse("04 00 04 00 04 00 01 01 01 00 04 01").isEmpty()) // part absent
        assertTrue(parse("04 00 04 00 04 00 03 04 01 32 02 01").isEmpty()) // says three parts, has one
    }

    @Test fun worn() {
        assertEquals(listOf(PodsEvent.Worn(true)), parse("04 00 04 00 06 00 00 00"))
        assertEquals(listOf(PodsEvent.Worn(false)), parse("04 00 04 00 06 00 01 00"))
        assertEquals(listOf(PodsEvent.Worn(false)), parse("04 00 04 00 06 00 01 01"))
    }

    @Test fun noiseMode() {
        assertEquals(listOf(PodsEvent.Mode(NoiseMode.CANCELLATION)), parse("04 00 04 00 09 00 0D 02 00 00 00"))
        assertTrue(parse("04 00 04 00 09 00 0D 04 00 00 00").isEmpty()) // adaptive: not on these
        assertTrue(parse("04 00 04 00 09 00 1F 50 50 00 00").isEmpty()) // another setting
        assertArrayEquals(hex("04 00 04 00 09 00 0D 03 00 00 00"), Aap.setMode(NoiseMode.TRANSPARENCY))
    }

    @Test fun severalFramesInOneRead() {
        assertEquals(
            listOf(PodsEvent.Worn(false), PodsEvent.Mode(NoiseMode.OFF), PodsEvent.Battery(12, false)),
            parse("04 00 04 00 06 00 01 01 04 00 04 00 09 00 0D 01 00 00 00 04 00 04 00 04 00 01 01 01 0C 02 01"),
        )
    }

    @Test fun cutOffAndUnknownFramesDoNothing() {
        for (s in listOf("04", "04 00 04 00 06", "04 00 04 00 06 00 01", "04 00 04 00 04 00", "04 00 04 00 09 00 0D 02",
            "01 00 04 00 00 00 01 00 03 00 04 00", "04 00 04 00 17 00 04 00 04 00 06 00 00 00")) {
            assertTrue(s, parse(s).isEmpty())
        }
        assertTrue(Aap.parse(ByteArray(0)).isEmpty())
    }

    @Test fun model() {
        val info = "\u0002\u0005\u0000\u0004\u0000My A2096 cans\u0000A2096\u0000Apple Inc.\u0000SERIAL\u0000"
        val frame = hex("04 00 04 00 1D 00") + info.toByteArray(Charsets.ISO_8859_1)
        assertEquals(listOf(PodsEvent.Model("A2096")), Aap.parse(frame))
        assertTrue(Aap.isMax("A2096"))
        assertTrue(!Aap.isMax("A3047")) // AirPods Pro 2
    }
}
