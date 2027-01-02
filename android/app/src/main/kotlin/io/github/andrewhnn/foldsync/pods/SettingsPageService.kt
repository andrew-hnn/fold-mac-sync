package io.github.andrewhnn.foldsync.pods

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import io.github.andrewhnn.foldsync.BuildConfig
import io.github.andrewhnn.foldsync.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Puts Bridge's controls on the AirPods' page in Android's Bluetooth settings. The phone's Bluetooth record for the
 * AirPods (metadata key 25) names the app that lays the page out; Settings binds to it.
 *
 * Android has no public API for this. The calls and their layout follow AOSP's SettingsLib, package
 * com.android.settingslib.bluetooth.devicesettings, written by hand here because only these few are needed:
 *  - the page: call 1 or 2 (device, callback[, options]) answers the callback with the list of items;
 *  - the controls: 1 status, 2 listen, 3 stop listening, 4 the owner changed something.
 */
class SettingsPageService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Each open page, with the address of its AirPods. */
    private val listeners = mutableMapOf<IBinder, String?>()

    override fun onCreate() {
        super.onCreate()
        PodsState.status.onEach { send() }.launchIn(scope)
        PodsPrefs.earPauseChanges.onEach { send() }.launchIn(scope)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = when (intent?.action) {
        ACTION_PAGE -> page
        ACTION_CONTROLS -> controls
        else -> null
    }

    /** Settings runs as the system; SystemUI shows the same controls in its Bluetooth panel. */
    private fun allowed(): Boolean {
        val uid = Binder.getCallingUid()
        return uid == Process.SYSTEM_UID || packageManager.getPackagesForUid(uid).orEmpty().contains("com.android.systemui")
    }

    private val page = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != 1 && code != 2) return super.onTransact(code, data, reply, flags)
            data.enforceInterface("$LIB.IDeviceSettingsConfigProviderService")
            if (!allowed()) throw SecurityException("not for this app")
            data.readDevice()
            val callback = data.readStrongBinder()
            reply?.writeNoException()
            callback.call("IGetDeviceSettingsConfigCallback") {
                writeInt(1) // status present
                writeBoolean(true)
                writeBundle(Bundle.EMPTY)
                writeInt(1) // page present
                writeItems(MAIN)
                writeItems(emptyList()) // "More settings"
                writeParcelable(null, 0) // its help item
                writeBundle(Bundle.EMPTY)
            }
            return true
        }
    }

    private val controls = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in 1..4) return super.onTransact(code, data, reply, flags)
            data.enforceInterface("$LIB.IDeviceSettingsProviderService")
            if (!allowed()) throw SecurityException("not for this app")
            when (code) {
                1 -> reply?.run {
                    writeNoException()
                    writeInt(1)
                    writeBoolean(true)
                    writeBundle(Bundle.EMPTY)
                }
                2 -> {
                    val address = data.readDevice()
                    val listener = data.readStrongBinder() ?: return true
                    scope.launch {
                        if (listener !in listeners) runCatching { listener.linkToDeath({ drop(listener) }, 0) }
                        listeners[listener] = address
                        send()
                    }
                }
                3 -> {
                    data.readDevice()
                    data.readStrongBinder()?.let(::drop)
                }
                4 -> {
                    val address = data.readDevice()
                    if (data.readInt() == 0) return true
                    val id = data.readInt()
                    data.readBundle(javaClass.classLoader)
                    when (data.readInt()) {
                        TYPE_SWITCH -> data.readBoolean().let { scope.launch { switched(id, it) } }
                        TYPE_TOGGLES -> data.readInt().let { scope.launch { picked(address, id, it) } }
                    }
                }
            }
            return true
        }
    }

    private fun drop(listener: IBinder) {
        scope.launch { listeners.remove(listener) }
    }

    private fun picked(address: String?, id: Int, index: Int) {
        val mode = NoiseMode.entries.getOrNull(index)
        Log.i(TAG, "settings page: $id -> $mode")
        if (id == ID_NOISE && mode != null && isCurrent(address)) PodsService.setMode(this, mode)
        send()
    }

    /** The page belongs to the AirPods that Bridge controls now, not to another pair. */
    private fun isCurrent(address: String?) = address != null && address.equals(PodsState.status.value.address, ignoreCase = true)

    private fun switched(id: Int, on: Boolean) {
        Log.i(TAG, "settings page: $id -> $on")
        if (id == ID_EAR) PodsPrefs(this).earPause = on
        send()
    }

    private val icons: List<Bitmap> by lazy {
        listOf(R.drawable.ic_noise_off, R.drawable.ic_noise_cancellation, R.drawable.ic_noise_transparency)
            .map { ContextCompat.getDrawable(this, it)!!.toBitmap(96, 96) }
    }

    /** All controls as they are now, to every open page. */
    private fun send() {
        val s = PodsState.status.value
        val mode = s.asked ?: s.mode
        val earPause = PodsPrefs(this).earPause
        for ((listener, address) in listeners.toList()) listener.call("IDeviceSettingsListener") {
            // Not before the AirPods said which mode they are in: the page has no "unknown".
            val ready = s.link == PodsState.Link.READY && mode != null && isCurrent(address)
            writeInt(2)

            writeInt(1)
            writeInt(ID_NOISE)
            writeBundle(Bundle.EMPTY)
            writeInt(TYPE_TOGGLES)
            writeString("Noise control")
            writeInt(NoiseMode.entries.size)
            NoiseMode.entries.forEachIndexed { i, mode ->
                writeInt(1)
                writeString(mode.label)
                writeParcelable(icons[i], 0)
                writeBundle(Bundle.EMPTY)
            }
            writeInt((mode ?: NoiseMode.OFF).ordinal)
            writeBoolean(ready) // in use
            writeBoolean(ready) // may be changed
            writeBundle(Bundle.EMPTY)

            writeInt(1)
            writeInt(ID_EAR)
            writeBundle(Bundle.EMPTY)
            writeInt(TYPE_SWITCH)
            writeString("Pause when you take them off")
            writeString("Plays again when you put them back on")
            writeParcelable(null, 0) // icon
            writeInt(0) // no action on a tap
            writeBoolean(true) // has a switch
            writeBoolean(earPause)
            writeBoolean(true)
            writeBundle(Bundle.EMPTY)
        }
    }

    private fun IBinder.call(name: String, write: Parcel.() -> Unit) {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken("$LIB.$name")
            data.write()
            transact(1, data, null, IBinder.FLAG_ONEWAY)
        } catch (e: Exception) {
            Log.w(TAG, "settings page: $name failed", e)
        } finally {
            data.recycle()
        }
    }

    /** The address. */
    private fun Parcel.readDevice(): String? {
        if (readInt() == 0) return null
        return readString().also { readBundle(SettingsPageService::class.java.classLoader) }
    }

    private fun Parcel.writeItems(items: List<Item>) {
        writeInt(items.size)
        for (item in items) {
            val ours = item.key == null
            writeInt(1)
            writeInt(item.id)
            writeString(packageName.takeIf { ours })
            writeString(SettingsPageService::class.java.name.takeIf { ours })
            writeString(ACTION_CONTROLS.takeIf { ours })
            writeBoolean(false) // highlighted
            writeString(item.key)
            writeBundle(Bundle.EMPTY)
        }
    }

    /** One row: a part of Android's own page by its [key], or a control of ours. */
    private class Item(val id: Int, val key: String? = null)

    companion object {
        private const val TAG = "BridgePods"
        private const val LIB = "com.android.settingslib.bluetooth.devicesettings"
        const val ACTION_PAGE = "io.github.andrewhnn.foldsync.pods.SETTINGS_PAGE"
        const val ACTION_CONTROLS = "io.github.andrewhnn.foldsync.pods.SETTINGS_CONTROLS"

        /** What the Bluetooth record holds to name this service. */
        val ENTRY = listOf(
            "PACKAGE_NAME" to BuildConfig.APPLICATION_ID,
            "CLASS" to SettingsPageService::class.java.name,
            "ACTION" to ACTION_PAGE,
        ).joinToString("") { (k, v) -> "<DEVICE_SETTINGS_CONFIG_$k>$v</DEVICE_SETTINGS_CONFIG_$k>" }

        private const val TYPE_SWITCH = 1
        private const val TYPE_TOGGLES = 2
        private const val ID_NOISE = 1001
        private const val ID_EAR = 3001

        /** Android's own parts stay, in their own order. A part that is not listed would disappear. */
        private val MAIN = listOf(
            Item(1, "bluetooth_details_banner"),
            Item(22, "general_bluetooth_device_header"),
            Item(2, "advanced_bluetooth_device_header"),
            Item(3, "le_audio_bluetooth_device_header"),
            Item(4, "hearing_aid_pair_other_button"),
            Item(5, "hearing_aid_space_layout"),
            Item(6, "action_buttons"),
            Item(ID_NOISE),
            Item(ID_EAR),
            Item(7, "device_stylus"),
            Item(23, "audio_sharing_control"),
            Item(9, "bt_device_slice_category"),
            Item(10, "device_companion_apps"),
            Item(11, "hearing_device_group"),
            Item(13, "spatial_audio_group"),
            Item(14, "bluetooth_profiles"),
            Item(12, "bluetooth_audio_device_type_group"),
            Item(15, "bt_extra_options"),
            Item(16, "bluetooth_related_tools"),
            Item(17, "data_sync_group"),
            Item(18, "keyboard_settings"),
            Item(24, "game_controller_settings"),
            Item(19, "device_details_footer"),
        )
    }
}
