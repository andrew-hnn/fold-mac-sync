package io.github.andrewhnn.foldsync.clip

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.widget.Toast
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.protocol.ClipSource
import io.github.andrewhnn.foldsync.service.SyncService
import io.github.andrewhnn.foldsync.transfer.TransferWire
import io.github.andrewhnn.foldsync.transfer.Transfers

/** Send text and files using the Android share sheet. */
open class ShareReceiverActivity : Activity() {
    protected open val copyImage = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val share = intent
        val files = share?.streams().orEmpty()
        val text = share?.takeIf { it.action == Intent.ACTION_SEND }
            ?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        when {
            files.isNotEmpty() -> sendFiles(files, share?.type)
            !copyImage && !text.isNullOrEmpty() -> SyncService.sendClip(this, text, ClipSource.SHARE)
            else -> Toast.makeText(this, R.string.toast_nothing_to_share, Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    private fun sendFiles(uris: List<Uri>, type: String?) {
        val transfers = SyncService.transfers
        if (transfers?.supported != true) {
            Toast.makeText(this, R.string.toast_transfer_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val purpose = if (copyImage) TransferWire.Purpose.CLIPBOARD else TransferWire.Purpose.FILE
        if (uris.size > 16 || (copyImage && uris.size != 1)) {
            Toast.makeText(this, R.string.toast_share_limit, Toast.LENGTH_SHORT).show()
            return
        }
        val files = uris.mapNotNull { uri ->
            if (uri.scheme != "content") return@mapNotNull null
            var descriptor: ParcelFileDescriptor? = null
            try {
                val mime = contentResolver.getType(uri) ?: type ?: "application/octet-stream"
                val displayName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                val name = displayName?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() }
                    ?: "Shared file"
                // The activity still holds the share's temporary URI grant here.
                descriptor = contentResolver.openFileDescriptor(uri, "r") ?: return@mapNotNull null
                Transfers.SharedFile(descriptor, name, if (copyImage) "image/*" else mime)
            } catch (_: Exception) {
                runCatching { descriptor?.close() }
                null
            }
        }
        if (files.size != uris.size) {
            files.forEach { runCatching { it.fd.close() } }
            Toast.makeText(this, R.string.toast_share_file_error, Toast.LENGTH_SHORT).show()
        } else if (!transfers.enqueue(files, purpose)) {
            Toast.makeText(this, R.string.toast_transfer_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.streams(): List<Uri> {
        val extras = when (action) {
            Intent.ACTION_SEND -> listOfNotNull(getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> return emptyList()
        }
        if (extras.isNotEmpty()) return extras
        val clips = clipData ?: return emptyList()
        return (0 until clips.itemCount).mapNotNull { clips.getItemAt(it).uri }
    }
}

class CopyImageToMacActivity : ShareReceiverActivity() {
    override val copyImage = true
}
