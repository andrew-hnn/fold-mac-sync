package io.github.andrewhnn.agent.recall

/**
 * Finds the parts of a long page that are on the screen without asking for all of them. An article can be one row of thousands of paragraphs,
 * and asking the browser for each takes over a millisecond.
 */
object Nearby {
    /** Fewer than this are all read. */
    private const val MANY = 60
    /** So many in a row off the screen end the search, because a few can lie elsewhere. */
    private const val MISSES = 8
    /** The first and the last are always looked at: a dialog over the page is often one of them. */
    private const val EDGE = 10
    private const val BLANKS = 5

    /** While a page loads or is flicked through, nothing is on the screen for a moment. Reading all of it instead can take 10 s, so it is looked at a few times first. */
    class Looks {
        private var empty = 0
        /** Whether to look again soon, after a look that found hardly any text. [still]: nothing has moved for a moment. A page that never stops isn't waited for forever. */
        @Synchronized fun again(still: Boolean): Boolean {
            empty++
            return (empty <= FEW || !still && empty <= MOST).also { if (!it) empty = 0 }
        }
        @Synchronized fun found() { empty = 0 }
        private companion object { const val FEW = 2; const val MOST = 10 }
    }

    /**
     * The numbers of the parts to read out of [count], or null when all have to be. [side] says where a part is: below 0 is above the screen,
     * 0 on it, above 0 is below it, and null when it doesn't say.
     */
    fun parts(count: Int, side: (Int) -> Int?): List<Int>? {
        if (count < MANY) return null
        val known = HashMap<Int, Int?>()
        fun at(i: Int) = known.getOrPut(i) { side(i) }
        var low = 0
        var high = count - 1
        var hit = -1
        while (low <= high && hit < 0) {
            val middle = (low + high) / 2
            val i = (middle..minOf(high, middle + BLANKS)).firstOrNull { at(it) != null } ?: return null
            val where = at(i)!!
            if (where < 0) low = i + 1 else if (where > 0) high = middle - 1 else hit = i
        }
        val from = if (hit >= 0) hit else low.coerceIn(0, count - 1)
        fun reach(step: Int): Int {
            var last = from
            var i = from
            while (i in 0 until count && (i - last) * step <= MISSES) { if (at(i) == 0) last = i; i += step }
            return last
        }
        return ((0 until EDGE) + (reach(-1)..reach(1)) + (count - EDGE until count)).distinct().sorted()
    }
}
