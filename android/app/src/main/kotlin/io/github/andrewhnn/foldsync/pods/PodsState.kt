package io.github.andrewhnn.foldsync.pods

import android.content.Context
import android.provider.Settings
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** What Bridge knows about the connected AirPods, for the card and the notification. */
object PodsState {
    enum class Link { NONE, CONNECTING, READY, UNSUPPORTED, FAILED }

    data class Status(
        val link: Link = Link.NONE,
        val name: String? = null,
        val battery: Int? = null,
        val charging: Boolean = false,
        val worn: Boolean? = null,
        val mode: NoiseMode? = null,
        /** Sent, and not confirmed by the AirPods yet. */
        val asked: NoiseMode? = null,
        /** The last mode they did not confirm in time. */
        val unconfirmed: NoiseMode? = null,
        /** Why the phone's own screens don't get the battery, or null. */
        val widgetProblem: String? = null,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    fun update(f: (Status) -> Status) = _status.update(f)
}

/** The owner's choices on the AirPods card. */
class PodsPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("pods", Context.MODE_PRIVATE)
    private val boot by lazy { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0) }

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()
    var earPause: Boolean
        get() = prefs.getBoolean("ear_pause", true)
        set(v) = prefs.edit().putBoolean("ear_pause", v).apply()
    var widget: Boolean
        get() = prefs.getBoolean("widget", true)
        set(v) = prefs.edit().putBoolean("widget", v).apply()

    /** Addresses that may still have a battery value in the phone. Written at once: it guards against process death. */
    var batteryLeft: Set<String>
        get() = prefs.getStringSet("battery_left", null).orEmpty().toSet()
        set(v) = prefs.edit(commit = true) { putStringSet("battery_left", v) }

    /** When Bridge paused for the AirPods coming off, in ms since boot. Null after a reboot. */
    var pausedAt: Long?
        get() = prefs.getLong("paused_at", -1).takeIf { it >= 0 && prefs.getInt("paused_boot", -1) == boot }
        set(v) = prefs.edit { if (v == null) remove("paused_at") else putLong("paused_at", v).putInt("paused_boot", boot) }

    /** The model number these AirPods gave, or null before the first connection. */
    fun model(address: String): String? = prefs.getString("model_$address", null)
    fun setModel(address: String, number: String) = prefs.edit { putString("model_$address", number) }
}
