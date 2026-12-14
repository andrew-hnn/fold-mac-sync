package io.github.andrewhnn.foldsync.protocol

/**
 * Picks the mirror encoder's bit rate from how fast the socket drains, so a slow link (Tailscale's relay,
 * mobile data) gets fewer bits instead of a growing backlog. Pure logic; [sample] is called often and
 * acts once per [tickMs].
 *
 * - Queued time = unacknowledged bytes / delivery rate. It includes one round trip, so [congestedMs]
 *   must stay above a relayed link's (~160 ms, spikes to ~320 ms).
 * - Two congested ticks in a row (one alone may be a key frame or a short Wi-Fi gap): the rate goes to
 *   80% of what the link delivered, or 50% when over [backlogMs] is queued, so that the queue drains.
 * - [raiseTicks] uncongested ticks in which the stream used at least half its rate: 25% up. A still
 *   screen sends little and says nothing about the link, so it never raises the rate.
 */
class BitrateControl(
    start: Int,
    private val min: Int = 1_000_000,
    private val max: Int = 12_000_000,
    private val tickMs: Long = 250,
    private val congestedMs: Long = 400,
    private val backlogMs: Long = 1_000,
    private val raiseTicks: Int = 8,
) {
    var rate = start.coerceIn(min, max)
        private set

    private var lastMs = -1L
    private var lastDelivered = 0L
    private var congested = 0
    private var clear = 0

    /**
     * [writtenBytes]: total given to the socket so far; [queuedBytes]: those not yet acknowledged.
     * Returns the new rate if it changed, else null.
     */
    fun sample(nowMs: Long, writtenBytes: Long, queuedBytes: Long): Int? {
        val delivered = writtenBytes - queuedBytes
        if (lastMs < 0) {
            lastMs = nowMs
            lastDelivered = delivered
            return null
        }
        val dt = nowMs - lastMs
        if (dt < tickMs) return null
        val bps = (delivered - lastDelivered).coerceAtLeast(0) * 8_000 / dt
        lastMs = nowMs
        lastDelivered = delivered

        val queuedMs = when {
            queuedBytes <= 0 -> 0L
            bps == 0L -> if (queuedBytes * 8_000 / rate > congestedMs) Long.MAX_VALUE else 0L
            // A nearly idle stream delivers little without being slow: judge by the target rate if that is higher
            // and the queue is small enough to be one round trip's worth.
            queuedBytes * 8_000 / rate < SMALL_QUEUE_MS -> 0L
            else -> queuedBytes * 8_000 / bps
        }
        val old = rate
        if (queuedMs > congestedMs) {
            clear = 0
            if (++congested >= 2) {
                val share = if (queuedMs > backlogMs) 50 else 80
                val fit = if (bps == 0L) rate / 2L else bps * share / 100
                rate = minOf(rate.toLong(), fit).toInt().coerceIn(min, max)
            }
        } else {
            congested = 0
            if (bps >= rate / 2 && ++clear >= raiseTicks) {
                clear = 0
                rate = (rate + rate / 4).coerceAtMost(max)
            }
        }
        return rate.takeIf { it != old }
    }

    companion object {
        private const val SMALL_QUEUE_MS = 100L

        /** Tailscale's address range, 100.64.0.0/10. */
        fun isTailnet(addr: String): Boolean {
            val p = addr.split('.').mapNotNull { it.toIntOrNull() }
            return p.size == 4 && p[0] == 100 && p[1] in 64..127
        }
    }
}
