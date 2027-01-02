package io.github.andrewhnn.foldsync.pods

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Binder
import android.util.Log
import io.github.andrewhnn.foldsync.screen.ShellContext
import kotlin.system.exitProcess

/**
 * Shizuku UserService (shell, uid 2000) for the one call the app may not make: BluetoothDevice.setMetadata needs
 * BLUETOOTH_PRIVILEGED. Pixel's battery widget reads these values. Main battery alone gives one entry; the keys for
 * earbuds would give a left and a right one. The same call names the app behind the page in Bluetooth settings.
 *
 * Must keep a public no-argument constructor (Shizuku instantiates it reflectively).
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "MissingPermission")
class PodsUserService : IPodsShell.Stub() {
    override fun destroy() = exitProcess(0)

    override fun setSound(address: String, toDevice: Boolean): String {
        val token = Binder.clearCallingIdentity()
        return try {
            val adapter = manager.adapter
            if (!adapter.isEnabled) return "error Bluetooth is off"
            // Media and calls apart: the music can be on a Bluetooth speaker while the AirPods have the calls.
            val uses = listOf(BluetoothProfile.A2DP to ACTIVE_MEDIA, BluetoothProfile.HEADSET to ACTIVE_CALLS)
            val here = uses.filter { (profile, _) -> isActive(adapter, profile, address) }
            val change = if (toDevice) uses.filter { (profile, _) -> active(adapter, profile).isEmpty() } else here
            if (change.isEmpty()) return if (toDevice && here.isNotEmpty()) "ok" else "elsewhere"
            val use = if (change.size == 2) ACTIVE_ALL else change.single().second
            if (toDevice) {
                BluetoothAdapter::class.java.getMethod("setActiveDevice", BluetoothDevice::class.java, Int::class.javaPrimitiveType)
                    .invoke(adapter, adapter.getRemoteDevice(address), use)
            } else {
                BluetoothAdapter::class.java.getMethod("removeActiveDevice", Int::class.javaPrimitiveType).invoke(adapter, use)
            }
            repeat(20) {
                if (change.all { (profile, _) -> isActive(adapter, profile, address) == toDevice }) return "ok"
                Thread.sleep(100)
            }
            "error the sound did not move"
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            Log.w("BridgePods", "sound not moved", cause)
            "error ${cause.javaClass.simpleName}: ${cause.message}"
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    /** Addresses of the Bluetooth devices that get the sound of [profile] now. */
    private fun active(adapter: BluetoothAdapter, profile: Int): List<String> =
        (BluetoothAdapter::class.java.getMethod("getActiveDevices", Int::class.javaPrimitiveType).invoke(adapter, profile) as List<*>)
            .mapNotNull { (it as? BluetoothDevice)?.address }

    private fun isActive(adapter: BluetoothAdapter, profile: Int, address: String) =
        active(adapter, profile).any { it.equals(address, ignoreCase = true) }

    override fun setPage(address: String, value: String, onlyOver: String?): String {
        val token = Binder.clearCallingIdentity()
        return try {
            val adapter = manager.adapter
            if (!adapter.isEnabled) return "error Bluetooth is off"
            val device = adapter.getRemoteDevice(address)
            val before = get(device, PAGE)
            if (onlyOver != null && before != onlyOver) return "ok $before"
            if (before != value) set(device, PAGE, value)
            if (get(device, PAGE) == value) "ok $before" else "error the page entry did not change"
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            Log.w("BridgePods", "page not written", cause)
            "error ${cause.javaClass.simpleName}: ${cause.message}"
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun setBattery(address: String, level: Int, charging: Boolean): String {
        val token = Binder.clearCallingIdentity()
        return try {
            val adapter = manager.adapter
            // With Bluetooth off every read is empty, which would look like a value that was removed.
            if (!adapter.isEnabled) return "error Bluetooth is off"
            val device = adapter.getRemoteDevice(address)
            // An empty value removes the entry. setMetadata also returns false for a value that is already there.
            set(device, MAIN_BATTERY, if (level < 0) "" else level.coerceAtMost(100).toString())
            set(device, MAIN_CHARGING, if (level < 0) "" else charging.toString())
            val now = get(device, MAIN_BATTERY)
            if (!adapter.isEnabled) return "error Bluetooth is off"
            if (now == (if (level < 0) "" else level.coerceAtMost(100).toString())) "ok" else "error battery is '$now'"
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            Log.w("BridgePods", "battery not written", cause)
            "error ${cause.javaClass.simpleName}: ${cause.message}"
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private val manager: BluetoothManager by lazy {
        // Registers Bluetooth's service lookup, which a normal app process gets at start; throws if already there.
        runCatching {
            Class.forName("android.app.ActivityThread").getDeclaredMethod("initializeMainlineModules")
                .apply { isAccessible = true }.invoke(null)
        }
        BluetoothManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(ShellContext.context)
    }

    private fun set(device: BluetoothDevice, key: Int, value: String) {
        BluetoothDevice::class.java.getMethod("setMetadata", Int::class.javaPrimitiveType, ByteArray::class.java)
            .invoke(device, key, value.toByteArray())
    }

    private fun get(device: BluetoothDevice, key: Int): String =
        (BluetoothDevice::class.java.getMethod("getMetadata", Int::class.javaPrimitiveType)
            .invoke(device, key) as ByteArray?)?.let { String(it) }.orEmpty()

    private companion object {
        /** BluetoothDevice.METADATA_MAIN_BATTERY and METADATA_MAIN_CHARGING. */
        const val MAIN_BATTERY = 18
        const val MAIN_CHARGING = 19

        /** BluetoothDevice.METADATA_FAST_PAIR_CUSTOMIZED_FIELDS. */
        const val PAGE = 25

        /** BluetoothAdapter.ACTIVE_DEVICE_AUDIO, _PHONE_CALL and _ALL. */
        const val ACTIVE_MEDIA = 0
        const val ACTIVE_CALLS = 1
        const val ACTIVE_ALL = 2
    }
}
