package io.github.andrewhnn.foldsync.notif

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MacLiveTest {
    private fun parse(json: String) = MacLiveMessage.parse(JSONObject(json))

    @Test fun readsClocksTextsAndTheEnd() {
        assertEquals(MacLiveMessage.Show("k", "Clock", null, 509, null, null), parse("""{"key":"k","app":"Clock","left":509}"""))
        assertEquals(MacLiveMessage.Show("k", "Clock", "Lap 2", null, 3603, null), parse("""{"key":"k","app":"Clock","text":" Lap 2 ","passed":3603}"""))
        assertEquals(MacLiveMessage.Show("k", "Clock", null, null, null, 5), parse("""{"key":"k","app":"Clock","text":"","stopped":5}"""))
        assertEquals(MacLiveMessage.End("k"), parse("""{"key":"k","end":true}"""))
    }

    @Test fun badMessagesSayNothing() {
        for (bad in listOf("{}", """{"key":"","app":"a"}""", """{"key":"k"}""", """{"key":"k","app":" "}""", """{"key":5,"app":"a"}""")) assertNull(bad, parse(bad))
        assertEquals("a clock out of range is left out", MacLiveMessage.Show("k", "a", null, null, null, null), parse("""{"key":"k","app":"a","left":-1}"""))
    }

    @Test fun clocksReadAsOnTheMac() {
        assertEquals("0:05", MacLiveMessage.clock(5))
        assertEquals("1:00:03", MacLiveMessage.clock(3603))
    }
}
