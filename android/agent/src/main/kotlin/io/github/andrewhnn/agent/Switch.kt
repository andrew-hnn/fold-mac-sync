package io.github.andrewhnn.agent

/**
 * A setting of the phone that can be on or off. [words] are its names in English and Vietnamese after [Commands.normalize], where a hyphen is
 * a space. The shell user reads it with [read], whose output has [yes] or [no], and sets it with [turn].
 */
enum class Switch(val label: String, val words: String, val read: List<String>, private val set: List<String>, private val on: String, private val off: String, val yes: Regex = Regex("^\\s*[1-3]\\s*$"), val no: Regex = Regex("^\\s*0\\s*$")) {
    BATTERY("Battery saver", "battery sav(?:er|ing)|power sav(?:er|ing)|low power|(?:chế độ )?(?:siêu )?tiết kiệm (?:pin|điện|năng lượng)", global("low_power"), listOf("cmd", "power", "set-mode"), "1", "0"),
    WIFI("Wi-Fi", "wi ?fi", global("wifi_on"), listOf("cmd", "wifi", "set-wifi-enabled"), "enabled", "disabled"),
    BLUETOOTH("Bluetooth", "blue ?tooth", global("bluetooth_on"), listOf("cmd", "bluetooth_manager"), "enable", "disable"),
    /** The command's own "on" would silence alarms too. */
    DISTURB("Do not disturb", "do not disturb|don ?t disturb|dnd|(?:chế độ )?(?:không|đừng) làm phiền", global("zen_mode"), listOf("cmd", "notification", "set_dnd"), "priority", "off"),
    /** Set in another way, see PhoneUserService. */
    DARK("Dark mode", "dark(?: theme)?|(?:chế độ|giao diện|nền) tối", listOf("dumpsys", "uimode"), emptyList(), "", "", Regex("mComputedNightMode=true"), Regex("mComputedNightMode=false")),
    PLANE("Airplane mode", "(?:airplane|aeroplane|flight)(?= mode)|(?:chế độ )?máy bay", global("airplane_mode_on"), listOf("cmd", "connectivity", "airplane-mode"), "enable", "disable"),
    DATA("Mobile data", "(?:mobile|cellular) data|dữ liệu di động|dữ liệu mạng|4g", global("mobile_data"), listOf("cmd", "phone", "data"), "enable", "disable"),
    LOCATION("Location", "location(?: services?)?|gps|(?:dịch vụ )?(?:vị trí|định vị)", listOf("settings", "get", "secure", "location_mode"), listOf("cmd", "location", "set-location-enabled"), "true", "false"),
    ROTATE("Auto-rotate", "auto ?rotat(?:e|ion)|screen rotation|(?:tự động |tự )?xoay(?: màn hình)?(?: tự động)?", listOf("settings", "get", "system", "accelerometer_rotation"), listOf("settings", "put", "system", "accelerometer_rotation"), "1", "0"),
    NFC("NFC", "nfc", listOf("dumpsys", "nfc"), listOf("svc", "nfc"), "enable", "disable", Regex("mState=on"), Regex("mState=off"));

    fun turn(on: Boolean) = set + if (on) this.on else off

    companion object {
        /** What people say, for the speech recogniser. Each one knows a single language, so the mixed ones need the help most. */
        val HINTS = listOf("tiết kiệm pin", "không làm phiền", "chế độ tối", "chế độ máy bay", "dữ liệu di động", "định vị", "battery saver", "do not disturb", "dark mode", "airplane mode", "mobile data", "Wi-Fi", "Bluetooth")
            .flatMap { name -> listOf("turn on $name", "turn off $name", "bật $name", "tắt $name") }
    }
}

private fun global(key: String) = listOf("settings", "get", "global", key)
