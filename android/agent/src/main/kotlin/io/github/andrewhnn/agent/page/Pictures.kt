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

/** A protected app comes as a black area. Then only the bars at the edges show something, and perhaps a small button over it. */
fun blank(width: Int, height: Int, row: (Int, IntArray) -> Unit): Boolean {
    val line = IntArray(width)
    val across = width * 8 / 100 until width - width * 8 / 100
    val down = height * 8 / 100 until height - height * 8 / 100
    var left = across.count().toLong() * down.count()
    for (y in down) {
        row(y, line)
        for (x in across) if (line[x] and 0xFFFFFF != 0) { left -= 100; if (left <= 0) return false }
    }
    return true
}

/** How much of the preview was on the screen, from its top down without a gap. A fast scroll can jump over a part of it. */
class Viewed {
    var to = 0f
        private set

    private var tall = 0

    /** [top] and [bottom] are the part in sight. It starts again when the preview changes size. True once all of [height] was. */
    fun show(top: Float, bottom: Float, height: Int): Boolean {
        if (height != tall) { tall = height; to = 0f }
        if (bottom > top && top <= to + 1) to = maxOf(to, bottom)
        return height > 0 && to >= height - 1
    }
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
