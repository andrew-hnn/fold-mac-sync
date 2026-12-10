package io.github.andrewhnn.foldsync.shizuku

import android.annotation.SuppressLint
import android.app.Application
import android.app.Instrumentation
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Feasibility probe (logs only, tag FoldSyncCallAudio): can the shell UserService (uid 2000, which holds
 * CALL_AUDIO_INTERCEPTION, CAPTURE_AUDIO_OUTPUT, MODIFY_AUDIO_ROUTING) capture and inject cell-call audio?
 *
 * Logs which AudioManager call-audio system APIs exist, whether they answer, and during a call whether the
 * downlink extraction AudioRecord / uplink injection AudioTrack can be created, plus the RMS level (a number)
 * of ~1 s read from each working record. Never logs or keeps audio content.
 *
 * The Context is built the way scrcpy's server does it (Workarounds.java / FakeContext.java): an ActivityThread
 * with a system context, wrapped so the package / op package / attribution are "com.android.shell".
 *
 * Runs on its own thread, one probe at a time; every step catches Throwable, so it cannot hurt the service.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "BlockedPrivateApi")
internal object CallAudioProbe {

    private const val TAG = "FoldSyncCallAudio"
    private const val SHELL_PACKAGE = "com.android.shell"
    private const val SAMPLE_RATE = 16_000
    private const val READ_MS = 1_000L

    private val running = AtomicBoolean(false)
    private val thread by lazy { HandlerThread("FoldSyncCallAudio").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }
    private var context: Context? = null
    private var contextTried = false

    /**
     * The shell Context (built once, on the probe thread, which has a Looper), for [CallAudioStream].
     * Waits up to [timeoutMs] (a running probe finishes first). Null if it can't be built.
     */
    fun shellContext(timeoutMs: Long = 4_000): Context? = try {
        val latch = java.util.concurrent.CountDownLatch(1)
        var out: Context? = null
        handler.post {
            try {
                out = context()
            } finally {
                latch.countDown()
            }
        }
        latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        out
    } catch (t: Throwable) {
        Log.w(TAG, "shellContext: ${describe(t)}")
        null
    }

    /** AudioManager bound to the shell context. */
    fun shellAudioManager(ctx: Context?): AudioManager? = audioManager(ctx)

    /** AudioRecord on [source] at 16 kHz mono PCM16, built with the shell context. */
    fun buildCallRecord(ctx: Context?, source: Int): AudioRecord {
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        return buildRecord(ctx, source, format)
    }

    /** Starts a probe in the background unless one is running. Returns at once. Never throws. */
    fun probeAsync(reason: String): String = try {
        if (!running.compareAndSet(false, true)) {
            Log.i(TAG, "probe($reason): already running, skipped")
            "busy"
        } else {
            handler.post {
                try {
                    probe(reason)
                } catch (t: Throwable) {
                    Log.w(TAG, "probe($reason) failed: ${describe(t)}")
                } finally {
                    running.set(false)
                }
            }
            "started"
        }
    } catch (t: Throwable) {
        running.set(false)
        "error ${describe(t)}"
    }

