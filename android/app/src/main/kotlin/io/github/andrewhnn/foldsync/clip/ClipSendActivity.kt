package io.github.andrewhnn.foldsync.clip

import android.app.Activity
import android.content.ClipboardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.protocol.ClipSource
import io.github.andrewhnn.foldsync.service.SyncService

/** Transparent, no UI: waits for window focus, reads the clipboard once, sends it, finishes. */
class ClipSendActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // If focus never arrives (e.g. shade still animating away), give up quietly.
        handler.postDelayed({
            if (!done) {
                done = true
                Toast.makeText(this, R.string.toast_clipboard_unreadable, Toast.LENGTH_SHORT).show()
                finish()
            }
        }, 3_000)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrEmpty()) {
            Toast.makeText(this, R.string.toast_clipboard_empty, Toast.LENGTH_SHORT).show()
        } else {
            SyncService.sendClip(this, text, ClipSource.TILE)
        }
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
