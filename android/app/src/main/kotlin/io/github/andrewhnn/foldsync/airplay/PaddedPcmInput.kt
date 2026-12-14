package io.github.andrewhnn.foldsync.airplay

import com.henry.kite.capture.PcmInput

/**
 * A jitter buffer between the shell capture pipe and the AirPlay sender. The AirPlay 2 sync beat ties the
 * receiver's timeline to how much audio has been sent, so uneven delivery from capture (a busy shell process,
 * scheduling) is heard as hiccups. This class holds back [delayMs] of audio first, then hands it out at an exactly
 * steady real-time pace: stalls shorter than the delay are absorbed without a sound.
 *
 * If the buffer runs dry (the source stopped, e.g. a paused app's mix) the missing part of a read is silence, so
 * receivers keep their clock instead of going quiet for good. If audio piles up more than [maxExtraMs] past the
 * delay (clock drift, a burst after a stall) the oldest is dropped back to the delay. [onEvent] reports both.
 * All sizes stay whole frames of [frameBytes].
 */
internal class PaddedPcmInput(
    private val source: PcmInput,
    private val bytesPerSecond: Int,
    private val frameBytes: Int = 4,
    delayMs: Long = 1_000,
    maxExtraMs: Long = 500,
    private val onEvent: (String) -> Unit = {},
) : PcmInput {
    private val lock = Object()
    private val delayBytes = bytesFor(delayMs)
    private val maxBytes = delayBytes + bytesFor(maxExtraMs)
    private val ring = ByteArray(maxBytes + READ_CHUNK + frameBytes)
    private var head = 0 // next byte to hand out
    private var size = 0 // bytes buffered
    private var eof = false
    @Volatile private var closed = false

    private var startNanos = 0L // when paced output began; 0 until the delay has filled
    private var handedOut = 0L // bytes handed out since then
    private var dry = false // in an underrun (only touched by the reading thread)
    private var dryFrom = 0L

    /** Bytes of silence handed out so far. */
    @Volatile var paddedBytes = 0L
        private set

    /** Bytes dropped from backlogs so far. */
    @Volatile var droppedBytes = 0L
        private set

    private val reader = Thread({ pump() }, "foldsync-pcm-jitter").apply { isDaemon = true; start() }

    private fun bytesFor(ms: Long): Int = ((bytesPerSecond * ms / 1000) / frameBytes * frameBytes).toInt()

    private fun ms(bytes: Long) = bytes * 1000 / bytesPerSecond

    private fun pump() {
        // Stub on the JVM (unit tests); urgent-audio priority on the device.
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val chunk = ByteArray(READ_CHUNK)
        try {
            while (!closed) {
                val n = source.read(chunk, 0, chunk.size)
                if (n < 0) break
                if (n == 0) continue
                var dropped = 0
                synchronized(lock) {
                    var tail = (head + size) % ring.size
                    for (i in 0 until n) {
                        ring[tail] = chunk[i]
                        tail = if (tail + 1 == ring.size) 0 else tail + 1
                    }
                    size += n
                    if (size > maxBytes) {
                        dropped = (size - delayBytes) / frameBytes * frameBytes
                        head = (head + dropped) % ring.size
                        size -= dropped
                        droppedBytes += dropped
                    }
                    lock.notifyAll()
                }
                if (dropped > 0) onEvent("backlog: dropped ${ms(dropped.toLong())} ms")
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
        var padded = 0
        synchronized(lock) {
            if (startNanos == 0L) {
                // Fill the delay first (or take what there is if the source already ended).
                while (size < delayBytes && !eof && !closed) lock.wait(50)
                if (size == 0 && (eof || closed)) return -1
                startNanos = System.nanoTime()
            }
            // Pace: this read starts at handedOut's playing time after the start.
            while (!closed) {
                val dueNanos = startNanos + handedOut * 1_000_000_000L / bytesPerSecond
                val waitNs = dueNanos - System.nanoTime()
                if (waitNs <= 0) break
                lock.wait(waitNs / 1_000_000, (waitNs % 1_000_000).toInt())
            }
            if (closed || (eof && size < frameBytes)) return -1
            val n = minOf(want, size) / frameBytes * frameBytes
            if (n > 0) {
                val first = minOf(n, ring.size - head)
                System.arraycopy(ring, head, buffer, offset, first)
                if (n > first) System.arraycopy(ring, 0, buffer, offset + first, n - first)
                head = (head + n) % ring.size
                size -= n
            }
            if (n < want) {
                java.util.Arrays.fill(buffer, offset + n, offset + want, 0)
                padded = want - n
                paddedBytes += padded
            }
            handedOut += want
        }
        if (padded > 0 && !dry) {
            dry = true
            dryFrom = paddedBytes - padded
        } else if (padded == 0 && dry) {
            dry = false
            onEvent("underrun: filled ${ms(paddedBytes - dryFrom)} ms with silence")
        }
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
