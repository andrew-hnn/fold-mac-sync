package io.github.andrewhnn.foldsync.shizuku

import io.github.andrewhnn.foldsync.shizuku.PenLogic.Frame
import io.github.andrewhnn.foldsync.shizuku.PenLogic.Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PenLogicTest {

    private val listing = """
        add device 1: /dev/input/event3
          name:     "sec_touchscreen"
          events:
            KEY (0001): 0145  0146  014a
            ABS (0003): 002f  : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0
                        0035  : value 0, min 0, max 1855, fuzz 0, flat 0, resolution 0
                        0036  : value 0, min 0, max 2159, fuzz 0, flat 0, resolution 0
          input props:
            INPUT_PROP_DIRECT
        add device 2: /dev/input/event7
          name:     "sec_e-pen"
          events:
            KEY (0001): 0140  0141  014a  014b  014c  01d0  01d1  01d2
                        01d3
            ABS (0003): 0000  : value 0, min 0, max 18560, fuzz 4, flat 0, resolution 0
                        0001  : value 0, min 0, max 21600, fuzz 4, flat 0, resolution 0
                        0018  : value 0, min 0, max 4095, fuzz 0, flat 0, resolution 0
                        0019  : value 0, min 0, max 255, fuzz 0, flat 0, resolution 0
          input props:
            INPUT_PROP_DIRECT
        add device 3: /dev/input/event1
          name:     "gpio_keys"
          events:
            KEY (0001): 0072  0073  0074
          input props:
            <none>
    """.trimIndent()

    @Test
    fun parsesDevicesAndPicksThePen() {
        val devices = PenLogic.parseDevices(listing)
        assertEquals(3, devices.size)
        val pen = PenLogic.pickPen(devices)!!
        assertEquals("/dev/input/event7", pen.path)
        assertEquals("sec_e-pen", pen.name)
        assertTrue(pen.direct)
        assertTrue(0x1d3 in pen.keys) // continuation line
        assertEquals(Range(0, 18560), pen.abs[PenLogic.ABS_X])
        assertEquals(Range(0, 21600), pen.abs[PenLogic.ABS_Y])
        assertEquals(PenLogic.ABS_X to PenLogic.ABS_Y, pen.axes)
        // The touchscreen reports positions but no pen tool.
        assertEquals(PenLogic.ABS_MT_POSITION_X to PenLogic.ABS_MT_POSITION_Y, devices[0].axes)
        assertNull(PenLogic.pickPen(listOf(devices[0], devices[2])))
    }

    @Test
    fun trackerReportsHoverTouchAndLeave() {
        val t = PenLogic.Tracker(PenLogic.ABS_X, PenLogic.ABS_Y)
        fun syn() = t.feed(PenLogic.EV_SYN, PenLogic.SYN_REPORT, 0)
        assertNull(syn()) // nothing changed
        t.feed(PenLogic.EV_KEY, PenLogic.BTN_TOOL_PEN, 1)
        t.feed(PenLogic.EV_ABS, PenLogic.ABS_X, 100)
        t.feed(PenLogic.EV_ABS, PenLogic.ABS_Y, 200)
        assertEquals(Frame(100, 200, true), syn())
        t.feed(PenLogic.EV_ABS, PenLogic.ABS_X, 110)
        assertEquals(Frame(110, 200, true), syn())
        t.feed(PenLogic.EV_KEY, PenLogic.BTN_TOUCH, 1)
        assertFalse(syn()!!.hovering)
        t.feed(PenLogic.EV_KEY, PenLogic.BTN_TOUCH, 0)
        assertTrue(syn()!!.hovering)
        t.feed(PenLogic.EV_KEY, PenLogic.BTN_TOOL_PEN, 0)
        assertFalse(syn()!!.hovering)
        // Other events don't count as changes.
        t.feed(PenLogic.EV_ABS, 0x18, 50)
        assertNull(syn())
    }

    private val xr = Range(0, 1000)
    private val yr = Range(0, 2000)

    private fun at(x: Int, y: Int, rotation: Int, w: Int, h: Int) = PenLogic.toDisplay(x, y, xr, yr, rotation, w, h)

    @Test
    fun mapsRawAxesWithRotation() {
        // Natural portrait panel 500 x 1000 (same aspect as the digitizer).
        assertEquals(0f to 0f, at(0, 0, 0, 500, 1000))
        assertEquals(250f to 500f, at(500, 1000, 0, 500, 1000))
        assertEquals(500f to 1000f, at(1000, 2000, 0, 500, 1000))
        // ROTATION_90: logical 1000 x 500; natural top-left is bottom-left, natural top-right is top-left.
        assertEquals(0f to 500f, at(0, 0, 1, 1000, 500))
        assertEquals(0f to 0f, at(1000, 0, 1, 1000, 500))
        // ROTATION_180
        assertEquals(500f to 1000f, at(0, 0, 2, 500, 1000))
        // ROTATION_270: natural top-left is top-right.
        assertEquals(1000f to 0f, at(0, 0, 3, 1000, 500))
        assertEquals(1000f to 500f, at(1000, 0, 3, 1000, 500))
    }

    @Test
    fun swapsAxesWhenTheDigitizerIsSideways() {
        // Digitizer wider than tall, panel taller than wide: raw X runs along the panel's height.
        val wide = PenLogic.toDisplay(1000, 0, Range(0, 2000), Range(0, 1000), 0, 500, 1000)
        assertEquals(0f to 500f, wide)
    }

    @Test
    fun clampsOutOfRange() {
        assertEquals(500f to 0f, at(5000, -10, 0, 500, 1000))
    }
}
