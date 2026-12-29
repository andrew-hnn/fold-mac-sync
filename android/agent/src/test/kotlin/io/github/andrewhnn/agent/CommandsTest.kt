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

    @Test fun switches() = check(
        "enable battery saving mode" to Command.Set(Switch.BATTERY, true),
        "Turn on battery saver" to Command.Set(Switch.BATTERY, true),
        "can you turn the power saving mode off please" to Command.Set(Switch.BATTERY, false),
        "bật chế độ tiết kiệm pin" to Command.Set(Switch.BATTERY, true),
        "Tắt tiết kiệm pin đi" to Command.Set(Switch.BATTERY, false),
        "Turn off Wi-Fi" to Command.Set(Switch.WIFI, false),
        "mở wifi lên" to Command.Set(Switch.WIFI, true),
        "bật giúp mình bluetooth nhé" to Command.Set(Switch.BLUETOOTH, true),
        "bluetooth off" to Command.Set(Switch.BLUETOOTH, false),
        "turn on do not disturb" to Command.Set(Switch.DISTURB, true),
        "tắt không làm phiền" to Command.Set(Switch.DISTURB, false),
        "switch to dark mode" to Command.Set(Switch.DARK, true),
        "switch to light mode" to Command.Set(Switch.DARK, false),
        "bật chế độ tối" to Command.Set(Switch.DARK, true),
        "put my phone in airplane mode" to Command.Set(Switch.PLANE, true),
        "bật chế độ máy bay" to Command.Set(Switch.PLANE, true),
        "turn on flight mode" to Command.Set(Switch.PLANE, true),
        "bật 4G" to Command.Set(Switch.DATA, true),
        "tắt dữ liệu di động" to Command.Set(Switch.DATA, false),
        "tắt định vị trên điện thoại" to Command.Set(Switch.LOCATION, false),
        "turn on auto-rotate" to Command.Set(Switch.ROTATE, true),
        "tắt xoay màn hình" to Command.Set(Switch.ROTATE, false),
        "turn on NFC" to Command.Set(Switch.NFC, true),
    )

    @Test fun switchesAsked() = check(
        "is Do not disturb on" to Command.Set(Switch.DISTURB, null),
        "Is my Wi-Fi on?" to Command.Set(Switch.WIFI, null),
        "is battery saver turned off?" to Command.Set(Switch.BATTERY, null),
        "check if bluetooth is on" to Command.Set(Switch.BLUETOOTH, null),
        "Bluetooth có đang bật không?" to Command.Set(Switch.BLUETOOTH, null),
        "tiết kiệm pin đang bật chưa" to Command.Set(Switch.BATTERY, null),
        "có đang bật wifi không" to Command.Set(Switch.WIFI, null),
    )

    /** English and Vietnamese in one sentence, or Vietnamese without its accents. */
    @Test fun switchesMixed() = check(
        "turn on tiết kiệm pin" to Command.Set(Switch.BATTERY, true),
        "turn on chế độ tiết kiệm pin giúp mình" to Command.Set(Switch.BATTERY, true),
        "turn tiết kiệm pin off" to Command.Set(Switch.BATTERY, false),
        "bật battery saver" to Command.Set(Switch.BATTERY, true),
        "tắt dark mode đi" to Command.Set(Switch.DARK, false),
        "enable không làm phiền" to Command.Set(Switch.DISTURB, true),
        "is tiết kiệm pin on" to Command.Set(Switch.BATTERY, null),
        "battery saver có đang on không" to Command.Set(Switch.BATTERY, null),
        "turn on tiet kiem pin" to Command.Set(Switch.BATTERY, true),
        "tat che do may bay" to Command.Set(Switch.PLANE, false),
        "turn on tiết kiệm nước" to null,
    )

    /** More than one setting, a time or a page is for the model. */
    @Test fun switchesLeftOver() = check(
        "turn on wifi and bluetooth" to null, "turn off wifi at 10 pm" to null, "turn on battery saver when it's below 20 percent" to null,
        "open wifi settings" to null, "don't turn on wifi" to null, "turn on bluetooth on my watch" to null, "turn off the living room lights" to null,
        "why is bluetooth off" to null, "tắt wifi lúc 10 giờ" to null, "turn on dark mode in Grab" to null, "is flight VN123 on" to null, "share my location" to null,
    )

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
        "mở nhạc của Sơn Tùng trên Spotify" to Command.Play("Sơn Tùng", Tune.ARTIST, "Spotify"),
        "open mess" to null,
        "open Netflix" to null,
        "" to null,
    )

    @Test fun callsPeopleOnly() {
        for (s in listOf("Gọi xe đến trường", "gọi taxi", "call a taxi", "Gọi Grab đến trường", "gọi trà sữa", "call Chrome")) assertEquals(s, null, Commands.match(s, listOf("Grab", "Chrome")))
        assertEquals(Command.Call("ba"), Commands.match("Gọi cho ba", emptyList()))
        assertEquals(Command.Call("chị năm"), Commands.match("gọi chị Năm", emptyList()))
        assertEquals(Command.Call("1 1 3"), Commands.match("gọi một một ba", emptyList()))
        assertEquals(Command.Call("0912 345 678"), Commands.match("call 0912 345 678", emptyList()))
    }

    @Test fun nightHours() {
        for (s in listOf("wake me up at 3 tonight", "set an alarm for 2 tonight")) assertEquals(s, null, Commands.match(s, emptyList()))
        assertEquals(Command.Alarm(21, 0), Commands.match("wake me up at 9 tonight", emptyList()))
    }
}
