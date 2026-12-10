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
import io.github.andrewhnn.foldsync.hotspot.ApState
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

    fun start(): String = guarded("start") { steps ->
        probeSamsungOnce()
        val ie = try {
            ensureAppleIe(steps)
        } catch (t: Throwable) {
            // Still start the hotspot; the Mac can join by SSID even without the element.
            "failed(${describe(t)})"
        }
        val (code, sig) = tetherCall("startTethering")
        step(steps, "startTethering $sig -> $code")
        if (code == TETHER_OK) "ok ie=$ie $sig" else "error startTethering=$code ie=$ie $sig"
    }

    fun stop(): String = guarded("stop") { steps ->
        val (code, sig) = tetherCall("stopTethering")
        step(steps, "stopTethering $sig -> $code")
        if (code == TETHER_OK) "ok $sig" else "error stopTethering=$code $sig"
    }

    /**
     * Reads the live soft AP config and reports whether the Apple element is in it. With [reapply] and the
     * element missing, writes it back (setSoftApConfiguration, plus any Samsung vendor setter found).
     * Returns "present", "missing", "reapplied set=<result> now=<present|missing>" or "error ...".
     */
    fun checkIe(reapply: Boolean): String = guarded("checkIe(reapply=$reapply)") { steps ->
        val config = softApConfig()
        val elements = vendorElements(config)
        val present = AppleIe.isPresent(elements)
        step(steps, "live config: vendorElements=${elements.size} appleIe=$present")
        if (present || !reapply) return@guarded if (present) "present" else "missing"
        val set = writeIe(config, steps)
        val now = AppleIe.isPresent(vendorElements(softApConfig()))
        "reapplied set=$set now=${if (now) "present" else "missing"}"
    }

    fun info(): Bundle {
        val b = Bundle()
        val w = runCatching { wifi() }.getOrNull()
        val enabledState = w?.let { wm ->
            try {
                invoke(wm, "getWifiApEnabledState") as? Int
            } catch (t: Throwable) {
                logOnce("getWifiApEnabledState", "getWifiApEnabledState failed: ${describe(t)}")
                null
            }
        }
        val isApEnabled = w?.let { wm ->
            // Not in AOSP's IWifiManager (WifiManager derives it from the state) but present on some builds.
            if (wm.javaClass.methods.none { it.name == "isWifiApEnabled" }) {
                null
            } else {
                try {
                    invoke(wm, "isWifiApEnabled") as? Boolean
                } catch (t: Throwable) {
                    logOnce("isWifiApEnabled", "isWifiApEnabled failed: ${describe(t)}")
                    null
                }
            }
        }
        val iface = apIface()
        val apState = ApState.derive(enabledState, isApEnabled, iface != null)
        b.putInt("apState", apState)
        b.putString("apSrc", "getWifiApEnabledState=$enabledState isWifiApEnabled=$isApEnabled iface=$iface")
        try {
            val config = softApConfig()
            @Suppress("DEPRECATION")
            config.ssid?.let { b.putString("ssid", it) }
            config.passphrase?.let { b.putString("pass", it) }
            b.putBoolean("ie", AppleIe.isPresent(vendorElements(config)))
        } catch (t: Throwable) {
            Log.w(TAG, "getSoftApConfiguration failed: ${describe(t)}")
        }
        b.putLong("rx", iface?.let { rxPackets(it) } ?: -1L)
        b.putInt("neigh", iface?.let { neighbours(it) } ?: -1)
        return b
    }

    private val loggedOnce = HashSet<String>()

    private fun logOnce(key: String, msg: String) {
        synchronized(loggedOnce) { if (!loggedOnce.add(key)) return }
        Log.w(TAG, msg)
    }

    /** Logs one step of a binder call and keeps it for the result string (the app logs that too). */
    private fun step(steps: MutableList<String>, msg: String) {
        Log.i(TAG, msg)
        steps += msg
    }

    /** Runs [block], logs and returns its result followed by the steps it logged ("result | step; step"). */
    private inline fun guarded(what: String, block: (MutableList<String>) -> String): String {
        val steps = ArrayList<String>()
        Log.i(TAG, "$what: begin")
        val result = try {
            block(steps)
        } catch (t: Throwable) {
            "error ${describe(t)}"
        }
        Log.i(TAG, "$what: $result")
        return if (steps.isEmpty()) result else "$result | ${steps.joinToString("; ")}"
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
    private fun ensureAppleIe(steps: MutableList<String>): String {
        val config = softApConfig()
        val elements = vendorElements(config)
        @Suppress("DEPRECATION")
        step(
            steps,
            "config read: ssid=${config.ssid != null} security=${config.securityType} " +
                "vendorElements=${elements.size} appleIe=${AppleIe.isPresent(elements)}",
        )
        if (AppleIe.merge(elements) == null) {
            step(steps, "merge: already present")
            return "present"
        }
        val set = writeIe(config, steps)
        if (set == false) throw IllegalStateException("setSoftApConfiguration returned false")
        return "added"
    }

    /** Writes [config] with the Apple element merged in. Returns setSoftApConfiguration's result (Boolean or null for void). */
    private fun writeIe(config: SoftApConfiguration, steps: MutableList<String>): Any? {
        val merged = AppleIe.merge(vendorElements(config)) ?: return "unchanged"
        step(steps, "merge: ${merged.size} element(s) after adding the Apple element")
        val elements = merged.map { ScanResult.InformationElement(it.id, it.idExt, it.bytes) }
        val builder = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
            .getConstructor(SoftApConfiguration::class.java)
            .newInstance(config)
        builder.javaClass.getMethod("setVendorElements", List::class.java).invoke(builder, elements)
        // Samsung builds may carry their own vendor-element field; set it too if a setter exists.
        builder.javaClass.methods
            .filter {
                it.name != "setVendorElements" && it.name.contains("vendor", ignoreCase = true) &&
                    it.parameterTypes.size == 1 && List::class.java.isAssignableFrom(it.parameterTypes[0])
            }
            .forEach { m ->
                val r = runCatching { m.invoke(builder, elements) }
                step(steps, "extra setter ${signature(m)}: ${r.exceptionOrNull()?.let { describe(it) } ?: "ok"}")
            }
        val updated = builder.javaClass.getMethod("build").invoke(builder) as SoftApConfiguration
        val wm = wifi()
        val m = wm.javaClass.methods.firstOrNull { it.name == "setSoftApConfiguration" }
        val ok = invoke(wm, "setSoftApConfiguration", updated)
        step(steps, "setSoftApConfiguration ${m?.let { signature(it) }} -> $ok")
        return ok
    }

    // ---- Samsung probe (log only) ----

    @Volatile private var probed = false

    /**
     * Logs Samsung-specific soft AP / vendor element methods once per process, to see what One UI offers
     * (it strips our element from the config after tethering starts).
     */
    private fun probeSamsungOnce() {
        if (probed) return
        probed = true
        val interesting = Regex("(?i)(vendor|softap|wifiap|hotspot|mhs|apconfig|apstate|apenabled|tether)")
        fun methods(cls: Class<*>, filter: (String) -> Boolean): List<String> =
            runCatching { cls.methods.map { it.name }.filter(filter).distinct().sorted() }.getOrDefault(emptyList())
        fun logList(label: String, names: List<String>) {
            if (names.isEmpty()) {
                Log.i(TAG, "probe $label: none")
                return
            }
            names.joinToString(",").chunked(800).forEachIndexed { i, chunk -> Log.i(TAG, "probe $label[$i]: $chunk") }
        }
        val samsungOnly = { n: String -> n.startsWith("sem", ignoreCase = true) && interesting.containsMatchIn(n) || n.contains("vendor", true) }
        for (name in listOf(
            "android.net.wifi.WifiManager",
            "android.net.wifi.IWifiManager",
            "android.net.wifi.SoftApConfiguration",
            "android.net.wifi.SoftApConfiguration\$Builder",
        )) {
            val cls = runCatching { Class.forName(name) }.getOrNull()
            if (cls == null) Log.i(TAG, "probe $name: class not found") else logList(name, methods(cls, samsungOnly))
        }
        for (name in listOf(
            "com.samsung.android.wifi.SemWifiManager",
            "com.samsung.android.wifi.ISemWifiManager",
            "com.samsung.android.wifi.SemWifiApManager",
            "com.samsung.android.server.wifi.softap.SemWifiApConfiguration",
        )) {
            val cls = runCatching { Class.forName(name) }.getOrNull()
            if (cls == null) Log.i(TAG, "probe $name: class not found")
            else logList(name, methods(cls) { interesting.containsMatchIn(it) || it.contains("Ap") })
        }
        // System services that look Wi-Fi/hotspot related, with their AIDL interface and matching methods.
        try {
            val sm = Class.forName("android.os.ServiceManager")
            @Suppress("UNCHECKED_CAST")
            val all = (sm.getMethod("listServices").invoke(null) as Array<String>?).orEmpty()
            val wifiish = all.filter { Regex("(?i)(wifi|mhs|hotspot|tether|softap)").containsMatchIn(it) }
            Log.i(TAG, "probe services: ${wifiish.joinToString(",")}")
            for (svc in wifiish) {
                val desc = runCatching { (sm.getMethod("getService", String::class.java).invoke(null, svc) as IBinder?)?.interfaceDescriptor }
                    .getOrNull()
                val cls = desc?.let { d -> runCatching { Class.forName(d) }.getOrNull() }
                if (cls == null) {
                    Log.i(TAG, "probe service $svc: $desc (class not loadable)")
                } else {
                    logList("service $svc ($desc)", methods(cls) { interesting.containsMatchIn(it) })
                }
            }
        } catch (t: Throwable) {
            Log.i(TAG, "probe services failed: ${describe(t)}")
        }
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
