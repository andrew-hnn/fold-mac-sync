package io.github.andrewhnn.agent.recall

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Makes the user's own screenshots searchable. The text is read on the phone. */
object Screenshots {
    const val PERMISSION = Manifest.permission.READ_MEDIA_IMAGES
    fun allowed(ctx: Context) = ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    private class Picture(val uri: String, val time: Long, val name: String)
    private val lock = Mutex()

    /** Reads the pictures that are new, the newest first, and forgets those that were deleted. Does nothing while it runs already. */
    suspend fun scan(ctx: Context, onRead: () -> Unit = {}) {
        if (!allowed(ctx) || !lock.tryLock()) return
        try {
            withContext(Dispatchers.IO) {
                val memory = Memory.of(ctx)
                val there = list(ctx) ?: return@withContext
                val known = memory.pictures()
                (known - there.map { it.uri }.toSet()).takeIf { it.isNotEmpty() }?.let(memory::forgetPictures)
                val new = there.filter { it.uri !in known }
                if (new.isEmpty()) return@withContext
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).use { reader ->
                    for (p in new) {
                        currentCoroutineContext().ensureActive()
                        if (ctx.getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) return@withContext
                        val text = try {
                            val image = InputImage.fromFilePath(ctx, Uri.parse(p.uri))
                            suspendCancellableCoroutine<Text> { c -> reader.process(image).addOnSuccessListener { c.resume(it) }.addOnFailureListener { c.resumeWithException(it) } }
                        } catch (e: java.io.IOException) { Log.w("AgentRecall", "A screenshot can't be opened"); continue }
                        catch (e: com.google.mlkit.common.MlKitException) { Log.w("AgentRecall", "A screenshot can't be read, code ${e.errorCode}"); continue }
                        memory.keep(Moment.of(p.uri, Moment.app(p.name), p.time, text.textBlocks.flatMap { b -> b.lines.map { it.text } }))
                        onRead()
                    }
                }
            }
        } finally { lock.unlock() }
    }

    /** Null when Android doesn't answer, which doesn't mean that all were deleted. */
    private fun list(ctx: Context): List<Picture>? {
        val columns = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.DISPLAY_NAME)
        return ctx.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, "${MediaStore.Images.Media.RELATIVE_PATH} LIKE '%Screenshots/%'", null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
            buildList {
                while (c.moveToNext()) add(Picture(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0)).toString(), c.getLong(1) * 1000, c.getString(2).orEmpty()))
            }
        }
    }

    /** A small picture for the list, or null when it is gone. */
    suspend fun small(ctx: Context, uri: String): Bitmap? = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.loadThumbnail(Uri.parse(uri), Size(320, 320), null) }.getOrNull() }
}
