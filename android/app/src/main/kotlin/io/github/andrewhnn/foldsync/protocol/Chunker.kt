package io.github.andrewhnn.foldsync.protocol

/**
 * BLE chunking from docs/protocol.md: every chunk is [msgSeq u8][index u8][count u8][payload...],
 * index is 0-based, count is the total number of chunks (1..255).
 */
object Chunker {
    const val HEADER_LEN = 3
    const val MAX_CHUNKS = 255

    /**
     * Splits [envelope] into chunks of at most [maxChunkLen] bytes (header included).
     * Returns null if it would need more than 255 chunks.
     */
    fun split(envelope: ByteArray, msgSeq: Int, maxChunkLen: Int): List<ByteArray>? {
        val payloadLen = maxChunkLen - HEADER_LEN
        require(payloadLen > 0) { "chunk length too small" }
        val count = maxOf(1, (envelope.size + payloadLen - 1) / payloadLen)
        if (count > MAX_CHUNKS) return null
        return List(count) { i ->
            val start = i * payloadLen
            val end = minOf(envelope.size, start + payloadLen)
            ByteArray(HEADER_LEN + (end - start)).also {
                it[0] = msgSeq.toByte()
                it[1] = i.toByte()
                it[2] = count.toByte()
                System.arraycopy(envelope, start, it, HEADER_LEN, end - start)
            }
        }
    }
}

/** Reassembles chunks from one sender. Not thread-safe; call from one thread. */
class Reassembler(private val timeoutMs: Long = 15_000) {
    private class Partial(val count: Int) {
        /** When its last chunk came: a large message on a slow link may take long, as long as it keeps coming. */
        var heardAt = 0L
        val parts = arrayOfNulls<ByteArray>(count)
        var received = 0
    }

    private val partials = HashMap<Int, Partial>()

    /** Feeds one chunk; returns the complete envelope when the last missing chunk arrives. */
    fun accept(chunk: ByteArray, nowMs: Long): ByteArray? {
        partials.entries.removeAll { nowMs - it.value.heardAt > timeoutMs }
        if (chunk.size < Chunker.HEADER_LEN) return null
        val seq = chunk[0].toInt() and 0xFF
        val index = chunk[1].toInt() and 0xFF
        val count = chunk[2].toInt() and 0xFF
        if (count == 0 || index >= count) return null
        val payload = chunk.copyOfRange(Chunker.HEADER_LEN, chunk.size)
        if (count == 1) {
            partials.remove(seq)
            return payload
        }
        var p = partials[seq]
        if (p == null || p.count != count) {
            p = Partial(count)
            partials[seq] = p
        }
        p.heardAt = nowMs
        if (p.parts[index] == null) p.received++
        p.parts[index] = payload
        if (p.received < count) return null
        partials.remove(seq)
        val out = ByteArray(p.parts.sumOf { it!!.size })
        var pos = 0
        for (part in p.parts) {
            System.arraycopy(part!!, 0, out, pos, part.size)
            pos += part.size
        }
        return out
    }

    fun clear() = partials.clear()
}
