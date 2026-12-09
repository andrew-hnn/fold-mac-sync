package io.github.andrewhnn.foldsync.clip

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.protocol.ClipSource
import io.github.andrewhnn.foldsync.service.SyncService

/** Share target for text/plain ("Send to Mac"). No UI. */
class ShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.takeIf { it.action == Intent.ACTION_SEND }
            ?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        if (text.isNullOrEmpty()) {
            Toast.makeText(this, R.string.toast_nothing_to_share, Toast.LENGTH_SHORT).show()
        } else {
            SyncService.sendClip(this, text, ClipSource.SHARE)
        }
        finish()
    }
}
