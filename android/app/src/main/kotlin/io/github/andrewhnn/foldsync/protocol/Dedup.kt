package io.github.andrewhnn.foldsync.protocol

/** Drops repeated message ids (last 256) and messages older than 10 minutes. Thread-safe. */
class Dedup(
    private val capacity: Int = 256,
    private val maxAgeMs: Long = 10 * 60 * 1000L,
) {
    private val seen = LinkedHashSet<String>()

    /** True if the message should be processed. Records its id. */
    @Synchronized
    fun accept(id: String, ts: Long, nowMs: Long): Boolean {
        if (nowMs - ts > maxAgeMs) return false
        if (!seen.add(id)) return false
        if (seen.size > capacity) {
            val it = seen.iterator()
            it.next()
            it.remove()
        }
        return true
    }
}
