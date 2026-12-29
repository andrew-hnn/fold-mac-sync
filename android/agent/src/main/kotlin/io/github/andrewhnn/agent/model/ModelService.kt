package io.github.andrewhnn.agent.model

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import io.github.andrewhnn.agent.Gemma
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The one on-device model host for our apps (Agent, Recap). Callers bind with the signature permission
 * io.github.andrewhnn.agent.permission.USE_MODELS. Gemma is loaded on first use and unloaded after
 * [IDLE_MS] without requests, so it doesn't hold its memory all day.
 */
class ModelService : Service() {
    private val ids = AtomicInteger()
    private val running = ConcurrentHashMap<Int, Future<*>>()
    // One request at a time; the engine is only touched on this thread.
    private val worker = Executors.newSingleThreadExecutor()
    private val timer = ScheduledThreadPoolExecutor(1)
    private var loaded: Gemma.Loaded? = null
    private var unload: ScheduledFuture<*>? = null

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        timer.shutdownNow()
        worker.execute { closeEngine() }
        worker.shutdown()
    }

    private fun closeEngine() {
        runCatching { loaded?.engine?.close() }
        loaded = null
    }

    private fun submit(cb: IModelCallback, clips: () -> List<ByteArray>, prompt: String, system: String = ""): Int {
        val id = ids.incrementAndGet()
        if (!Gemma.available(this)) {
            cb.onError(id, "Gemma isn't downloaded. Open Agent and download it first.")
            return id
        }
        val task = java.util.concurrent.FutureTask<Unit>({
            unload?.cancel(false)
            try {
                // Six clips of 30 s, as Recap sends them, need about 4,700 tokens.
                val engine = (loaded ?: Gemma.open(this, Gemma.MAX_TOKENS).also { loaded = it }).engine
                cb.onText(id, Gemma.answer(engine, clips(), prompt, system))
            } catch (e: Throwable) {
                runCatching { cb.onError(id, e.message ?: e.toString()) }
            } finally {
                running.remove(id)
                unload = runCatching { timer.schedule({ worker.execute { closeEngine() } }, IDLE_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            }
        }, Unit)
        running[id] = task
        worker.execute(task)
        return id
    }

    private val binder = object : IModelService.Stub() {
        override fun generate(system: String, prompt: String, cb: IModelCallback): Int =
            submit(cb, { emptyList() }, prompt, system)

        override fun generateFromAudio(clips: Array<ParcelFileDescriptor>, prompt: String, cb: IModelCallback): Int {
            val audio = runCatching { clips.map { fd -> ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() } } }
            return submit(cb, { audio.getOrThrow() }, prompt)
        }

        override fun cancel(id: Int) { running.remove(id)?.cancel(true) }

        override fun status() = Gemma.status(this@ModelService)
    }

    private companion object { const val IDLE_MS = 120_000L }
}
