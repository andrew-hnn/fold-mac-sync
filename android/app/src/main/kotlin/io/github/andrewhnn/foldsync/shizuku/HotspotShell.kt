package io.github.andrewhnn.foldsync.shizuku

import android.net.wifi.ScanResult
import android.net.wifi.SoftApConfiguration
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import io.github.andrewhnn.foldsync.hotspot.AppleIe
import io.github.andrewhnn.foldsync.hotspot.ApProbe
import io.github.andrewhnn.foldsync.hotspot.Ie
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Instant hotspot, shell side. Runs inside [ClipUserService] (uid 2000, app_process, no hidden-API
 * enforcement) and talks to the system services directly:
 *  - "wifi" (IWifiManager): get/setSoftApConfiguration to add the Apple vendor element
 *    (SoftApConfiguration.Builder#setVendorElements, API 33, @SystemApi), getWifiApEnabledState.
 *  - "tethering" (ITetheringConnector): startTethering/stopTethering with callerPkg "com.android.shell"
 *    (an app's own TetheringManager fails with error 14: the package does not match the shell uid).
 * Signatures vary by release, so methods are picked by name and filled by parameter type.
 * Logs outcomes only; never the passphrase.
 */
internal class HotspotShell {

    companion object {
        private const val TAG = "FoldSyncHotspotSvc"
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val TETHERING_WIFI = 0
        /** TetheringManager.TETHER_ERROR_NO_ERROR */
        private const val TETHER_OK = 0
        /** TetheringManager.CONNECTIVITY_SCOPE_GLOBAL */
        private const val SCOPE_GLOBAL = 1
        private const val LISTENER_DESCRIPTOR = "android.net.IIntResultListener"
        private const val RESULT_TIMEOUT_S = 10L
    }

    private fun service(name: String): IBinder =
        Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, name) as IBinder?
            ?: throw IllegalStateException("$name service not found")

    private fun asInterface(stub: String, binder: IBinder): Any =
        Class.forName("$stub\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            ?: throw IllegalStateException("$stub.asInterface returned null")

    private fun wifi(): Any = asInterface("android.net.wifi.IWifiManager", service("wifi"))

    private fun tethering(): Any = asInterface("android.net.ITetheringConnector", service("tethering"))

    // ---- binder entry points ----

    fun start(): String = guarded("start") {
        val ie = ensureAppleIe()
        val (code, sig) = tetherCall("startTethering")
        if (code == TETHER_OK) "ok ie=$ie $sig" else "error startTethering=$code ie=$ie $sig"
    }

    fun stop(): String = guarded("stop") {
        val (code, sig) = tetherCall("stopTethering")
        if (code == TETHER_OK) "ok $sig" else "error stopTethering=$code $sig"
    }

    fun info(): Bundle {
        val b = Bundle()
        try {
            val w = wifi()
            b.putInt("apState", invoke(w, "getWifiApEnabledState") as? Int ?: -1)
        } catch (t: Throwable) {
            Log.w(TAG, "getWifiApEnabledState failed: ${describe(t)}")
            b.putInt("apState", -1)
        }
        try {
            val config = softApConfig()
            @Suppress("DEPRECATION")
            config.ssid?.let { b.putString("ssid", it) }
            config.passphrase?.let { b.putString("pass", it) }
            b.putBoolean("ie", AppleIe.isPresent(vendorElements(config)))
        } catch (t: Throwable) {
            Log.w(TAG, "getSoftApConfiguration failed: ${describe(t)}")
        }
        val iface = apIface()
        b.putLong("rx", iface?.let { rxPackets(it) } ?: -1L)
        b.putInt("neigh", iface?.let { neighbours(it) } ?: -1)
        return b
    }

    private inline fun guarded(what: String, block: () -> String): String {
        val result = try {
            block()
        } catch (t: Throwable) {
            "error ${describe(t)}"
        }
        Log.i(TAG, "$what: $result")
        return result
    }

    private fun describe(t: Throwable): String {
        val c = (t as? InvocationTargetException)?.targetException ?: t
        return "${c.javaClass.simpleName}: ${c.message}"
    }

    // ---- soft AP config / vendor element ----

    private fun softApConfig(): SoftApConfiguration =
        invoke(wifi(), "getSoftApConfiguration") as SoftApConfiguration?
            ?: throw IllegalStateException("getSoftApConfiguration returned null")

    private fun vendorElements(config: SoftApConfiguration): List<Ie> {
        @Suppress("UNCHECKED_CAST")
        val list = config.javaClass.getMethod("getVendorElements").invoke(config) as List<ScanResult.InformationElement>?
        return list.orEmpty().map { e ->
            val buf = e.bytes.duplicate()
            val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
            Ie(e.id, e.idExt, bytes)
        }
    }

    /** Returns "present", "added" or throws. Writes the config only when the element is missing. */
    private fun ensureAppleIe(): String {
        val config = softApConfig()
        val merged = AppleIe.merge(vendorElements(config)) ?: return "present"
        val elements = merged.map { ScanResult.InformationElement(it.id, it.idExt, it.bytes) }
        val builder = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
            .getConstructor(SoftApConfiguration::class.java)
            .newInstance(config)
        builder.javaClass.getMethod("setVendorElements", List::class.java).invoke(builder, elements)
        val updated = builder.javaClass.getMethod("build").invoke(builder) as SoftApConfiguration
        val ok = invoke(wifi(), "setSoftApConfiguration", updated)
        if (ok == false) throw IllegalStateException("setSoftApConfiguration returned false")
        return "added"
    }

    // ---- tethering ----

    /** Calls ITetheringConnector.[name] and waits for its IIntResultListener. Returns (code, signature). */
    private fun tetherCall(name: String): Pair<Int, String> {
        val connector = tethering()
        val latch = CountDownLatch(1)
        var code = -1
        val binder = object : Binder(LISTENER_DESCRIPTOR) {
            override fun onTransact(c: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (c == FIRST_CALL_TRANSACTION) {
                    data.enforceInterface(LISTENER_DESCRIPTOR)
                    code = data.readInt()
                    latch.countDown()
                    return true
                }
                return super.onTransact(c, data, reply, flags)
            }
        }
        val listenerIface = Class.forName(LISTENER_DESCRIPTOR)
        // A Stub.Proxy around our raw Binder: the connector's proxy writes asBinder() == binder.
        val listener = asInterface(LISTENER_DESCRIPTOR, binder)
        val m = connector.javaClass.methods
            .filter { it.name == name && it.parameterTypes.any { p -> p == listenerIface } }
            .maxByOrNull { it.parameterTypes.size }
            ?: throw NoSuchMethodException("ITetheringConnector.$name")
        var strings = 0
        val args = m.parameterTypes.map { t ->
            when {
                t == listenerIface -> listener
                t == String::class.java -> if (strings++ == 0) SHELL_PACKAGE else null
                t == Int::class.javaPrimitiveType -> TETHERING_WIFI
                t == Boolean::class.javaPrimitiveType -> false
                t.name.contains("TetheringRequest") -> tetheringRequest(t)
                else -> null
            }
        }.toTypedArray()
        m.invoke(connector, *args)
        if (!latch.await(RESULT_TIMEOUT_S, TimeUnit.SECONDS)) {
            throw IllegalStateException("$name: no result in ${RESULT_TIMEOUT_S}s")
        }
        return code to signature(m)
    }

    /** A Wi-Fi tethering request of type [type] (TetheringRequestParcel or TetheringRequest), no entitlement UI. */
    private fun tetheringRequest(type: Class<*>): Any {
        val built = runCatching {
            val builder = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
                .getConstructor(Int::class.javaPrimitiveType)
                .newInstance(TETHERING_WIFI)
            runCatching {
                builder.javaClass.getMethod("setShouldShowEntitlementUi", Boolean::class.javaPrimitiveType)
                    .invoke(builder, false)
            }
            builder.javaClass.getMethod("build").invoke(builder)
        }.getOrNull()
        if (built != null) {
            if (type.isInstance(built)) return built
            runCatching { built.javaClass.getMethod("getParcel").invoke(built) }.getOrNull()
                ?.takeIf { type.isInstance(it) }?.let { return it }
        }
        // Fall back to filling the parcel's public fields.
        val p = type.getConstructor().newInstance()
        fun set(field: String, value: Any) {
            runCatching { type.getField(field).set(p, value) }
        }
        set("tetheringType", TETHERING_WIFI)
        set("exemptFromEntitlementCheck", false)
        set("showProvisioningUi", false)
        set("connectivityScope", SCOPE_GLOBAL)
        return p
    }

    // ---- client activity probe ----

    private fun apIface(): String? = try {
        NetworkInterface.getNetworkInterfaces()?.toList()
            ?.firstOrNull { it.isUp && ApProbe.isApIface(it.name) }?.name
    } catch (t: Throwable) {
        null
    }

    private fun rxPackets(iface: String): Long = try {
        File("/sys/class/net/$iface/statistics/rx_packets").readText().trim().toLong()
    } catch (t: Throwable) {
        -1L
    }

    private fun neighbours(iface: String): Int = try {
        val p = ProcessBuilder("ip", "neigh", "show", "dev", iface).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }
        if (!p.waitFor(3, TimeUnit.SECONDS)) {
            p.destroy()
            -1
        } else if (p.exitValue() != 0) -1 else ApProbe.activeNeighbours(out)
    } catch (t: Throwable) {
        -1
    }

    // ---- reflection helpers ----

    /** Calls [name] on [target], filling parameters by type: first String = shell package, [extra] by type. */
    private fun invoke(target: Any, name: String, vararg extra: Any): Any? {
        val m = target.javaClass.methods
            .filter { it.name == name && it.parameterTypes.all { t -> fillable(t, extra) } }
            .maxByOrNull { it.parameterTypes.size }
            ?: throw NoSuchMethodException("${target.javaClass.name}.$name")
        var strings = 0
        val args = m.parameterTypes.map { t ->
            extra.firstOrNull { t.isInstance(it) }
                ?: when (t) {
                    String::class.java -> if (strings++ == 0) SHELL_PACKAGE else null
                    Int::class.javaPrimitiveType -> 0
                    Boolean::class.javaPrimitiveType -> false
                    else -> null
                }
        }.toTypedArray()
        return m.invoke(target, *args)
    }

    private fun fillable(t: Class<*>, extra: Array<out Any>): Boolean =
        t == String::class.java || t == Int::class.javaPrimitiveType || t == Boolean::class.javaPrimitiveType ||
            extra.any { t.isInstance(it) }

    private fun signature(m: Method) =
        m.name + m.parameterTypes.joinToString(",", "(", ")") { it.simpleName }
}
