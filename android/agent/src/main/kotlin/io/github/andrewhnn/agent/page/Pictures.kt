package io.github.andrewhnn.agent.page

/**
 * Screenshots have no date, so one that comes while another is still on its way is discarded. Android drops the request of a card that
 * closes early and never answers it: after [LOST_MS] it no longer counts.
 */
class Screenshots {
    private val waiting = ArrayDeque<Long>()
    private var alone = false

    /** [asked]: Android takes one. [usable]: this card may have it. */
    fun show(asked: Boolean, now: Long, usable: Boolean = asked) {
        waiting.removeAll { now - it >= LOST_MS }
        alone = asked && usable && waiting.isEmpty()
        if (asked) waiting += now
    }

    fun received(): Boolean {
        waiting.removeFirstOrNull() ?: return false
        return alone.also { alone = false }
    }

    companion object { const val LOST_MS = 30_000L }
}

/** A protected screen can come as one black area. One colour alone answers nothing. */
fun blank(width: Int, height: Int, row: (Int, IntArray) -> Unit): Boolean {
    val line = IntArray(width)
    var first: Int? = null
    for (y in 0 until height) {
        row(y, line)
        val colour = first ?: line[0].also { first = it }
        if (line.any { it != colour }) return false
    }
    return true
}

/** One dated response per visible app. A missing response never counts as permission. */
class Windows {
    private val seen = mutableSetOf<Int>()
    private var expected = 0
    private var safe = true
    val done get() = !safe || expected > 0 && expected == seen.size
    val allowed get() = safe && done

    fun read(index: Int, count: Int, page: Page?) {
        if (expected == 0) expected = count
        if (count != expected || index !in 0 until count || !seen.add(index) ||
            page?.picture != true || count > 1 && (page.lines.isEmpty() || page.kind != Kind.OPEN)) safe = false
    }
}
