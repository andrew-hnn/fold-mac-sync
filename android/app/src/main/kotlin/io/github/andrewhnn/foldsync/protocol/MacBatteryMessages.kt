package io.github.andrewhnn.foldsync.protocol

import org.json.JSONObject

/** [address] is the Mac's classic Bluetooth one. Without [mark] the device type is left alone: the Mac takes calls. */
data class MacBatteryReport(val address: String, val level: Int, val charging: Boolean, val mark: Boolean)

/** Bodies of `mac_battery` and `mac_battery_state`, see docs/protocol.md. */
object MacBatteryMessages {
    private val ADDRESS = Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")

    fun isOff(body: JSONObject) = body.opt("on") == false

    /** The level to show; null when it is off or the body is not usable. */
    fun parse(body: JSONObject): MacBatteryReport? {
        if (body.opt("on") != true) return null
        val address = body.optString("address").uppercase()
        val level = body.optInt("level", -1)
        if (!ADDRESS.matches(address) || level !in 0..100) return null
        return MacBatteryReport(address, level, body.optBoolean("charging"), body.optBoolean("mark", true))
    }

    /** [error]: "not_paired", "shizuku", "failed" or null. */
    fun state(marked: Boolean, error: String?): JSONObject =
        JSONObject().put("marked", marked).put("error", error ?: JSONObject.NULL)
}
