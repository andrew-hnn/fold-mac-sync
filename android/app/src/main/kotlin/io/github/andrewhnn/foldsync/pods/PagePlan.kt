package io.github.andrewhnn.foldsync.pods

/**
 * Decides who should lay out the AirPods' page in Bluetooth settings, and what is still to be written for that.
 * [ours] holds the addresses whose record may name Bridge. [save] keeps it across a process death, so a page that is
 * owed to Google is still given back later.
 */
class PagePlan(ours: Set<String>, private val save: (Set<String>) -> Unit) {
    /** [take]: put Bridge in. Otherwise put back what was there, but only if Bridge is still in. */
    data class Job(val address: String, val take: Boolean)

    private var ours = ours.toSet()
    private var on = true
    private var look: String? = null

    /** Bridge should have the page of [address]; check it once more, because others write there too. */
    fun take(address: String) {
        on = true
        look = address
    }

    /** The owner doesn't want it. [address]: the connected AirPods, whose record may name Bridge unknown to us. */
    fun giveBack(address: String?) {
        on = false
        look = null
        if (address != null) keep(ours + address)
    }

    fun next(): Job? = if (on) look?.let { Job(it, true) } else ours.firstOrNull()?.let { Job(it, false) }

    /** Call before the write: the process may die halfway. */
    fun starting(job: Job) {
        if (job.take) keep(ours + job.address)
    }

    fun done(job: Job) {
        if (!job.take) keep(ours - job.address) else if (look == job.address) look = null
    }

    private fun keep(now: Set<String>) {
        if (now == ours) return
        ours = now
        save(now)
    }
}
