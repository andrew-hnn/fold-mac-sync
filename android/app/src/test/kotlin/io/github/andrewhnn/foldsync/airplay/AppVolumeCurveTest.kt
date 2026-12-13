package io.github.andrewhnn.foldsync.airplay

import org.junit.Assert.assertEquals
import org.junit.Test

class AppVolumeCurveTest {
    @Test
    fun measuredPointsMapBack() {
        assertEquals(100, AppVolumeCurve.volumeFor(0.0))
        assertEquals(90, AppVolumeCurve.volumeFor(-4.3))
        assertEquals(75, AppVolumeCurve.volumeFor(-10.7))
        assertEquals(50, AppVolumeCurve.volumeFor(-21.9))
        assertEquals(25, AppVolumeCurve.volumeFor(-34.8))
    }

    @Test
    fun interpolatesAndClamps() {
        assertEquals(83, AppVolumeCurve.volumeFor(-7.5)) // halfway between 75 and 90
        assertEquals(100, AppVolumeCurve.volumeFor(3.0))
        assertEquals(0, AppVolumeCurve.volumeFor(-200.0))
    }

    @Test
    fun receiverSliderToDb() {
        assertEquals(0.0, AppVolumeCurve.receiverDb(1.0), 1e-9)
        assertEquals(-12.0, AppVolumeCurve.receiverDb(0.6), 1e-9)
        assertEquals(-144.0, AppVolumeCurve.receiverDb(0.0), 1e-9)
        // A HomePod at 60 % starts the app's slider around 72.
        assertEquals(72, AppVolumeCurve.volumeFor(AppVolumeCurve.receiverDb(0.6)))
    }
}
