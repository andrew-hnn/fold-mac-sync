package io.github.andrewhnn.agent

/**
 * A setting of the phone that can be on or off. What people call it is in the [Dictionary]. The shell user reads it with [read], whose output has [yes] or [no], and sets it with [turn].
 */
enum class Switch(val label: String, val read: List<String>, private val set: List<String>, private val on: String, private val off: String, val yes: Regex = Regex("^\\s*[1-3]\\s*$"), val no: Regex = Regex("^\\s*0\\s*$")) {
    BATTERY("Battery saver", global("low_power"), listOf("cmd", "power", "set-mode"), "1", "0"),
    WIFI("Wi-Fi", global("wifi_on"), listOf("cmd", "wifi", "set-wifi-enabled"), "enabled", "disabled"),
    BLUETOOTH("Bluetooth", global("bluetooth_on"), listOf("cmd", "bluetooth_manager"), "enable", "disable"),
    /** The command's own "on" would silence alarms too. */
    DISTURB("Do not disturb", global("zen_mode"), listOf("cmd", "notification", "set_dnd"), "priority", "off"),
    /** Set in another way, see PhoneUserService. */
    DARK("Dark mode", listOf("dumpsys", "uimode"), emptyList(), "", "", Regex("mComputedNightMode=true"), Regex("mComputedNightMode=false")),
    PLANE("Airplane mode", global("airplane_mode_on"), listOf("cmd", "connectivity", "airplane-mode"), "enable", "disable"),
    DATA("Mobile data", global("mobile_data"), listOf("cmd", "phone", "data"), "enable", "disable"),
    LOCATION("Location", listOf("settings", "get", "secure", "location_mode"), listOf("cmd", "location", "set-location-enabled"), "true", "false"),
    ROTATE("Auto-rotate", listOf("settings", "get", "system", "accelerometer_rotation"), listOf("settings", "put", "system", "accelerometer_rotation"), "1", "0"),
    NFC("NFC", listOf("dumpsys", "nfc"), listOf("svc", "nfc"), "enable", "disable", Regex("mState=on"), Regex("mState=off"));

    fun turn(on: Boolean) = set + if (on) this.on else off
}

private fun global(key: String) = listOf("settings", "get", "global", key)
