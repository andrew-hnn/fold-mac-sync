package io.github.andrewhnn.agent.model

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.google.ai.edge.litertlm.Engine
import io.github.andrewhnn.agent.Gemma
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
    private var unload: ScheduledFuture<*>? = null

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        worker.execute { closeEngine() }
        worker.shutdown(); timer.shutdownNow()
    }

    @Synchronized private fun closeEngine() { runCatching { engine?.close() }; engine = null }

    @Synchronized private fun engine(): Engine {
        unload?.cancel(false)
        val e = engine ?: Gemma.open(this).also { engine = it }
        unload = timer.schedule({ worker.execute { closeEngine() } }, IDLE_MS, TimeUnit.MILLISECONDS)
        return e
    }

    private val binder = object : IModelService.Stub() {
        override fun transcribe(audio: ParcelFileDescriptor, lang: String, cb: IModelCallback): Int {
            val id = ids.incrementAndGet()
            runCatching { audio.close() }
            cb.onError(id, "Speech engine not installed yet (Whisper NPU is still being built)")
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

        override fun status() = Gemma.status(this@ModelService) + "\nWhisper NPU: not installed"
    }

    private companion object { const val IDLE_MS = 120_000L }
}
