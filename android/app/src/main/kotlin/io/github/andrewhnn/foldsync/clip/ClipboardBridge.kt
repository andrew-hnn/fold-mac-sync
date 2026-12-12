package io.github.andrewhnn.foldsync.clip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File

/**
 * Writes clips received from the Mac and implements the loop guard from docs/protocol.md:
 * the last applied text is remembered and not sent back when a watcher sees it.
 */
object ClipboardBridge {
    @Volatile
    var lastReceivedText: String? = null
        private set

    private val main = Handler(Looper.getMainLooper())

    fun applyReceived(context: Context, text: String) {
        lastReceivedText = text
        val app = context.applicationContext
        main.post {
            app.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("From Mac", text))
        }
    }

    /** Main thread, after the transfer verified the image and checked for a newer copy. */
    fun applyImage(context: Context, file: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.clipboard", file)
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newUri(context.contentResolver, "From Mac", uri))
        lastReceivedText = null
    }.isSuccess

    /** Publishes a received file as a URI for apps that accept file clipboard items. */
    fun applyFile(context: Context, file: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.clipboard", file)
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newUri(context.contentResolver, file.name, uri))
        lastReceivedText = null
    }.isSuccess

    /** True if [text] is what we just applied from the Mac (so a watcher must not echo it). */
    fun isEcho(text: String): Boolean = text == lastReceivedText
}
