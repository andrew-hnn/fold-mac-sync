package io.github.andrewhnn.foldsync.airplay

import org.junit.Assert.assertEquals
import org.junit.Test

class ReceiverSliderTest {
    @Test fun startsAtTheReceiversLevel() {
        assertEquals(0, ReceiverSlider.stepFor(0.0))
        assertEquals(1, ReceiverSlider.stepFor(0.01)) // quiet is not muted
        assertEquals(8, ReceiverSlider.stepFor(0.5))
        assertEquals(16, ReceiverSlider.stepFor(1.0))
        assertEquals(16, ReceiverSlider.stepFor(1.4))
    }

    @Test fun levelsMapToAirPlayDecibels() {
        assertEquals(-144.0, ReceiverSlider.dbFor(0), 0.0)
        assertEquals(-28.125, ReceiverSlider.dbFor(1), 1e-9)
        assertEquals(-15.0, ReceiverSlider.dbFor(8), 1e-9)
        assertEquals(0.0, ReceiverSlider.dbFor(16), 1e-9)
    }

    @Test fun quietestReceiverIsNotShownAsMuted() {
        assertEquals(0, ReceiverSlider.stepFor(ReceiverVolume.fractionFor(-144.0)))
        assertEquals(1, ReceiverSlider.stepFor(ReceiverVolume.fractionFor(-30.0)))
        assertEquals(5, ReceiverSlider.stepFor(ReceiverVolume.fractionFor(-20.0)))
        assertEquals(16, ReceiverSlider.stepFor(ReceiverVolume.fractionFor(0.0)))
    }
}
