package io.github.andrewhnn.recap

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import io.github.andrewhnn.agent.model.IModelCallback
import io.github.andrewhnn.agent.model.IModelService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Client for the Agent app's model service (Gemma E4B). Recap holds no model of its own: it binds, sends the
 * audio clips and a prompt, and gets text back. The service is protected by a signature permission.
 */
class ModelClient private constructor(private val ctx: Context, private val conn: ServiceConnection, private val service: IModelService) {

    /** One line for settings screens. */
    fun status(): String = runCatching { service.status() }.getOrDefault("Agent's model service isn't answering")

    /** Answers [prompt] about the clips, which go in order into one context. */
    suspend fun audio(clips: List<ByteArray>, prompt: String): String {
        val files = clips.mapIndexed { i, wav -> File.createTempFile("clip$i", ".wav", ctx.cacheDir).apply { writeBytes(wav) } }
        val fds = files.map { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
        try {
            return request { cb -> service.generateFromAudio(fds.toTypedArray(), prompt, cb) }
        } finally {
            fds.forEach { runCatching { it.close() } }
            files.forEach { it.delete() }
        }
    }

    /** Answers a text-only [prompt] under [system]. */
    suspend fun text(system: String, prompt: String): String = request { cb -> service.generate(system, prompt, cb) }

    private suspend fun request(start: (IModelCallback) -> Int): String {
        val done = CompletableDeferred<String>()
        val cb = object : IModelCallback.Stub() {
            override fun onText(id: Int, text: String) { done.complete(text) }
            override fun onError(id: Int, message: String) { done.completeExceptionally(IllegalStateException(message)) }
        }
        val id = start(cb)
        try {
            return withTimeout(REQUEST_TIMEOUT_MS) { done.await() }
        } catch (e: Throwable) {
            runCatching { service.cancel(id) }
            throw e
        }
    }

    fun close() = runCatching { ctx.unbindService(conn) }

    companion object {
        const val AGENT_PACKAGE = "io.github.andrewhnn.agent"
        private const val ACTION = "io.github.andrewhnn.agent.MODEL"
        private const val BIND_TIMEOUT_MS = 20_000L
        private const val REQUEST_TIMEOUT_MS = 15 * 60_000L

        /** Binds to Agent's model service, or throws a message the user can act on. */
        suspend fun connect(ctx: Context): ModelClient {
            val app = ctx.applicationContext
            lateinit var conn: ServiceConnection
            val binder = try {
                withTimeout(BIND_TIMEOUT_MS) {
                    suspendCancellableCoroutine<IBinder> { cont ->
                        conn = object : ServiceConnection {
                            override fun onServiceConnected(name: ComponentName, service: IBinder) { if (cont.isActive) cont.resume(service) }
                            override fun onServiceDisconnected(name: ComponentName) {}
                            override fun onNullBinding(name: ComponentName) { if (cont.isActive) cont.resumeWithException(IllegalStateException(NOT_AVAILABLE)) }
                            override fun onBindingDied(name: ComponentName) { if (cont.isActive) cont.resumeWithException(IllegalStateException(NOT_AVAILABLE)) }
                        }
                        val intent = Intent(ACTION).setPackage(AGENT_PACKAGE)
                        val bound = try {
                            app.bindService(intent, conn, Context.BIND_AUTO_CREATE)
                        } catch (e: SecurityException) {
                            cont.resumeWithException(IllegalStateException(REFUSED, e))
                            return@suspendCancellableCoroutine
                        }
                        if (!bound) cont.resumeWithException(IllegalStateException(NOT_AVAILABLE))
                        cont.invokeOnCancellation { runCatching { app.unbindService(conn) } }
                    }
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                throw IllegalStateException(NOT_AVAILABLE, e)
            }
            return ModelClient(app, conn, IModelService.Stub.asInterface(binder))
        }

        const val NOT_AVAILABLE = "Install Agent and download its model to summarise recordings"
        const val REFUSED = "Agent refused the connection: it and Recap need the same signing key"
    }
}
