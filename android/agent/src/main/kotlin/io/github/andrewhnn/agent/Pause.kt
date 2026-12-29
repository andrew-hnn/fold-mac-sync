package io.github.andrewhnn.agent

/** Hears from the loudness of each tenth of a second that a request is over. The quietest part so far tells how noisy the room is. */
class Pause {
    private var floor = Float.MAX_VALUE
    private var parts = 0
    private var loudParts = 0
    private var quietRun = 0
    val spoke get() = loudParts >= 2

    /** True when the user has stopped talking, never started, or talks for too long. */
    fun after(loud: Float): Boolean {
        parts++
        floor = minOf(floor, loud)
        if (loud > maxOf(QUIET, floor * 3)) { loudParts++; quietRun = 0 } else quietRun++
        return if (spoke) quietRun >= 13 || parts >= 200 else parts >= 60
    }

    private companion object { const val QUIET = 250f }
}
