package io.github.andrewhnn.foldsync.pods

/**
 * AirPods Max stay connected off the head, and the phone keeps sending its sound there. Decides when to move the sound
 * to the phone and back. It only brings back what it moved itself. [saved] and [save] carry that across a process death.
 */
class SoundPlan(saved: Boolean = false, private val save: (Boolean) -> Unit = {}) {
    enum class Action { NONE, TO_PHONE, TO_AIRPODS }

    private var worn: Boolean? = if (saved) false else null
    private var moved = saved
        set(v) {
            if (field == v) return
            field = v
            save(v)
        }

    /** The first report counts too: they also connect while they lie on the desk. */
    fun onWorn(now: Boolean, enabled: Boolean): Action {
        if (worn == now) return Action.NONE
        worn = now
        return if (now) { if (moved) Action.TO_AIRPODS else Action.NONE } else toPhone(enabled)
    }

    /**
     * Something is different while they may be off the head: the owner switched this on, or Android sent the sound to
     * the AirPods by itself.
     */
    fun lookAgain(enabled: Boolean, sentByAndroid: Boolean): Action {
        if (worn != false) return Action.NONE
        if (sentByAndroid) moved = false
        return toPhone(enabled)
    }

    private fun toPhone(enabled: Boolean): Action {
        // Still on the phone, because it could not be brought back.
        if (!enabled || moved) return Action.NONE
        moved = true
        return Action.TO_PHONE
    }

    /** What to do again after a move that failed. */
    fun again(): Action = when {
        !moved -> Action.NONE
        worn == true -> Action.TO_AIRPODS
        worn == false -> Action.TO_PHONE
        else -> Action.NONE
    }

    /** The sound is on the AirPods again, or on something the owner chose meanwhile. */
    fun isBack() {
        if (worn == true) moved = false
    }

    /** They came off, but the sound was not on them: the owner had chosen something else. */
    fun wasElsewhere() {
        if (worn == false) moved = false
    }

    /** The AirPods disconnected from the phone. */
    fun reset() {
        worn = null
        moved = false
    }
}
