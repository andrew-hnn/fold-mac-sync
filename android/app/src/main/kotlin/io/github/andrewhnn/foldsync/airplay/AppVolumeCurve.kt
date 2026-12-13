package io.github.andrewhnn.foldsync.airplay

/**
 * Samsung's per-app volume (0..100) against the gain it applies, measured on the Fold (One UI 9) from a looped-back
 * test tone: 100 → 0 dB, 90 → -4.3, 75 → -10.7, 50 → -21.9, 25 → -34.8, 10 → -46. Used to start a one-app cast's
 * slider at the receiver's own loudness once the receiver is set to full.
 */
internal object AppVolumeCurve {
    private val points = listOf(
        0 to -144.0,
        10 to -46.0,
        25 to -34.8,
        50 to -21.9,
        75 to -10.7,
        90 to -4.3,
        100 to 0.0,
    )

    /** The app volume whose gain is closest to [db] (≤ 0), interpolating between the measured points. */
    fun volumeFor(db: Double): Int {
        if (db >= 0.0) return 100
        for (i in 1 until points.size) {
            val (v0, d0) = points[i - 1]
            val (v1, d1) = points[i]
            if (db in d0..d1) {
                val t = (db - d0) / (d1 - d0)
                return Math.round(v0 + t * (v1 - v0)).toInt()
            }
        }
        return 0
    }

    /** AirPlay volume (-30..0 dB, -144 mute) for a receiver at [fraction] of its slider, as the cast service uses. */
    fun receiverDb(fraction: Double): Double = if (fraction <= 0.0) -144.0 else -30.0 * (1.0 - fraction.coerceAtMost(1.0))
}
