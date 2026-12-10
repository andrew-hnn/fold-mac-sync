package io.github.andrewhnn.foldsync.protocol

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException

class AudioFramesTest {

    private val pairKey = ByteArray(32) { it.toByte() }
    private val keys = Crypto.deriveKeys(pairKey)

    /** Shared with the Swift tests (AudioFrameTests.testVector). */
    @Test
    fun vector_pcmFrame() {
        assertEquals("bdec9cf393e450b243ab9fc4079687c494a22b833e1353025f0379f8d2d096f6", keys.foldToMac.toHex())
        val nonce = ByteArray(12) { it.toByte() }
        val frame = AudioFrames.encodeWithNonce(keys.foldToMac, nonce, AudioFrames.TYPE_PCM, hex("1000f0ff"))
        assertEquals(
            "0000002201000102030405060708090a0b29dc20e921d9a9e29e096f5a7e33161a199a06c7b9",
            frame.toHex(),
        )
    }

    @Test
    fun roundTrip_overStream() {
        val pcm = AudioFrames.pcmBytes(ShortArray(AudioFrames.FRAME_SAMPLES) { (it * 37 - 5000).toShort() })
        assertEquals(AudioFrames.FRAME_BYTES, pcm.size)
        val buf = ByteArrayOutputStream()
        buf.write(AudioFrames.encode(keys.foldToMac, AudioFrames.TYPE_START, "call-1".toByteArray()))
        buf.write(AudioFrames.encode(keys.foldToMac, AudioFrames.TYPE_PCM, pcm))
        buf.write(AudioFrames.encode(keys.foldToMac, AudioFrames.TYPE_END))
        val input = DataInputStream(ByteArrayInputStream(buf.toByteArray()))

        val start = AudioFrames.open(keys.foldToMac, AudioFrames.readEnvelope(input)!!)!!
        assertEquals(AudioFrames.TYPE_START, start.type)
        assertEquals("call-1", String(start.payload))
        val p = AudioFrames.open(keys.foldToMac, AudioFrames.readEnvelope(input)!!)!!
        assertEquals(AudioFrames.TYPE_PCM, p.type)
        assertArrayEquals(pcm, p.payload)
        val end = AudioFrames.open(keys.foldToMac, AudioFrames.readEnvelope(input)!!)!!
        assertEquals(AudioFrames.TYPE_END, end.type)
        assertEquals(0, end.payload.size)
        assertNull(AudioFrames.readEnvelope(input)) // clean EOF
    }

    @Test
    fun wrongDirectionKey_failsToOpen() {
        val f = AudioFrames.encode(keys.foldToMac, AudioFrames.TYPE_PCM, ByteArray(4))
        assertNull(AudioFrames.open(keys.macToFold, f.copyOfRange(4, f.size)))
    }

    @Test(expected = IOException::class)
    fun oversizedLength_throws() {
        val bytes = byteArrayOf(0x00, 0x01, 0x00, 0x00) + ByteArray(10)
        AudioFrames.readEnvelope(DataInputStream(ByteArrayInputStream(bytes)))
    }

    @Test(expected = IOException::class)
    fun truncatedFrame_throws() {
        val f = AudioFrames.encode(keys.foldToMac, AudioFrames.TYPE_PCM, ByteArray(8))
        AudioFrames.readEnvelope(DataInputStream(ByteArrayInputStream(f.copyOf(f.size - 3))))
    }

    @Test
    fun pcm_littleEndianAndRms() {
        val s = shortArrayOf(1, -1, 0x1234, Short.MIN_VALUE)
        val b = AudioFrames.pcmBytes(s)
        assertEquals("0100ffff3412" + "0080", b.toHex())
        assertArrayEquals(s, AudioFrames.pcmSamples(b))
        assertEquals(0, AudioFrames.rms(ShortArray(0)))
        assertEquals(1000, AudioFrames.rms(shortArrayOf(1000, -1000, 1000, -1000)))
    }

    @Test
    fun offer_parse() {
        val body = JSONObject()
            .put("addrs", JSONArray(listOf("192.168.1.20", "10.0.0.5", "fe80::1", "host.local", "192.168.1.20", "300.1.1.1")))
            .put("port", 50123)
            .put("call", "abc")
            .put("mic", true)
        val o = AudioOffer.parse(body)
        assertNotNull(o)
        assertEquals(listOf("192.168.1.20", "10.0.0.5"), o!!.addrs)
        assertEquals(50123, o.port)
        assertEquals("abc", o.call)
        assertTrue(o.mic)
        assertFalse(AudioOffer.parse(JSONObject(body.toString()).put("mic", JSONObject.NULL))!!.mic)
        assertNull(AudioOffer.parse(JSONObject(body.toString()).put("port", 0)))
        assertNull(AudioOffer.parse(JSONObject(body.toString()).put("call", "")))
        assertNull(AudioOffer.parse(JSONObject(body.toString()).put("addrs", JSONArray(listOf("fe80::1")))))
        assertNull(AudioOffer.parse(JSONObject().put("port", 1).put("call", "x")))
    }

    @Test
    fun policy_trustsDownlinkWithSound() {
        val p = CaptureSourcePolicy()
        assertEquals(CaptureSourcePolicy.Decision.KEEP, p.onWindow(downRms = 5, upRms = 50))
        assertEquals(CaptureSourcePolicy.Decision.TRUST_DOWNLINK, p.onWindow(downRms = 400, upRms = 800))
        assertTrue(p.settled)
        assertEquals(CaptureSourcePolicy.Decision.KEEP, p.onWindow(downRms = 0, upRms = 900))
    }

    @Test
    fun policy_switchesWhenDownlinkSilentButUplinkTalks() {
        val p = CaptureSourcePolicy()
        assertEquals(CaptureSourcePolicy.Decision.SWITCH_TO_CALL, p.onWindow(downRms = 8, upRms = 821))
    }

    @Test
    fun policy_blindSwitchAfterThreeSilentWindows() {
        val p = CaptureSourcePolicy()
        assertEquals(CaptureSourcePolicy.Decision.KEEP, p.onWindow(0, null))
        assertEquals(CaptureSourcePolicy.Decision.KEEP, p.onWindow(0, null))
        assertEquals(CaptureSourcePolicy.Decision.SWITCH_TO_CALL, p.onWindow(0, null))
    }

    @Test
    fun policy_silentBothKeepsWaiting() {
        val p = CaptureSourcePolicy()
        repeat(10) { assertEquals(CaptureSourcePolicy.Decision.KEEP, p.onWindow(0, 10)) }
    }
}
