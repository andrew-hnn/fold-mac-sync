package io.github.andrewhnn.foldsync.pods

/**
 * The Mac's device type in the phone's Bluetooth record. "Watch" keeps Android from using a hands-free unit for calls,
 * both when it connects and when a call picks a device. [ours] holds the addresses whose type Bridge may have written,
 * [before] what was there. Both are saved, so that it is put back also by a later process.
 */
class MarkPlan(
    ours: Set<String>,
    private val save: (Set<String>) -> Unit,
    private val before: (String) -> String?,
    private val saveBefore: (String, String?) -> Unit,
) {
    /** With [onlyOver], only if that is there now: a removal. */
    data class Write(val address: String, val value: String, val onlyOver: String?)

    var ours = ours.toSet()
        private set

    /** Marks that may turn out to be someone else's. */
    private val unsure = mutableSetOf<String>()

    fun mark(address: String) = Write(address, WATCH, null)

    /** Puts back what was there; null if Bridge didn't write the mark. */
    fun unmark(address: String): Write? = if (address in ours) Write(address, before(address).orEmpty(), WATCH) else null

    /** Call before the write: the process may die halfway. */
    fun starting(write: Write) {
        if (write.onlyOver != null || write.address in ours) return
        unsure += write.address
        keep(ours + write.address)
    }

    /** [had]: what was there before the write. */
    fun done(write: Write, had: String) {
        if (write.onlyOver != null) return forget(write.address)
        val new = unsure.remove(write.address)
        if (had != WATCH) {
            saveBefore(write.address, had)
            keep(ours + write.address)
        } else if (new) {
            keep(ours - write.address)
        }
    }

    /** Nothing left to put back, also when the pairing went and the record with it. */
    fun forget(address: String) {
        saveBefore(address, null)
        keep(ours - address)
    }

    private fun keep(now: Set<String>) {
        if (now == ours) return
        ours = now
        save(now)
    }

    companion object {
        /** BluetoothDevice.DEVICE_TYPE_WATCH. */
        const val WATCH = "Watch"
    }
}
