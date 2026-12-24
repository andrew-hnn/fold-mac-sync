package io.github.andrewhnn.agent

import io.github.andrewhnn.agent.Command.Alarm
import io.github.andrewhnn.agent.Command.Call
import io.github.andrewhnn.agent.Command.Flashlight
import io.github.andrewhnn.agent.Command.OpenApp
import io.github.andrewhnn.agent.Command.Timer
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandsTest {
    private val apps = listOf("Spotify", "Grab", "Google Chrome", "Google Maps", "Máy ảnh", "Messenger", "Messages", "Zalo", "GrabMerchant", "Đồng hồ")

    private fun check(vararg cases: Pair<String, Command?>) =
        cases.forEach { (text, want) -> assertEquals(text, want, Commands.match(text, apps)) }

    @Test fun timers() = check(
        "Đặt hẹn giờ 10 phút" to Timer(600),
        "hẹn giờ mười lăm phút nhé" to Timer(900),
        "Hẹn giờ hai mươi lăm phút" to Timer(1500),
        "đếm ngược 30 giây" to Timer(30),
        "hẹn giờ một tiếng rưỡi" to Timer(5400),
        "hẹn giờ nửa tiếng" to Timer(1800),
        "Set a timer for ten minutes." to Timer(600),
        "set a 5 minute timer" to Timer(300),
        "set a timer for an hour and thirty minutes" to Timer(5400),
        "set a timer for half an hour" to Timer(1800),
        "please set a timer for twenty five minutes" to Timer(1500),
    )

    @Test fun alarms() = check(
        "Đặt báo thức 6 giờ sáng" to Alarm(6, 0),
        "đặt báo thức lúc sáu giờ rưỡi sáng mai" to Alarm(6, 30, tomorrow = true),
        "báo thức 6h30" to Alarm(6, 30),
        "đặt báo thức 7 giờ tối" to Alarm(19, 0),
        "gọi tôi dậy lúc bảy giờ" to Alarm(7, 0),
        "Set an alarm for 7:30 a.m." to Alarm(7, 30),
        "set an alarm for seven thirty pm" to Alarm(19, 30),
        "set an alarm for 6am tomorrow" to Alarm(6, 0, tomorrow = true),
        "wake me up at 12 am" to Alarm(0, 0),
        "set a 7 am alarm" to Alarm(7, 0),
    )

    @Test fun appsAndLight() = check(
        "Mở Spotify" to OpenApp("Spotify"),
        "mở ứng dụng grab đi" to OpenApp("Grab"),
        "Open Chrome" to OpenApp("Google Chrome"),
        "open spotifi" to OpenApp("Spotify"),
        "mở máy ảnh" to OpenApp("Máy ảnh"),
        "bật đèn pin" to Flashlight(true),
        "turn off the flashlight" to Flashlight(false),
        "turn the flashlight on" to Flashlight(true),
    )

    @Test fun makerNames() {
        assertEquals(OpenApp("Maps"), Commands.match("open Google Maps", listOf("Maps", "Google", "Grab")))
        assertEquals(null, Commands.match("open Google Drive", listOf("Maps", "Google")))
    }

    @Test fun calls() = check("họ cho chị Lan" to Call("chị lan"), "Gọi cho Mom" to Call("mom"), "gọi mẹ" to Call("mẹ"), "call Mom" to Call("mom"))

    /** These must go on to Gemma or Gemini. */
    @Test fun leavesTheRest() = check(
        "hẹn giờ 10 phút rồi nhắn cho mẹ" to null,
        "đặt báo thức 7 giờ kém 15" to null,
        "hẹn giờ 7 giờ" to null,
        "hủy hẹn giờ" to null,
        "set an alarm for 7 am every Monday" to null,
        "đặt báo thức 12 giờ tối" to null,
        "mở nhạc của Sơn Tùng trên Spotify" to null,
        "open mess" to null,
        "open Netflix" to null,
        "" to null,
    )
}