    private fun probe(reason: String) {
        Log.i(TAG, "probe($reason) begin uid=${Process.myUid()} sdk=${Build.VERSION.SDK_INT} device=${Build.MODEL}")
        val ctx = context()
        Log.i(TAG, "context: ${ctx?.let { "${it.javaClass.simpleName} pkg=${it.opPackageName}" } ?: "none"}")
        if (ctx != null) logPermissions(ctx)
        logMethods()
        val am = audioManager(ctx)
        Log.i(TAG, "AudioManager: ${am?.let { "ok" } ?: "none"}")
        var mode = -1
        if (am != null) {
            mode = step("getMode") { am.mode } ?: -1
            Log.i(TAG, "mode=$mode (2=IN_CALL 3=IN_COMMUNICATION)")
            for (name in listOf(
                "isPstnCallAudioInterceptable",
                "isUplinkCallAudioInjectable",
                "isCallAudioInterceptable",
                "isDownlinkCallAudioExtractable",
            )) {
                val m = AudioManager::class.java.methods.firstOrNull { it.name == name && it.parameterTypes.isEmpty() }
                if (m == null) {
                    Log.i(TAG, "$name: absent")
                } else {
                    Log.i(TAG, "$name: ${step(name) { m.invoke(am) }}")
                }
            }
            logTelephonyDevices(am)
        }
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        val outFormat = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        if (am != null) {
            // Downlink extraction (what the far end says).
            val record = step("getCallDownlinkExtractionAudioRecord") {
                invokeByName(am, "getCallDownlinkExtractionAudioRecord", format) as AudioRecord?
            }
            Log.i(TAG, "getCallDownlinkExtractionAudioRecord: ${record?.let { "ok state=${it.state}" } ?: "null/failed"}")
            if (record != null) measure("downlinkExtraction", record)
            // Uplink injection (what the far end hears). Created and released only, nothing is played.
            val track = step("getCallUplinkInjectionAudioTrack") {
                invokeByName(am, "getCallUplinkInjectionAudioTrack", outFormat) as AudioTrack?
            }
            Log.i(TAG, "getCallUplinkInjectionAudioTrack: ${track?.let { "ok state=${it.state}" } ?: "null/failed"}")
            track?.let { t -> step("track.release") { t.release() } }
        }
        // Fallback: plain AudioRecord on the voice-call capture sources (need CAPTURE_AUDIO_OUTPUT).
        for ((name, source) in listOf(
            "VOICE_DOWNLINK" to MediaRecorder.AudioSource.VOICE_DOWNLINK,
            "VOICE_CALL" to MediaRecorder.AudioSource.VOICE_CALL,
            "VOICE_UPLINK" to MediaRecorder.AudioSource.VOICE_UPLINK,
        )) {
            val record = step("AudioRecord($name)") { buildRecord(ctx, source, format) }
            Log.i(TAG, "AudioRecord source=$name($source): ${record?.let { "ok state=${it.state}" } ?: "null/failed"}")
            if (record != null) measure(name, record)
        }
        Log.i(TAG, "probe($reason) end mode=$mode")
    }

