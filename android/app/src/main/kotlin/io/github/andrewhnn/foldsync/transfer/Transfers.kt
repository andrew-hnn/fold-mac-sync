package io.github.andrewhnn.foldsync.transfer

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import io.github.andrewhnn.foldsync.clip.ClipboardBridge
import io.github.andrewhnn.foldsync.protocol.Crypto
import io.github.andrewhnn.foldsync.protocol.Message
import io.github.andrewhnn.foldsync.service.SyncState
import io.github.andrewhnn.foldsync.transfer.TransferWire.Metadata
import io.github.andrewhnn.foldsync.transfer.TransferWire.Purpose
import io.github.andrewhnn.foldsync.transfer.TransferWire.Source
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** The BLE service owns negotiation on the main thread. A transfer streams on Dispatchers.IO. */
internal class Transfers(
    private val context: Context,
    private val scope: CoroutineScope,
    private val send: (String, JSONObject) -> Boolean,
) {
    data class SharedFile(val fd: ParcelFileDescriptor, val name: String, val mime: String)

    private class Staging(val files: List<SharedFile>) {
        @Volatile var cancelled = false
            private set

        fun cancel() {
            cancelled = true
            files.forEach { runCatching { it.fd.close() } }
        }
    }

    private data class Pending(val id: String, val source: Source, val retries: Int)
    private class Active(val id: String, val revision: Long?, val session: TransferWire.Session) {
        @Volatile var cancelled = false
            private set

        fun cancel() {
            cancelled = true
            session.close()
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val revision = AtomicLong()
    private val queue = ArrayDeque<Pair<Source, Int>>()
    private var retryScheduled = false
    private val stagingJobs = mutableSetOf<Staging>()
    private var pending: Pending? = null
    private var active: Active? = null
    private var epoch = 0
    @Volatile var supported = false
        private set
    @Volatile var fileClipboardSupported = false
        private set

    private fun report(event: String) = SyncState.update { it.copy(lastEvent = event) }

    fun setSupported(value: Boolean) {
        supported = value
        if (!value) {
            fileClipboardSupported = false
            cancelAll()
        }
    }

    fun setFileClipboardSupported(value: Boolean) {
        fileClipboardSupported = value
    }

    val currentRevision: Long get() = revision.get()

    /** Called on the Binder thread before the application processes the clipboard change. */
    fun clipboardChanged(): Long {
        val current = revision.incrementAndGet()
        main.post {
            val sending = active
            if (sending?.revision != null && sending.revision < current) sending.cancel()
        }
        return current
    }

    fun enqueue(files: List<SharedFile>, purpose: Purpose, clipRevision: Long? = null): Boolean {
        if (!supported || (purpose == Purpose.FILE_CLIPBOARD && !fileClipboardSupported) ||
            files.isEmpty() || stagingJobs.size >= 4) {
            files.forEach { runCatching { it.fd.close() } }
            return false
        }
        val generation = epoch
        val staging = Staging(files)
        stagingJobs.add(staging)
        val timeout = Runnable { staging.cancel() }
        main.postDelayed(timeout, TransferWire.TOTAL_MS)
        scope.launch(Dispatchers.IO) {
            try {
                for (file in files) {
                    if (staging.cancelled) break
                    val source = stage(file, purpose, clipRevision, staging) ?: continue
                    // The posting thread owns the staged file until the main thread accepts it.
                    main.post {
                        if (generation == epoch && supported && queue.size < 16 &&
                            (source.revision == null || source.revision == revision.get())) {
                            queue.addLast(source to 0)
                            next()
                        } else {
                            source.file.delete()
                        }
                    }
                }
            } finally {
                staging.cancel()
                main.post {
                    main.removeCallbacks(timeout)
                    stagingJobs.remove(staging)
                }
            }
        }
        return true
    }

    private fun stage(file: SharedFile, purpose: Purpose, clipRevision: Long?, staging: Staging): Source? {
        var temporary: File? = null
        return try {
            ParcelFileDescriptor.AutoCloseInputStream(file.fd).use { input ->
                val size = file.fd.statSize
                if (size > purpose.limit || (clipRevision != null && clipRevision != revision.get()))
                    throw IOException("file too large or clipboard changed")
                val output = File.createTempFile("transfer-out-", ".part", context.cacheDir)
                temporary = output
                val length = output.outputStream().use { out ->
                    val buffer = ByteArray(TransferWire.CHUNK_SIZE)
                    var length = 0L
                    while (true) {
                        if (staging.cancelled || (clipRevision != null && clipRevision != revision.get()))
                            throw IOException("cancelled")
                        val count = input.read(buffer)
                        if (count < 0) break
                        length += count
                        if (length > purpose.limit) throw IOException("transfer size limit")
                        out.write(buffer, 0, count)
                    }
                    length
                }
                val info = if (purpose == Purpose.CLIPBOARD && file.mime == "image/*") {
                    val mime = imageMime(output) ?: throw IOException("unsupported clipboard image")
                    val extension = if (mime == "image/png") "png" else "jpg"
                    Metadata(purpose, "Clipboard.$extension", mime, length)
                } else {
                    Metadata(purpose, file.name, file.mime, length)
                }
                if (!info.valid()) throw IOException("invalid file metadata")
                Source(output, info, clipRevision)
            }
        } catch (e: Exception) {
            temporary?.delete()
            Log.w("FoldSyncTransfer", "Could not stage transfer: ${e.javaClass.simpleName}")
            report("Could not prepare file for transfer")
            null
        }
    }

    private fun next() {
        if (!supported || active != null || pending != null || retryScheduled) return
        while (queue.isNotEmpty()) {
            val (source, retries) = queue.removeFirst()
            if (source.revision != null && source.revision != revision.get()) {
                source.file.delete()
                continue
            }
            val id = UUID.randomUUID().toString()
            pending = Pending(id, source, retries)
            val body = JSONObject().put("id", id).put("purpose", source.info.purpose.wire)
            if (!send(TransferWire.REQUEST, body)) {
                pending = null
                source.file.delete()
                continue
            }
            main.postDelayed({
                if (pending?.id == id) {
                    cancel(id)
                    report("Mac did not accept the transfer")
                }
            }, TransferWire.IDLE_MS.toLong())
            return
        }
    }

    fun onOffer(body: JSONObject, keys: Crypto.Keys, clipRevision: Long) {
        if (!supported) return
        val offer = TransferWire.Offer.parse(body) ?: return
        if (offer.purpose == Purpose.FILE_CLIPBOARD && !fileClipboardSupported) {
            send(TransferWire.CANCEL, JSONObject().put("id", offer.id))
            return
        }
        val requested = pending
        val source = requested?.source?.takeIf { offer.requestId == requested.id }
        if (active != null ||
            (offer.requestId != null && (source == null || source.info.purpose != offer.purpose)) ||
            (source?.revision != null && source.revision != revision.get())) {
            send(TransferWire.CANCEL, JSONObject().put("id", offer.id))
            if (source != null && offer.requestId != null) cancel(offer.requestId)
            return
        }
        if (source != null) pending = null
        val exchange = Active(offer.id, source?.revision, TransferWire.Session(offer, keys))
        active = exchange
        val timeout = Runnable { if (active === exchange) exchange.cancel() }
        main.postDelayed(timeout, TransferWire.TOTAL_MS)
        scope.launch(Dispatchers.IO) {
            val staging = if (source == null) runCatching {
                File.createTempFile("transfer-in-", ".part", context.cacheDir)
            }.getOrNull() else null
            var success = false
            try {
                if (source == null && staging == null) throw IOException("cannot stage incoming file")
                if (!exchange.session.connect()) throw IOException("connection failed")
                exchange.session.exchange(source, staging) { file, info ->
                    if (exchange.cancelled) false
                    else if (info.purpose == Purpose.FILE) publishDownload(file, info, exchange)
                    else if (info.purpose == Purpose.FILE_CLIPBOARD) {
                        val copied = prepareClipboardFile(file, info) ?: return@exchange false
                        val published = runBlocking(Dispatchers.Main) {
                            !exchange.cancelled && revision.get() == clipRevision &&
                                ClipboardBridge.applyFile(context, copied)
                        }
                        if (!published) copied.delete()
                        published
                    } else {
                        val image = prepareImage(file, info) ?: return@exchange false
                        val published = runBlocking(Dispatchers.Main) {
                            !exchange.cancelled && revision.get() == clipRevision &&
                                ClipboardBridge.applyImage(context, image)
                        }
                        if (!published) image.delete()
                        published
                    }
                }
                success = true
            } catch (e: Exception) {
                Log.i("FoldSyncTransfer", "Transfer stopped: ${e.javaClass.simpleName}")
            } finally {
                staging?.delete()
                source?.file?.delete()
                exchange.session.close()
                main.post {
                    main.removeCallbacks(timeout)
                    if (active === exchange) {
                        active = null
                        report(if (success) "Transfer complete" else "Transfer stopped or failed")
                        next()
                    }
                }
            }
        }
    }

    fun cancel(id: String, busy: Boolean = false) {
        if (active?.id == id) active?.cancel()
        val request = pending?.takeIf { it.id == id } ?: return
        pending = null
        if (busy && request.retries < 8) {
            queue.addFirst(request.source to request.retries + 1)
            retryScheduled = true
            val generation = epoch
            main.postDelayed({
                if (generation == epoch) {
                    retryScheduled = false
                    next()
                }
            }, 750)
        } else {
            request.source.file.delete()
            report("Mac declined the transfer")
            next()
        }
    }

    private fun cancelAll() {
        epoch++
        retryScheduled = false
        stagingJobs.forEach(Staging::cancel)
        stagingJobs.clear()
        active?.cancel()
        pending?.source?.file?.delete()
        pending = null
        queue.forEach { (source, _) -> source.file.delete() }
        queue.clear()
    }

    private fun publishDownload(file: File, info: Metadata, exchange: Active): Boolean {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, info.name)
            put(MediaStore.Downloads.MIME_TYPE, info.mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        var published = false
        try {
            resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(TransferWire.CHUNK_SIZE)
                    while (!exchange.cancelled) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            } ?: return false
            if (exchange.cancelled) return false
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            published = resolver.update(uri, values, null, null) == 1
            return published
        } finally {
            if (!published) resolver.delete(uri, null, null)
        }
    }

    private fun imageMime(file: File): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val mime = bounds.outMimeType
        if (mime != "image/png" && mime != "image/jpeg") return null
        if (bounds.outWidth !in 1..16384 || bounds.outHeight !in 1..16384 ||
            bounds.outWidth.toLong() * bounds.outHeight > 64L * 1024 * 1024) return null
        return mime
    }

    private fun prepareImage(file: File, info: Metadata): File? {
        if (imageMime(file) != info.mime) return null
        val directory = File(context.filesDir, "clipboard-images").apply { mkdirs() }
        directory.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }
            ?.forEach { it.delete() }
        val suffix = if (info.mime == "image/png") ".png" else ".jpg"
        val image = File(directory, UUID.randomUUID().toString() + suffix)
        if (!file.renameTo(image)) return null
        return image
    }

    private fun prepareClipboardFile(file: File, info: Metadata): File? {
        val directory = File(context.filesDir, "clipboard-files/${UUID.randomUUID()}")
        if (!directory.mkdirs()) return null
        val target = File(directory, info.name)
        if (!file.renameTo(target)) {
            directory.delete()
            return null
        }
        return target
    }
}

internal class ClipboardImageProvider : FileProvider()
