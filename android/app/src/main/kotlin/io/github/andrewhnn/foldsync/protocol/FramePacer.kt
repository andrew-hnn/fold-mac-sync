package io.github.andrewhnn.foldsync.protocol

/**
 * "Smooth" playback: frames are shown at the cadence of their pts, a small, self-adjusting delay
 * behind their arrival, so that the Wi-Fi's periodic delivery gaps (~100 ms on the Mac's AWDL) are
 * not visible. Pure logic, times in microseconds (`now` on any local clock, `pts` on the sender's).
 * The Mac has the same class (FramePacer.swift) with the same tests.
 *
 * Rules:
 * - Show time = pts + offset. The first frame sets offset so it is shown [startBufferUs] after now.
 * - A frame whose show time has already passed (a gap longer than the delay) is shown now, and the
 *   offset moves by the lateness: the frames after it keep their spacing, nothing is dropped or
 *   bunched, and the delay has grown by exactly what the gap needed.
 * - Every [windowUs], the smallest slack seen (show time - arrival) is compared with [marginUs]:
 *   the offset then moves towards it by at most [stepUs] per frame (a 1 ms change per 16.7 ms frame
 *   is invisible), shrinking the delay when the gaps get shorter, growing it when slack was tight.
 *   The delay of an on-time frame never grows past [maxUs] (gaps longer than that do show).
 * - Show times never go backwards.
 */
class FramePacer(
    private val startBufferUs: Long,
    private val maxUs: Long = 300_000,
    private val marginUs: Long = 8_000,
    private val windowUs: Long = 3_000_000,
    private val stepUs: Long = 1_000,
) {
    private var offset: Long? = null
    private var last = Long.MIN_VALUE
    private var windowStart = 0L
    private var minSlack = Long.MAX_VALUE
    private var maxSlack = Long.MIN_VALUE
    private var pending = 0L
    /** Smallest arrival delay (now - pts) over this and the last window: the network's floor. */
    private var transitMin = Long.MAX_VALUE
    private var transitPrev = Long.MAX_VALUE

    /** Starts over on the next frame (new stream or decoder). */
    fun reset() {
        offset = null
        last = Long.MIN_VALUE
        pending = 0
        transitMin = Long.MAX_VALUE
        transitPrev = Long.MAX_VALUE
    }

    /** When to show the frame with [ptsUs] that arrived at [nowUs]. */
    fun schedule(ptsUs: Long, nowUs: Long): Long {
        var off = offset ?: run {
            windowStart = nowUs
            minSlack = Long.MAX_VALUE
            maxSlack = Long.MIN_VALUE
            nowUs + startBufferUs - ptsUs
        }
        if (pending != 0L) {
            val step = pending.coerceIn(-stepUs, stepUs)
            off += step
            pending -= step
        }
        val transit = nowUs - ptsUs
        if (transit < transitMin) transitMin = transit
        // Delay of an on-time frame = offset - floor; never let it pass maxUs.
        val floor = minOf(transitMin, transitPrev)
        val cap = if (floor == Long.MAX_VALUE) Long.MAX_VALUE else floor + maxUs
        var t = ptsUs + off
        if (t < nowUs) off = minOf(off + (nowUs - t), maxOf(cap, off))
        t = maxOf(ptsUs + off, nowUs)
        val slack = t - nowUs
        if (slack < minSlack) minSlack = slack
        if (slack > maxSlack) maxSlack = slack
        if (nowUs - windowStart >= windowUs) {
            pending = (marginUs - minSlack).coerceAtMost(maxUs - maxSlack)
            windowStart = nowUs
            minSlack = Long.MAX_VALUE
            maxSlack = Long.MIN_VALUE
            transitPrev = transitMin
            transitMin = Long.MAX_VALUE
        }
        offset = off
        if (t <= last) t = last + 1
        last = t
        return t
    }
}
