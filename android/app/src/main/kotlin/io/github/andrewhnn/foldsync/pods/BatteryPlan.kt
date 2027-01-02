package io.github.andrewhnn.foldsync.pods

/**
 * Decides the next write to the phone's battery values, so that no value stays behind for a device that is gone.
 * Each [Of] has at most one device at a time.
 * [left] holds the addresses that may still have a value in the phone. [save] keeps it across a process death.
 */
class BatteryPlan(left: Set<String>, private val save: (Set<String>) -> Unit) {
    /** A [level] below 0 removes the value. */
    data class Entry(val address: String, val level: Int, val charging: Boolean)

    enum class Of { PODS, WATCH }

    private var left = left.toSet()
    private val live = mutableMapOf<Of, Entry>()
    private val written = mutableMapOf<String, Entry>()

    fun show(entry: Entry, of: Of = Of.PODS) {
        live[of] = entry
    }

    fun clear(of: Of = Of.PODS) {
        live.remove(of)
    }

    /** What to write now, or null when the phone is up to date. Old values go first. */
    fun next(): Entry? {
        val old = left.firstOrNull { address -> live.values.none { it.address == address } }
        return if (old != null) Entry(old, -1, false) else live.values.firstOrNull { it != written[it.address] }
    }

    /** Call before the write: the process may die halfway. */
    fun starting(entry: Entry) {
        if (entry.level >= 0) keep(left + entry.address)
    }

    fun done(entry: Entry) {
        if (entry.level >= 0) {
            written[entry.address] = entry
        } else {
            written.remove(entry.address)
            keep(left - entry.address)
        }
    }

    private fun keep(now: Set<String>) {
        if (now == left) return
        left = now
        save(now)
    }
}
