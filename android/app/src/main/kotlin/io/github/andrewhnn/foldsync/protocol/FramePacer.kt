package io.github.andrewhnn.foldsync.protocol

/**
 * "Smooth" playback: renders frames at an even cadence [bufferUs] behind their arrival, so a gap in
 * delivery shorter than the buffer is not visible. Pure logic (times in microseconds, any clock for
 * `now`, the sender's clock for `pts`); the Mac has the same class (FramePacer.swift) with the same tests.
 *
 * - The first frame is scheduled at now + buffer; each later one at the same offset from its pts.
 * - A frame whose slot has already passed (a stall longer than the buffer) re-anchors: it is shown
 *   at now + buffer and later frames follow it.
 * - If frames arrive early by more than 1.5 x buffer (latency crept up, e.g. the first frame was
 *   itself late), the offset shrinks by at most 1 ms per frame, so the delay returns to the buffer
 *   without a visible jump.
 * - Render times never go backwards.
 */
class FramePacer(private val bufferUs: Long) {
    private var offset: Long? = null
    private var last = Long.MIN_VALUE

    /** Re-anchors on the next frame (new stream or decoder). */
    fun reset() {
        offset = null
        last = Long.MIN_VALUE
    }

    /** When to show the frame with [ptsUs] that is ready at [nowUs]. */
    fun schedule(ptsUs: Long, nowUs: Long): Long {
        var off = offset ?: (nowUs + bufferUs - ptsUs)
        var t = ptsUs + off
        val target = nowUs + bufferUs
        if (t < nowUs) {
            off = target - ptsUs
            t = target
        } else if (t > target + bufferUs / 2) {
            off -= minOf(t - target, MAX_STEP_US)
            t = ptsUs + off
        }
        offset = off
        if (t <= last) t = last + 1
        last = t
        return t
    }

    companion object {
        const val MAX_STEP_US = 1_000L
    }
}
