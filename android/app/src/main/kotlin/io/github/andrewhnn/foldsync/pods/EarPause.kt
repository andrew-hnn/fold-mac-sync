package io.github.andrewhnn.foldsync.pods

/**
 * Pauses when the headphones come off and plays when they go back on, but only plays what it paused itself.
 * Times are in ms on any steady clock. [saved] is the time of a pause that an earlier process made and [save] got.
 */
class EarPause(saved: Long? = null, private val save: (Long?) -> Unit = {}) {
    enum class Action { NONE, PAUSE, PLAY }

    // A pause of ours means they were off.
    private var worn: Boolean? = if (saved != null) false else null
    private var pausedAt: Long? = saved
        set(v) {
            if (field == v) return
            field = v
            save(v)
        }

    /**
     * The AirPods report [now] worn or not. [playing]: media plays right now, through these
     * AirPods when they come off, anywhere when they go on.
     * [free]: nothing else, such as a call, has the audio. [enabled]: the owner wants this.
     */
    fun onWorn(now: Boolean, at: Long, playing: Boolean, free: Boolean, enabled: Boolean): Action {
        val before = worn
        worn = now
        // The first report only says how things are.
        if (before == null || before == now) return Action.NONE
        if (!now) {
            pausedAt = null
            if (!enabled || !playing || !free) return Action.NONE
            pausedAt = at
            return Action.PAUSE
        }
        val paused = pausedAt
        pausedAt = null
        val resume = enabled && free && paused != null && at - paused in 0..RESUME_WITHIN_MS &&
            // Just after our pause, what still plays is that same music fading out.
            (!playing || at - paused <= SETTLE_MS)
        return if (resume) Action.PLAY else Action.NONE
    }

    /** Media plays somewhere. Once our own pause has settled, that means someone else took over. */
    fun onMediaPlaying(at: Long) {
        pausedAt?.let { if (at - it > SETTLE_MS) pausedAt = null }
    }

    /** The AirPods disconnected from the phone. */
    fun reset() {
        worn = null
        pausedAt = null
    }

    companion object {
        const val RESUME_WITHIN_MS = 15 * 60_000L
        const val SETTLE_MS = 2_000L
    }
}
