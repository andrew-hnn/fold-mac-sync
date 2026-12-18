package io.github.andrewhnn.foldsync.wear

/** Conservative acoustic prefilter. It needs three speech runs separated by pauses,
 * with a loud voice returning after a quieter one (or the reverse). A phone call
 * heard only from the wearer usually has one stable level and fails this check.
 * The phone must make the final semantic decision after transcription.
 */
internal class TurnTaking {
    private val turns = mutableListOf<Int>()
    private val levels = mutableListOf<Int>()
    private var quietChecks = 0
    var accepted = false
        private set

    fun add(speech: Boolean, level: Int) {
        if (accepted) return
        if (speech && level > 0) {
            if (quietChecks >= 2 && levels.size >= 2) finishTurn()
            quietChecks = 0
            levels += level
        } else {
            quietChecks++
            if (quietChecks == 2) finishTurn()
        }
    }

    private fun finishTurn() {
        if (levels.size < 2) { levels.clear(); return }
        turns += levels.sorted()[levels.size / 2]
        levels.clear()
        if (turns.size > 8) turns.removeAt(0)
        if (turns.size < 3) return
        for (i in 0..turns.size - 3) {
            val a = turns[i].toDouble()
            val b = turns[i + 1].toDouble()
            val c = turns[i + 2].toDouble()
            if ((a >= b * 1.6 && c >= b * 1.6) || (b >= a * 1.6 && b >= c * 1.6)) {
                accepted = true
                return
            }
        }
    }
}
