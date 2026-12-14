package io.github.andrewhnn.foldsync.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BitrateControlTest {
    /** A link of fixed speed and round trip with a 1 MB send buffer, fed by an encoder that obeys the rate. */
    private class Link(val c: BitrateControl, val rttMs: Long, val bufferBytes: Long = 1 shl 20) {
        var now = 0L
        var written = 0L
        private var sent = 0.0
        private val sentAt = ArrayDeque<Pair<Long, Long>>()
        private var acked = 0L
        val queued get() = written - acked
        var maxQueued = 0L

        fun run(ms: Long, bps: Long, use: Double = 1.0) {
            val end = now + ms
            while (now < end) {
                now += 16
                written += minOf((c.rate * use * 16 / 8_000).toLong(), bufferBytes - queued)
                sent = minOf(written.toDouble(), sent + bps * 16 / 8_000.0)
                sentAt.addLast(now to sent.toLong())
                while (sentAt.isNotEmpty() && sentAt.first().first <= now - rttMs) acked = sentAt.removeFirst().second
                maxQueued = maxOf(maxQueued, queued)
                c.sample(now, written, queued)
            }
        }
    }

    @Test fun fastLanStaysAtMax() {
        val l = Link(BitrateControl(12_000_000), rttMs = 8)
        l.run(30_000, 200_000_000)
        assertEquals(12_000_000, l.c.rate)
    }

    @Test fun slowLinkGetsARateItCanCarry() {
        val l = Link(BitrateControl(12_000_000), rttMs = 160)
        l.run(10_000, 3_000_000)
        assertTrue("rate ${l.c.rate}", l.c.rate in 1_000_000..3_800_000)
        // The queue stays well below the full 1 MB buffer afterwards.
        l.maxQueued = 0
        l.run(60_000, 3_000_000)
        assertTrue("queued ${l.maxQueued}", l.maxQueued < 400_000)
        assertTrue("rate ${l.c.rate}", l.c.rate >= 1_200_000)
    }

    @Test fun longRoundTripAloneIsNotCongestion() {
        val l = Link(BitrateControl(3_000_000), rttMs = 320)
        l.run(30_000, 100_000_000)
        assertEquals(12_000_000, l.c.rate)
    }

    @Test fun recoversWhenTheLinkDoes() {
        val l = Link(BitrateControl(12_000_000), rttMs = 40)
        l.run(10_000, 2_000_000)
        assertTrue("rate ${l.c.rate}", l.c.rate < 4_000_000)
        l.run(40_000, 100_000_000)
        assertEquals(12_000_000, l.c.rate)
    }

    @Test fun shortGapDoesNotLowerTheRate() {
        val l = Link(BitrateControl(12_000_000), rttMs = 8)
        l.run(2_000, 100_000_000)
        l.run(100, 0)
        l.run(2_000, 100_000_000)
        assertEquals(12_000_000, l.c.rate)
    }

    @Test fun deadLinkGoesToTheMinimum() {
        val l = Link(BitrateControl(12_000_000), rttMs = 40)
        l.run(5_000, 0)
        assertEquals(1_000_000, l.c.rate)
    }

    @Test fun stillScreenDoesNotChangeTheRate() {
        val l = Link(BitrateControl(3_000_000), rttMs = 160)
        l.run(60_000, 50_000_000, use = 0.02)
        assertEquals(3_000_000, l.c.rate)
    }

    @Test fun tailnetAddresses() {
        assertTrue(BitrateControl.isTailnet("100.64.1.2"))
        assertTrue(BitrateControl.isTailnet("100.127.149.128"))
        assertFalse(BitrateControl.isTailnet("100.128.0.1"))
        assertFalse(BitrateControl.isTailnet("192.168.1.20"))
    }
}
