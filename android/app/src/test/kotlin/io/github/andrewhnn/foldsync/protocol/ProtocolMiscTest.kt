package io.github.andrewhnn.foldsync.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ProtocolMiscTest {

    @Test
    fun dedup_dropsRepeatsAndOld() {
        val d = Dedup()
        val now = 1_000_000_000L
        assertTrue(d.accept("a", now, now))
        assertFalse(d.accept("a", now, now))
        assertFalse(d.accept("old", now - 10 * 60 * 1000 - 1, now))
        assertTrue(d.accept("edge", now - 10 * 60 * 1000, now))
    }

    @Test
    fun dedup_keepsLast256() {
        val d = Dedup()
        for (i in 0 until 257) assertTrue(d.accept("id$i", 0, 0))
        assertTrue(d.accept("id0", 0, 0)) // evicted, so accepted again
        assertFalse(d.accept("id256", 0, 0))
    }

    @Test
    fun pairingUri_parses() {
        val key = ByteArray(32) { it.toByte() }
        val k = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        val p = PairingUri.parse("foldsync://pair?v=1&id=0f8e-mac&name=Andrew%E2%80%99s%20MacBook+Pro&k=$k")
        assertNotNull(p)
        assertEquals("0f8e-mac", p!!.macDeviceId)
        assertEquals("Andrew’s MacBook Pro", p.macName)
        assertArrayEquals(key, p.pairKey)
    }

    @Test
    fun pairingUri_rejectsBadInput() {
        val k = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32))
        assertNull(PairingUri.parse("foldsync://pair?v=2&id=x&name=y&k=$k"))
        assertNull(PairingUri.parse("https://pair?v=1&id=x&name=y&k=$k"))
        assertNull(PairingUri.parse("foldsync://pair?v=1&id=x&name=y&k=AAAA"))
        assertNull(PairingUri.parse("foldsync://pair?v=1&name=y&k=$k"))
        assertNull(PairingUri.parse("not a uri at all"))
    }

    @Test
    fun message_roundTrip() {
        val m = Message.clip("fold-id", "hi \"there\"\n", ClipSource.TILE)!!
        val p = Message.parse(m.toBytes())!!
        assertEquals(m.id, p.id)
        assertEquals("clip", p.t)
        assertEquals(m.ts, p.ts)
        assertEquals("fold-id", p.from)
        assertEquals("hi \"there\"\n", p.body.getString("text"))
        assertEquals("tile", p.body.getString("source"))
    }

    @Test
    fun message_clipSizeLimit() {
        assertNotNull(Message.clip("f", "a".repeat(32 * 1024), ClipSource.SHARE))
        assertNull(Message.clip("f", "a".repeat(32 * 1024 + 1), ClipSource.SHARE))
    }

    @Test
    fun message_parseRejectsGarbage() {
        assertNull(Message.parse("nope".toByteArray()))
        assertNull(Message.parse("""{"t":"clip"}""".toByteArray()))
    }
}
