package io.github.andrewhnn.foldsync.pods

/**
 * Decides the next write to the phone's battery values, so that no value stays behind for AirPods that are gone.
 * [left] holds the addresses that may still have a value in the phone. [save] keeps it across a process death.
 */
class BatteryPlan(left: Set<String>, private val save: (Set<String>) -> Unit) {
    /** A [level] below 0 removes the value. */
    data class Entry(val address: String, val level: Int, val charging: Boolean)

    private var left = left.toSet()
    private var live: Entry? = null
    private var written: Entry? = null

    fun show(entry: Entry) {
        live = entry
    }

    fun clear() {
        live = null
    }

    /** What to write now, or null when the phone is up to date. Old values go first. */
    fun next(): Entry? {
        val old = left.firstOrNull { it != live?.address }
        return if (old != null) Entry(old, -1, false) else live?.takeIf { it != written }
    }

    /** Call before the write: the process may die halfway. */
    fun starting(entry: Entry) {
        if (entry.level >= 0) keep(left + entry.address)
    }

    fun done(entry: Entry) {
        if (entry.level >= 0) {
            written = entry
        } else {
            if (written?.address == entry.address) written = null
            keep(left - entry.address)
        }
    }

    private fun keep(now: Set<String>) {
        if (now == left) return
        left = now
        save(now)
    }
}
