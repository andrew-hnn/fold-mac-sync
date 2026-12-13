package io.github.andrewhnn.foldsync.airplay

import com.henry.kite.capture.PcmInput

/**
 * Keeps a PCM stream flowing in real time when its source stalls (a busy shell process, a paused app's mix):
 * a reader thread drains [source] into a ring buffer, and [read] hands out what is buffered, or, when nothing
 * arrives within the requested length's playing time plus [slackMs], that many bytes of silence. Receivers then
 * keep their clock instead of draining their buffer and going quiet for good. A backlog over [maxBacklogMs]
 * (data that piled up behind a stall) is trimmed from the oldest end back to [keepBacklogMs], so latency can't
 * creep up. All sizes stay whole frames of [frameBytes].
 */
internal class PaddedPcmInput(
    private val source: PcmInput,
    private val bytesPerSecond: Int,
    private val frameBytes: Int = 4,
    private val slackMs: Long = 20,
    maxBacklogMs: Long = 300,
    keepBacklogMs: Long = 100,
) : PcmInput {
    private val lock = Object()
    private val maxBacklog = bytesFor(maxBacklogMs)
    private val keepBacklog = bytesFor(keepBacklogMs)
    private val ring = ByteArray(maxBacklog + READ_CHUNK + frameBytes)
    private var head = 0 // next byte to hand out
    private var size = 0 // bytes buffered
    private var eof = false
    @Volatile private var closed = false

    /** Bytes of silence handed out so far. */
    @Volatile var paddedBytes = 0L
        private set

    /** Bytes dropped from backlogs so far. */
    @Volatile var droppedBytes = 0L
        private set

    private val reader = Thread({ pump() }, "foldsync-pcm-pad").apply { isDaemon = true; start() }

    private fun bytesFor(ms: Long): Int = ((bytesPerSecond * ms / 1000) / frameBytes * frameBytes).toInt()

    private fun pump() {
        val chunk = ByteArray(READ_CHUNK)
        try {
            while (!closed) {
                val n = source.read(chunk, 0, chunk.size)
                if (n < 0) break
                if (n == 0) continue
                synchronized(lock) {
                    var tail = (head + size) % ring.size
                    for (i in 0 until n) {
                        ring[tail] = chunk[i]
                        tail = if (tail + 1 == ring.size) 0 else tail + 1
                    }
                    size += n
                    if (size > maxBacklog) {
                        val drop = (size - keepBacklog) / frameBytes * frameBytes
                        head = (head + drop) % ring.size
                        size -= drop
                        droppedBytes += drop
                    }
                    lock.notifyAll()
                }
            }
        } catch (_: Exception) {
            // Source closed or failed: what is buffered is still handed out, then end of stream.
        } finally {
            synchronized(lock) {
                eof = true
                lock.notifyAll()
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val want = length / frameBytes * frameBytes
        if (want == 0) return 0
        val deadline = System.nanoTime() + want * 1_000_000_000L / bytesPerSecond + slackMs * 1_000_000L
        synchronized(lock) {
            while (size < frameBytes && !eof && !closed) {
                val waitNs = deadline - System.nanoTime()
                if (waitNs <= 0) break
                lock.wait(waitNs / 1_000_000, (waitNs % 1_000_000).toInt())
            }
            val n = minOf(want, size) / frameBytes * frameBytes
            if (n > 0) {
                val first = minOf(n, ring.size - head)
                System.arraycopy(ring, head, buffer, offset, first)
                if (n > first) System.arraycopy(ring, 0, buffer, offset + first, n - first)
                head = (head + n) % ring.size
                size -= n
                return n
            }
            if (eof || closed) return -1
        }
        java.util.Arrays.fill(buffer, offset, offset + want, 0)
        paddedBytes += want
        return want
    }

    override fun close() {
        closed = true
        runCatching { source.close() }
        reader.interrupt()
        synchronized(lock) { lock.notifyAll() }
    }

    private companion object {
        const val READ_CHUNK = 4096
    }
}
