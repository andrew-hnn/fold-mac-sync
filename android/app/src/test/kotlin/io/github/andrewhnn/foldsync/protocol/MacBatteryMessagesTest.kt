package io.github.andrewhnn.foldsync.protocol

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacBatteryMessagesTest {
    private fun body() = JSONObject().put("on", true).put("level", 55).put("charging", true)
        .put("address", "aa:bb:cc:dd:ee:0f").put("mark", false)

    @Test fun parsesAReport() {
        assertEquals(MacBatteryReport("AA:BB:CC:DD:EE:0F", 55, true, false), MacBatteryMessages.parse(body()))
    }

    @Test fun refusesWhatItCannotUse() {
        assertNull(MacBatteryMessages.parse(body().put("level", 101)))
        assertNull(MacBatteryMessages.parse(body().put("address", "aa-bb")))
        assertNull(MacBatteryMessages.parse(JSONObject()))
        assertFalse(MacBatteryMessages.isOff(JSONObject()))
    }

    @Test fun offAndAnswer() {
        val off = JSONObject().put("on", false)
        assertTrue(MacBatteryMessages.isOff(off))
        assertNull(MacBatteryMessages.parse(off))
        assertEquals("shizuku", MacBatteryMessages.state(false, "shizuku").getString("error"))
        assertTrue(MacBatteryMessages.state(true, null).isNull("error"))
    }
}
