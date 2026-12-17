package io.github.andrewhnn.foldsync.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ScreenProtoTest {
    private val pairKey = ByteArray(32) { it.toByte() }
    private val salt = ByteArray(16) { (0xA0 + it).toByte() }

    // Vectors from Python `cryptography` (HKDF + AESGCM); the Swift tests use the same ones.
    @Test fun sessionKeys() {
        val keys = Crypto.deriveKeys(pairKey)
        assertEquals("e9968b4661989b2de5c142d1730e4b4265cb38afecf963bb2c88252fd65c96cb",
            ScreenProto.sessionKey(keys.foldToMac, salt).toHex())
        assertEquals("2fea6f2eee492477560e59aa404dd8e8e6b787bd13c96b779ec6de7ad98f48be",
            ScreenProto.sessionKey(keys.macToFold, salt).toHex())
    }

    // Universal Control over Bluetooth; same vector in the Swift ScreenTests.
    @Test fun bleKey() {
        assertEquals("9c9c23324ec315a19a1f6803fb9efd50d4d54d3a45e592ac1027739706a10ae2",
            ScreenProto.bleKey(ByteArray(32) { it.toByte() }).toHex())
    }

    @Test fun counterNonceVectors() {
        val k = ScreenProto.sessionKey(Crypto.deriveKeys(pairKey).foldToMac, salt)
        val c = ScreenProto.CounterCipher(k)
        val plain = byteArrayOf(0x30) + "hi".toByteArray()
        assertEquals("9a1d0e99609e45472772eb69fb84db7d29e5f3", c.seal(plain).toHex())
        assertEquals("13e59e24e32802b2df618f0b362c55b32badef", c.seal(plain).toHex())
    }

    @Test fun framesRoundTripAndRejectReorder() {
        val k = ByteArray(32) { 7 }
        val out = ByteArrayOutputStream()
        val w = ScreenProto.FrameWriter(out, ScreenProto.CounterCipher(k))
        w.write(ScreenProto.TOUCH, ScreenProto.touch(ScreenProto.TOUCH_MOVE, 0, 0.25f, 0.75f))
        w.write(ScreenProto.TEXT, "xin chào".toByteArray())
        val r = ScreenProto.FrameReader(ByteArrayInputStream(out.toByteArray()), ScreenProto.CounterCipher(k))
        val (t1, p1) = r.read()
        assertEquals(ScreenProto.TOUCH, t1)
        assertEquals(ScreenProto.Touch(2, 0, 0.25f, 0.75f), ScreenProto.parseTouch(p1))
        val (t2, p2) = r.read()
        assertEquals(ScreenProto.TEXT, t2)
        assertEquals("xin chào", String(p2))

        // Second frame read with a fresh cipher (counter 0) must fail: no replay or reordering.
        val bytes = out.toByteArray()
        val firstLen = java.nio.ByteBuffer.wrap(bytes).int
        val second = bytes.copyOfRange(4 + firstLen + 4, bytes.size)
        assertNull(ScreenProto.CounterCipher(k).open(second))
    }

    @Test fun payloadCodecs() {
        val cfg = ScreenProto.parseVideoConfig(ScreenProto.videoConfig(2176, 1812, byteArrayOf(0, 0, 0, 1, 0x67)))!!
        assertEquals(2176, cfg.w); assertEquals(1812, cfg.h)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x67), cfg.csd)
        val f = ByteArray(ScreenProto.FRAME_HEADER + 2)
        ScreenProto.frameHeader(f, true, 123456789L)
        val vf = ScreenProto.parseVideoFrame(f)!!
        assertEquals(true, vf.key); assertEquals(123456789L, vf.ptsUs); assertEquals(9, vf.offset)
        assertEquals(ScreenProto.Scroll(0.5f, 0.5f, -1f, 2.5f), ScreenProto.parseScroll(ScreenProto.scroll(0.5f, 0.5f, -1f, 2.5f)))
        assertEquals(16, ScreenProto.decodeSalt("oKGio6SlpqeoqaqrrK2urw")!!.size)
    }

    @Test fun penPayloadKeepsTheLegacyTouchPrefix() {
        val payload = ScreenProto.penTouch(
            ScreenProto.TOUCH_MOVE, 0.25f, 0.75f, ScreenProto.TOOL_PEN, 0.5f, 0.5f, -0.5f
        )
        assertEquals("02003e8000003f400000013f0000003f000000bf000000", payload.toHex())
        assertEquals(ScreenProto.Touch(ScreenProto.TOUCH_MOVE, 0, 0.25f, 0.75f), ScreenProto.parseTouch(payload))
    }

    @Test fun viewCodec() {
        assertEquals("mirror", ScreenProto.parseView(ScreenProto.view(ScreenProto.VIEW_MIRROR)))
        assertEquals("extend", ScreenProto.parseView("{\"view\":\"extend\"}".toByteArray()))
        assertNull(ScreenProto.parseView("{\"view\":\"tv\"}".toByteArray()))
        assertNull(ScreenProto.parseView("nope".toByteArray()))
        // Same bytes the Mac sends/parses (ExtendView.payload).
        assertEquals("{\"view\":\"mirror\"}", String(ScreenProto.view("mirror")))
    }

    @Test fun pointerPayload() {
        // Same bytes as the Mac's UniversalControlTests.testPointerPayloadRoundTripMatchesAndroid.
        val b = ScreenProto.pointer(1, 0.25f, 1f)
        assertEquals("013e8000003f800000", b.joinToString("") { "%02x".format(it) })
        assertEquals(ScreenProto.Pointer(1, 0.25f, 1f), ScreenProto.parsePointer(b))
        assertNull(ScreenProto.parsePointer(byteArrayOf(1, 2, 3)))
        assertNull(ScreenProto.parsePointer(ScreenProto.pointer(0, Float.NaN, 0f)))
    }

    @Test
    fun pointerMoveRoundTripsAndExitIsAFloat() {
        val b = ScreenProto.pointerMove(1, -3.5f, 12f, 1)
        assertEquals(10, b.size)
        assertEquals(ScreenProto.PointerMove(1, -3.5f, 12f, 1), ScreenProto.parsePointerMove(b))
        assertNull(ScreenProto.parsePointerMove(ScreenProto.pointerMove(0, 1f, 1f, 7)))
        assertNull(ScreenProto.parsePointerMove(byteArrayOf(1, 2)))
        assertArrayEquals(byteArrayOf(0x3F, 0x00, 0x00, 0x00), ScreenProto.pointerExit(0.5f))
    }
}
