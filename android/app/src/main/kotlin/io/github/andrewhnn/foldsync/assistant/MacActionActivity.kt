package io.github.andrewhnn.foldsync.assistant

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import io.github.andrewhnn.foldsync.clip.ClipSendActivity
import io.github.andrewhnn.foldsync.protocol.ClipSource
import io.github.andrewhnn.foldsync.service.SyncService
import java.security.MessageDigest

/**
 * Transparent, no UI: runs one MacActions action and finishes. Started directly (not exported) by the
 * launcher shortcuts (res/xml/shortcuts.xml), and through the exported alias `.assistant.AutomationAction` by
 * Tasker, Modes and Routines and the like, which must pass the automation key ([MacActions.EXTRA_KEY]).
 * Silent when it works; a short toast says why when it can't.
 */
class MacActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        run(intent)
        finish()
    }

    private fun run(intent: Intent) {
        if (intent.component?.className == ALIAS && !keyMatches(intent.getStringExtra(MacActions.EXTRA_KEY))) {
            Log.w(TAG, "automation intent without a valid key from ${referrer}")
            say("FoldSync: wrong or missing automation key")
            return
        }
        val action = intent.action
        MacActions.screenMode(action)?.let { mode ->
            MacActions.askScreen(this, mode)?.let { say(it) }
            return
        }
        when (action) {
            // Reading the clipboard needs window focus: ClipSendActivity waits for it.
            MacActions.ACTION_SEND_CLIPBOARD ->
                startActivity(Intent(this, ClipSendActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            MacActions.ACTION_SEND_TEXT -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (text.isNullOrEmpty()) say("FoldSync: no text to send") else SyncService.sendClip(this, text, ClipSource.ASSISTANT)
            }
            else -> Log.w(TAG, "unknown action $action")
        }
    }

    private fun keyMatches(given: String?): Boolean = given != null &&
        MessageDigest.isEqual(given.trim().toByteArray(), MacActions.automationKey(this).toByteArray())

    private fun say(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()

    companion object {
        private const val TAG = "FoldSyncAction"
        const val ALIAS = "io.github.andrewhnn.foldsync.assistant.AutomationAction"
    }
}
