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

    /** Reads in 400-byte pieces, as the sender does with its packet-sized chunks. */
    private fun readFully(input: PcmInput, out: ByteArray): Int {
        var got = 0
        while (got < out.size) {
            val n = input.read(out, got, minOf(400, out.size - got))
            if (n < 0) return if (got == 0) -1 else got
            got += n
        }
        return got
    }

    @Test
    fun waitsForTheDelayThenPassesDataThrough() {
        val src = FakeSource()
        val jitter = PaddedPcmInput(src, rate, delayMs = 50)
        src.chunks.offer(ByteArray(1000) { 7 }) // 25 ms: not enough yet
        val out = ByteArray(400)
        val started = System.nanoTime()
        Thread { Thread.sleep(80); src.chunks.offer(ByteArray(1200) { 7 }) }.start()
        assertEquals(400, jitter.read(out, 0, 400))
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("held back until 50 ms buffered, took $tookMs ms", tookMs >= 70)
        assertTrue(out.all { it == 7.toByte() })
        assertEquals(0L, jitter.paddedBytes)
        jitter.close()
    }

    @Test
    fun handsOutAtRealTimePace() {
        val src = FakeSource()
        val jitter = PaddedPcmInput(src, rate, delayMs = 10)
        src.chunks.offer(ByteArray(4000) { 1 }) // 100 ms
        val out = ByteArray(400)
        jitter.read(out, 0, 400) // starts the clock
        val started = System.nanoTime()
        repeat(5) { jitter.read(out, 0, 400) } // 50 ms more of audio
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $tookMs ms for 50 ms of audio", tookMs in 40..300)
        jitter.close()
    }

    @Test
    fun absorbsAStallShorterThanTheDelay() {
        val src = FakeSource()
        val jitter = PaddedPcmInput(src, rate, delayMs = 100)
        src.chunks.offer(ByteArray(4000) { 1 }) // 100 ms buffered, then a 60 ms stall
        Thread { Thread.sleep(60); src.chunks.offer(ByteArray(4000) { 1 }) }.start()
        val out = ByteArray(6000) // 150 ms
        assertEquals(6000, readFully(jitter, out))
        assertEquals(0L, jitter.paddedBytes)
        assertTrue(out.all { it == 1.toByte() })
        jitter.close()
    }

    @Test
    fun fillsAnUnderrunWithSilenceAndReportsIt() {
        val src = FakeSource()
        val events = mutableListOf<String>()
        val jitter = PaddedPcmInput(src, rate, delayMs = 10) { synchronized(events) { events.add(it) } }
        src.chunks.offer(ByteArray(400) { 5 })
        val out = ByteArray(1200)
        assertEquals(1200, readFully(jitter, out))
        assertTrue(out.take(400).all { it == 5.toByte() })
        assertTrue(out.drop(400).all { it == 0.toByte() })
        assertEquals(800L, jitter.paddedBytes)
        src.chunks.offer(ByteArray(400) { 6 })
        Thread.sleep(30)
        readFully(jitter, ByteArray(400))
        assertTrue(events.toString(), events.any { it.startsWith("underrun") })
        jitter.close()
    }

    @Test
    fun dropsABacklogBackToTheDelay() {
        val src = FakeSource()
        // Delay 20 ms (800 bytes), extra 30 ms: more than 2000 bytes buffered is cut back to 800.
        val jitter = PaddedPcmInput(src, rate, delayMs = 20, maxExtraMs = 30)
        repeat(3) { i -> src.chunks.offer(ByteArray(1000) { (i + 1).toByte() }) }
        Thread.sleep(100)
        val out = ByteArray(800)
        assertEquals(800, jitter.read(out, 0, 800))
        assertEquals(2200L, jitter.droppedBytes)
        assertTrue(out.all { it == 3.toByte() })
        jitter.close()
    }

    @Test
    fun endsAfterBufferedDataWhenTheSourceEnds() {
        val src = FakeSource()
        val jitter = PaddedPcmInput(src, rate, delayMs = 100)
        src.chunks.offer(ByteArray(8) { 1 })
        src.chunks.offer(ByteArray(0))
        val out = ByteArray(400)
        assertEquals(400, jitter.read(out, 0, 400)) // 8 bytes, then silence to keep the read whole
        assertEquals(-1, jitter.read(out, 0, 400))
    }
}
