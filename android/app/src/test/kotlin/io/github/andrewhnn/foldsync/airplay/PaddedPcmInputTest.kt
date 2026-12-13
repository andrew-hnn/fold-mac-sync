package io.github.andrewhnn.foldsync.airplay

import com.henry.kite.capture.PcmInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class PaddedPcmInputTest {
    /** A source fed by the test; an empty array ends the stream. */
    private class FakeSource : PcmInput {
        val chunks = LinkedBlockingQueue<ByteArray>()
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val chunk = chunks.poll(5, TimeUnit.SECONDS) ?: return 0
            if (chunk.isEmpty()) return -1
            System.arraycopy(chunk, 0, buffer, offset, chunk.size)
            return chunk.size
        }
        override fun close() { chunks.offer(ByteArray(0)) }
    }

    // 40 kB/s: 400 bytes are 10 ms of audio.
    private val rate = 40_000

    @Test
    fun passesDataThrough() {
        val src = FakeSource()
        val pad = PaddedPcmInput(src, rate)
        src.chunks.offer(ByteArray(400) { 7 })
        val out = ByteArray(400)
        var got = 0
        while (got < 400) got += pad.read(out, got, 400 - got)
        assertTrue(out.all { it == 7.toByte() })
        assertEquals(0L, pad.paddedBytes)
        pad.close()
    }

    @Test
    fun padsSilenceWhenTheSourceStalls() {
        val src = FakeSource()
        val pad = PaddedPcmInput(src, rate, slackMs = 5)
        val out = ByteArray(400) { 9 }
        val started = System.nanoTime()
        val n = pad.read(out, 0, 400)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(400, n)
        assertTrue(out.all { it == 0.toByte() })
        assertEquals(400L, pad.paddedBytes)
        // Paced to real time: waits about the 10 ms the chunk would play, not forever and not zero.
        assertTrue("took $tookMs ms", tookMs in 8..500)
        pad.close()
    }

    @Test
    fun endsAfterBufferedDataWhenTheSourceEnds() {
        val src = FakeSource()
        val pad = PaddedPcmInput(src, rate)
        src.chunks.offer(ByteArray(8) { 1 })
        src.chunks.offer(ByteArray(0))
        Thread.sleep(50)
        val out = ByteArray(400)
        assertEquals(8, pad.read(out, 0, 400))
        assertEquals(-1, pad.read(out, 0, 400))
    }

    @Test
    fun trimsABacklogToTheNewestAudio() {
        val src = FakeSource()
        // Backlog cap 100 ms (4000 bytes), kept 20 ms (800 bytes).
        val pad = PaddedPcmInput(src, rate, maxBacklogMs = 100, keepBacklogMs = 20)
        repeat(3) { i -> src.chunks.offer(ByteArray(2000) { (i + 1).toByte() }) }
        Thread.sleep(100)
        val out = ByteArray(4000)
        val n = pad.read(out, 0, 4000)
        assertEquals(800, n)
        assertEquals(5200L, pad.droppedBytes)
        assertTrue(out.take(n).all { it == 3.toByte() })
        pad.close()
    }

    @Test
    fun keepsWholeFrames() {
        val src = FakeSource()
        val pad = PaddedPcmInput(src, rate)
        src.chunks.offer(ByteArray(6) { 2 })
        Thread.sleep(50)
        val out = ByteArray(400)
        assertEquals(4, pad.read(out, 0, 400))
        pad.close()
    }
}