    // ---- context, mirroring scrcpy's Workarounds + FakeContext ----

    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = SHELL_PACKAGE
        override fun getOpPackageName(): String = SHELL_PACKAGE
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(2000 /* Process.SHELL_UID */).setPackageName(SHELL_PACKAGE).build()
        override fun getApplicationContext(): Context = this
        override fun createPackageContext(packageName: String?, flags: Int): Context = this
    }

    private fun context(): Context? {
        if (contextTried) return context
        contextTried = true
        context = try {
            val atClass = Class.forName("android.app.ActivityThread")
            var at = step("currentActivityThread") { atClass.getMethod("currentActivityThread").invoke(null) }
            val existing = at != null
            if (at == null) {
                // new ActivityThread(); sCurrentActivityThread = it; mSystemThread = true (needs a Looper: this thread has one)
                at = atClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                atClass.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, at)
                atClass.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(at, true)
                step("fillConfigurationController") {
                    val ccClass = Class.forName("android.app.ConfigurationController")
                    val atiClass = Class.forName("android.app.ActivityThreadInternal")
                    val cc = ccClass.getDeclaredConstructor(atiClass).apply { isAccessible = true }.newInstance(at)
                    atClass.getDeclaredField("mConfigurationController").apply { isAccessible = true }.set(at, cc)
                }
                step("fillAppInfo") {
                    val abdClass = Class.forName("android.app.ActivityThread\$AppBindData")
                    val abd = abdClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                    val info = ApplicationInfo().apply { packageName = SHELL_PACKAGE }
                    abdClass.getDeclaredField("appInfo").apply { isAccessible = true }.set(abd, info)
                    atClass.getDeclaredField("mBoundApplication").apply { isAccessible = true }.set(at, abd)
                }
            }
            val system = atClass.getDeclaredMethod("getSystemContext").apply { isAccessible = true }
                .invoke(at) as Context
            val shell = ShellContext(system)
            if (!existing) {
                step("fillAppContext") {
                    val app = Instrumentation.newApplication(Application::class.java, shell)
                    atClass.getDeclaredField("mInitialApplication").apply { isAccessible = true }.set(at, app)
                }
            }
            Log.i(TAG, "context: ActivityThread ${if (existing) "existing" else "created"}")
            shell
        } catch (t: Throwable) {
            Log.w(TAG, "context: failed ${describe(t)}")
            null
        }
        return context
    }

    private fun audioManager(ctx: Context?): AudioManager? {
        if (ctx == null) return null
        // A fresh AudioManager bound to the shell context (the system context's cached one would use "android").
        return step("new AudioManager(ctx)") {
            AudioManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
                .newInstance(ctx)
        } ?: step("getSystemService(audio)") { ctx.getSystemService(AudioManager::class.java) }
    }

    // ---- logging helpers ----

    private fun logPermissions(ctx: Context) {
        val perms = listOf(
            "android.permission.CALL_AUDIO_INTERCEPTION",
            "android.permission.CAPTURE_AUDIO_OUTPUT",
            "android.permission.MODIFY_PHONE_STATE",
            "android.permission.MODIFY_AUDIO_ROUTING",
            "android.permission.RECORD_AUDIO",
        )
        val out = perms.joinToString(" ") { p ->
            val r = step("checkPermission") { ctx.checkPermission(p, Process.myPid(), Process.myUid()) }
            "${p.substringAfterLast('.')}=${when (r) { 0 -> "granted"; -1 -> "denied"; else -> "?" }}"
        }
        Log.i(TAG, "permissions: $out")
    }

    private fun logMethods() {
        try {
            val keys = listOf("callaudio", "uplink", "downlink", "intercept")
            val methods = AudioManager::class.java.methods
                .filter { m -> keys.any { m.name.lowercase().contains(it) } }
                .map { signature(it) }
                .distinct()
                .sorted()
            Log.i(TAG, "AudioManager methods (${methods.size}):")
            for (s in methods) Log.i(TAG, "  $s")
        } catch (t: Throwable) {
            Log.w(TAG, "method scan failed: ${describe(t)}")
        }
    }

    private fun logTelephonyDevices(am: AudioManager) {
        step("telephony devices") {
            val devices = am.getDevices(AudioManager.GET_DEVICES_ALL)
                .filter { it.type == android.media.AudioDeviceInfo.TYPE_TELEPHONY }
                .joinToString(" ") { "${if (it.isSource) "src" else "sink"}#${it.id}" }
            Log.i(TAG, "telephony devices: [$devices]")
        }
    }

    // ---- audio ----

    @SuppressLint("MissingPermission")
    private fun buildRecord(ctx: Context?, source: Int, format: AudioFormat): AudioRecord {
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val b = AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(min, SAMPLE_RATE * 2) * 2)
        if (ctx != null) b.setContext(ctx)
        return b.build()
    }

    /** Starts [record], reads ~1 s without blocking forever, logs frames and RMS, releases it. */
    private fun measure(name: String, record: AudioRecord) {
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.i(TAG, "$name: not initialized (state=${record.state})")
                return
            }
            record.startRecording()
            Log.i(TAG, "$name: recordingState=${record.recordingState}")
            val buf = ShortArray(SAMPLE_RATE / 10)
            var frames = 0L
            var sumSq = 0.0
            var peak = 0
            var errors = 0
            val deadline = SystemClock.elapsedRealtime() + READ_MS + 500
            while (frames < SAMPLE_RATE && SystemClock.elapsedRealtime() < deadline) {
                val n = record.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING)
                when {
                    n > 0 -> for (i in 0 until n) {
                        val v = buf[i].toInt()
                        sumSq += (v * v).toDouble()
                        if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v)
                        frames++
                    }
                    n == 0 -> SystemClock.sleep(20)
                    else -> { errors++; if (errors > 5) break; SystemClock.sleep(20) }
                }
            }
            buf.fill(0)
            val rms = if (frames > 0) sqrt(sumSq / frames).toInt() else -1
            Log.i(TAG, "$name: frames=$frames rms=$rms peak=$peak readErrors=$errors")
        } catch (t: Throwable) {
            Log.w(TAG, "$name: read failed ${describe(t)}")
        } finally {
            step("$name.stop") { record.stop() }
            step("$name.release") { record.release() }
        }
    }

    // ---- reflection ----

    private fun invokeByName(target: Any, name: String, vararg args: Any): Any? {
        val m = target.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size }
            ?: throw NoSuchMethodException(name)
        return m.invoke(target, *args)
    }

    private fun <T> step(what: String, block: () -> T): T? = try {
        block()
    } catch (t: Throwable) {
        Log.w(TAG, "$what: ${describe(t)}")
        null
    }

    fun describe(t: Throwable): String {
        val c = (t as? InvocationTargetException)?.targetException ?: t
        return "${c.javaClass.simpleName}: ${c.message}"
    }

    private fun signature(m: Method) =
        m.returnType.simpleName + " " + m.name + m.parameterTypes.joinToString(",", "(", ")") { it.simpleName }
}
