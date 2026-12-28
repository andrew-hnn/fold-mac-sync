package io.github.andrewhnn.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EarsTest {
    private fun command(heard: String, setting: String, state: String) =
        Ears.read("""{"heard": "$heard", "setting": "$setting", "state": "$state"}""", listOf("Spotify"))!!.command

    @Test fun theWordsComeFirst() {
        assertEquals(Command.Set(Switch.BATTERY, true), command("Turn on tiết kiệm pin.", "none", "none"))
        assertEquals(Command.Set(Switch.WIFI, false), command("turn off wifi", "Bluetooth", "on"))
        assertEquals(Command.OpenApp("Spotify"), command("mở Spotify", "none", "none"))
    }

    @Test fun aWordCanBeALittleOff() {
        assertEquals(Command.Set(Switch.BATTERY, true), command("turn on tiếc kiệm bin", "Battery saver", "on"))
        assertEquals(Command.Set(Switch.DISTURB, null), command("đừng làm phiền có on chưa vậy", "do not disturb", "ask"))
    }

    @Test fun nothingSaidIsLost() {
        assertNull(command("turn off wifi at 10 pm", "Wi-Fi", "off"))
        assertNull(command("tắt wifi khi pin yếu", "Wi-Fi", "off"))
        assertNull(command("đừng bật bluetooth lên nha", "Bluetooth", "on"))
        assertNull(command("order me a coffee", "none", "none"))
    }

    @Test fun nothingHeard() {
        assertNull(Ears.read("""{"heard": "", "setting": "Wi-Fi", "state": "on"}""", emptyList()))
        assertNull(Ears.read("I hear nothing", emptyList()))
    }
}
