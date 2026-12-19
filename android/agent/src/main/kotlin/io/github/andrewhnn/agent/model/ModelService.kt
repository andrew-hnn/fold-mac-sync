package io.github.andrewhnn.agent.model

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.google.ai.edge.litertlm.Engine
import io.github.andrewhnn.agent.Gemma
import io.github.andrewhnn.models.speech.EngineStatus
import io.github.andrewhnn.models.speech.ModelStore
import io.github.andrewhnn.models.speech.WhisperEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The one on-device model host for our apps (Agent, Recap). Callers bind with the signature permission
 * io.github.andrewhnn.agent.permission.USE_MODELS. Gemma is loaded on first use and unloaded after
 * [IDLE_MS] without requests, so its ~2.5 GB doesn't stay resident. Whisper (NPU) plugs into [transcribe]
 * once the engine module exists.
 */
class ModelService : Service() {
    private val ids = AtomicInteger()
    private val running = ConcurrentHashMap<Int, Future<*>>()
    // One model request at a time: the engine isn't built for concurrent conversations.
    private val worker = Executors.newSingleThreadExecutor()
    private val timer = ScheduledThreadPoolExecutor(1)
    private var engine: Engine? = null
    private var whisper: WhisperEngine? = null
    private var unload: ScheduledFuture<*>? = null

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        worker.execute { closeEngine() }
        worker.shutdown(); timer.shutdownNow()
    }

    @Synchronized private fun closeEngine() {
        runCatching { engine?.close() }; engine = null
        runCatching { whisper?.close() }; whisper = null
    }

    @Synchronized private fun whisper(): WhisperEngine {
        unload?.cancel(false)
        val w = whisper ?: WhisperEngine(ModelStore(this)).also { whisper = it }
        unload = timer.schedule({ worker.execute { closeEngine() } }, IDLE_MS, TimeUnit.MILLISECONDS)
        return w
    }

    @Synchronized private fun engine(): Engine {
        unload?.cancel(false)
        val e = engine ?: Gemma.open(this).also { engine = it }
        unload = timer.schedule({ worker.execute { closeEngine() } }, IDLE_MS, TimeUnit.MILLISECONDS)
        return e
    }

    private val binder = object : IModelService.Stub() {
        override fun transcribe(audio: ParcelFileDescriptor, lang: String, cb: IModelCallback): Int {
            val id = ids.incrementAndGet()
            val bytes = try { ParcelFileDescriptor.AutoCloseInputStream(audio).use { it.readBytes() } }
            catch (e: Throwable) { cb.onError(id, "Couldn't read the audio: ${e.message}"); return id }
            if (ModelStore(this@ModelService).status !is EngineStatus.Ready) {
                cb.onError(id, "Whisper isn't downloaded; open Agent and download it first"); return id
            }
            running[id] = worker.submit {
                try {
                    val segs = runBlocking { whisper().transcribeSegments(asWav(bytes), lang) }
                    cb.onSegments(id, JSONArray(segs.map { it.toJson() }).toString())
                } catch (e: Throwable) {
                    cb.onError(id, e.message ?: e.toString())
                } finally { running.remove(id) }
            }
            return id
        }

        override fun generate(system: String, prompt: String, cb: IModelCallback): Int {
            val id = ids.incrementAndGet()
            if (!Gemma.available(this@ModelService)) { cb.onError(id, "Gemma isn't downloaded; open Agent and download it first"); return id }
            running[id] = worker.submit {
                try {
                    val text = engine().createConversation().use { it.sendMessage("$system\n\n$prompt").toString().trim() }
                    cb.onText(id, text)
                } catch (e: Throwable) {
                    cb.onError(id, e.message ?: e.toString())
                } finally { running.remove(id) }
            }
            return id
        }

        override fun cancel(id: Int) { running.remove(id)?.cancel(true) }

        override fun status() = Gemma.status(this@ModelService) + "\nWhisper: " + ModelStore(this@ModelService).status
    }

    /** Accepts a WAV file as is, or raw 16 kHz mono 16-bit PCM, which gets a header. */
    private fun asWav(b: ByteArray): ByteArray {
        if (b.size > 44 && String(b, 0, 4) == "RIFF") return b
        val h = ByteBuffer.allocate(44 + b.size).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + b.size).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
        h.put("data".toByteArray()).putInt(b.size).put(b)
        return h.array()
    }

    private companion object { const val IDLE_MS = 120_000L }
}
