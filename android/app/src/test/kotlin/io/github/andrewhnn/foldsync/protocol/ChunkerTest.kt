package io.github.andrewhnn.foldsync.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class ChunkerTest {

    @Test
    fun split_headerAndSizes() {
        val env = ByteArray(45) { it.toByte() }
        val chunks = Chunker.split(env, msgSeq = 7, maxChunkLen = 20)!! // 17-byte payloads
        assertEquals(3, chunks.size)
        chunks.forEachIndexed { i, c ->
            assertEquals(7, c[0].toInt())
            assertEquals(i, c[1].toInt())
            assertEquals(3, c[2].toInt())
        }
        assertEquals(20, chunks[0].size)
        assertEquals(20, chunks[1].size)
        assertEquals(3 + 11, chunks[2].size)
    }

    @Test
    fun split_defaultMtu_singleChunk() {
        val chunks = Chunker.split(ByteArray(10), msgSeq = 0, maxChunkLen = 23 - 3)!!
        assertEquals(1, chunks.size)
        assertEquals(13, chunks[0].size)
    }

    @Test
    fun split_seqWrapsToByte() {
        val chunks = Chunker.split(ByteArray(1), msgSeq = 256 + 5, maxChunkLen = 20)!!
        assertEquals(5, chunks[0][0].toInt())
    }

    @Test
    fun split_tooManyChunks_returnsNull() {
        assertEquals(255, Chunker.split(ByteArray(255 * 17), 0, 20)!!.size)
        assertNull(Chunker.split(ByteArray(255 * 17 + 1), 0, 20))
    }

    @Test
    fun roundTrip_inOrderAndShuffled() {
        val env = Random(1).nextBytes(5000)
        val chunks = Chunker.split(env, 200, 182)!!
        val r = Reassembler()
        val shuffled = chunks.shuffled(Random(2))
        var out: ByteArray? = null
        shuffled.forEachIndexed { i, c ->
            out = r.accept(c, nowMs = 1000)
            if (i < shuffled.size - 1) assertNull(out)
        }
        assertArrayEquals(env, out)
    }

    @Test
    fun reassembler_interleavedSequences() {
        val a = Random(3).nextBytes(100)
        val b = Random(4).nextBytes(100)
        val ca = Chunker.split(a, 1, 40)!!
        val cb = Chunker.split(b, 2, 40)!!
        val r = Reassembler()
        val results = mutableListOf<ByteArray>()
        for (i in ca.indices) {
            r.accept(ca[i], 0)?.let { results += it }
            r.accept(cb[i], 0)?.let { results += it }
        }
        assertEquals(2, results.size)
        assertArrayEquals(a, results[0])
        assertArrayEquals(b, results[1])
    }

    @Test
    fun reassembler_dropsPartialAfterTimeout() {
        val env = Random(5).nextBytes(60)
        val chunks = Chunker.split(env, 9, 23)!!
        val r = Reassembler(timeoutMs = 5000)
        r.accept(chunks[0], nowMs = 0)
        // Rest arrives after 5 s: the old partial is gone, so this is incomplete.
        for (c in chunks.drop(1)) assertNull(r.accept(c, nowMs = 5001))
        // A full resend once that partial has expired too works.
        var out: ByteArray? = null
        for (c in chunks) out = r.accept(c, nowMs = 20_000)
        assertArrayEquals(env, out)
    }

    @Test
    fun reassembler_keepsASlowMessageThatKeepsComing() {
        val env = Random(6).nextBytes(60)
        val r = Reassembler(timeoutMs = 5000)
        var out: ByteArray? = null
        Chunker.split(env, 9, 23)!!.forEachIndexed { i, c -> out = r.accept(c, nowMs = i * 4000L) }
        assertArrayEquals(env, out)
    }

    @Test
    fun reassembler_ignoresMalformed() {
        val r = Reassembler()
        assertNull(r.accept(byteArrayOf(1, 0), 0))
        assertNull(r.accept(byteArrayOf(1, 0, 0, 9), 0)) // count 0
        assertNull(r.accept(byteArrayOf(1, 3, 2, 9), 0)) // index >= count
    }
}
