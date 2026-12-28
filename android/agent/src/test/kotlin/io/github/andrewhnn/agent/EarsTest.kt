package io.github.andrewhnn.agent

import io.github.andrewhnn.agent.Command.Set
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarsTest {
    /** What the Vietnamese and the English recogniser heard, one text each. */
    private fun heard(vietnamese: String, english: String) = Ears.together(listOf(vietnamese, english).filter { it.isNotEmpty() }.map { listOf(it) })
    private fun gemma(text: String, setting: String, state: String, vararg heard: String) =
        Ears.read("""{"heard": "$text", "setting": "$setting", "state": "$state"}""", listOf("Spotify"), heard.map { listOf(it) })!!.command

    /** As the Fold's recognisers heard the computer voices on December 28. */
    @Test fun halvesFromTheFold() {
        assertEquals(Set(Switch.BATTERY, true), heard("tiết kiệm pin", "Turn on")!!.command)
        assertEquals(Set(Switch.BATTERY, false), heard("tiết kiệm pin", "Turn off")!!.command)
        assertEquals(Set(Switch.DISTURB, true), heard("không làm phiền", "Enable")!!.command)
        assertEquals(Set(Switch.BATTERY, true), heard("", "Turn on battery saver")!!.command)
        assertEquals(Set(Switch.BATTERY, true), heard("bật tiết kiệm pin", "But it continue")!!.command)
        assertNull(heard("các chót", "Dark mode"))
        assertNull(heard("", "The battery saver"))
    }

    @Test fun aQuestionNeverSwitches() {
        assertNull(heard("tiết kiệm pin ổn", ""))
        assertNull(heard("tiết kiệm pin on", ""))
        assertNull(Ears.together(listOf(listOf("tiết kiệm pin ổn", "tiết kiệm pin on"), listOf("Is"))).let { it?.takeIf { h -> (h.command as Set).on != null } })
        assertEquals(Set(Switch.BATTERY, null), heard("tiết kiệm pin ổn", "Is on")!!.command)
        assertEquals(Set(Switch.BATTERY, true), heard("tiết kiệm pin on", "Turn on")!!.command)
    }

    @Test fun nobodyMayHaveHeardMore() {
        val late = heard("turn off wi-fi", "Turn off Wi-Fi at 10 p.m.")!!
        assertNull(late.command)
        assertTrue(late.whole)
        assertEquals("Turn off Wi-Fi at 10 p.m.", late.text)
        assertNull(heard("lúc mười giờ", "Turn on battery saver")!!.command)
        assertNull(heard("tiết kiệm pin lúc 10 giờ", "Turn on"))
        assertNull(heard("tiết kiệm pin", "Turn on at 10"))
        assertNull(heard("bật bluetooth", "Turn off Bluetooth")!!.command)
        // The likeliest text has the time, a less likely one lost it.
        assertNull(Ears.together(listOf(listOf("turn off wifi at ten", "turn off wifi")))!!.command)
    }

    @Test fun gemmasWords() {
        assertEquals(Set(Switch.BATTERY, true), gemma("turn on tiết kiệm pin", "none", "none", "tiết kiệm pin"))
        assertEquals(Command.OpenApp("Spotify"), gemma("mở Spotify", "none", "none"))
        assertEquals(Set(Switch.BATTERY, true), gemma("turn on tiếc kiệm bin", "Battery saver", "on"))
        assertEquals(Set(Switch.DISTURB, null), gemma("đừng làm phiền có on chưa vậy", "do not disturb", "ask"))
    }

    @Test fun gemmaDoesntGuess() {
        // It lost "tắt", and said on.
        assertNull(gemma("dark mode", "Dark mode", "on", "các chót", "Dark mode"))
        assertNull(gemma("tắt dark mốt", "Dark mode", "on"))
        assertNull(gemma("turn off wifi", "Wi-Fi", "off", "Turn off Wi-Fi at 10 p.m."))
        assertNull(gemma("tắt wai phai khi pin yếu", "Wi-Fi", "off"))
        assertNull(gemma("đừng bật bờ lu tút lên nha", "Bluetooth", "on"))
        assertNull(gemma("order me a coffee", "none", "none"))
    }

    @Test fun oneLanguageAndOwnWords() {
        val english = Dictionary(listOf("en"))
        assertEquals(Set(Switch.WIFI, true), english.command("turn on wi fi"))
        assertNull(english.command("bật wifi"))
        val mine = Dictionary(listOf("vi", "en"), mapOf(Switch.BATTERY to listOf("Eco-mode", "chế độ đi học")))
        assertEquals(Set(Switch.BATTERY, true), mine.command("turn on eco mode"))
        assertEquals(Set(Switch.BATTERY, false), mine.command("tat che do di hoc"))
        assertEquals(Set(Switch.DARK, false), mine.command("bật chế độ sáng"))
        assertTrue("bật battery saver" in mine.hints && "turn on Eco-mode" in mine.hints)
    }

    /** "Có" and "không" make a question, and neither may get lost. */
    @Test fun vietnameseQuestions() {
        for (s in listOf("có đang bật wifi không", "wifi có bật không", "wifi đang bật hay tắt")) assertEquals(s, Set(Switch.WIFI, null), Commands.setting(s))
        assertNull(Commands.setting("có bật wifi"))
        assertNull(Commands.setting("bật wifi và bluetooth"))
    }

    @Test fun nothingHeard() {
        assertNull(Ears.read("""{"heard": "", "setting": "Wi-Fi", "state": "on"}""", emptyList()))
        assertNull(Ears.read("""{"heard": "the request as it was spoken", "setting": "Wi-Fi", "state": "on"}""", emptyList()))
        assertNull(Ears.read("I hear nothing", emptyList()))
    }

    @Test fun laterIsNotNow() {
        for ((a, b) in listOf("turn off wifi" to "tắt wifi tối nay", "turn off wifi tomorrow morning" to "tắt wifi", "turn on airplane mode" to "bật máy bay sáng mai", "turn off bluetooth later" to "tắt bluetooth"))
            assertEquals("$a / $b", null, Ears.together(listOf(listOf(a), listOf(b)))?.command)
        assertEquals(Command.Set(Switch.DARK, true), Ears.together(listOf(listOf("turn on"), listOf("chế độ tối")))?.command)
    }
}
