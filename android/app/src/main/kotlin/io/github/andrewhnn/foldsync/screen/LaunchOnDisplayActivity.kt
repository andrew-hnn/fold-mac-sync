package io.github.andrewhnn.foldsync.screen

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log

/**
 * App mode: opens a notification's target on the session's own Fold display.
 *
 * The shell UserService starts this (transparent) activity on that display with `am start --display`;
 * once it is visible it sends the notification's PendingIntent there. Sending it from shell directly is
 * refused on Android 14+ (measured, Zalo: "Background activity launch blocked", BAL_BLOCK): the PendingIntent's
 * creator does not opt in, and shell has no visible window. A visible activity of ours does.
 *
 * Exported only because shell cannot start non-exported activities; it does nothing unless the intent
 * carries the running session's one-time token.
 */
class LaunchOnDisplayActivity : Activity() {

    companion object {
        private const val TAG = "FoldSyncAppLaunch"
        const val EXTRA_TOKEN = "token"
    }

    private var sent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
    }

    override fun onResume() {
        super.onResume()
        if (sent) return
        sent = true
        // After the first frame, so the window counts as visible for the background-launch check.
        window.decorView.postDelayed({ launch() }, 150)
    }

    private fun launch() {
        val target = ScreenSessions.takeLaunch(intent.getStringExtra(EXTRA_TOKEN))
        if (target == null) {
            Log.w(TAG, "no pending launch for this token")
            finish(); return
        }
        val displayId = display?.displayId ?: 0
        val opts = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        if (Build.VERSION.SDK_INT >= 34) {
            opts.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        }
        val ok = target.intent?.let { pi ->
            runCatching {
                pi.send(this, 0, Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), null, null, null, opts.toBundle())
            }.onFailure { Log.w(TAG, "notification intent failed", it) }.isSuccess
        } ?: false
        if (ok) {
            Log.i(TAG, "sent the notification's intent to display $displayId")
        } else {
            val main = target.pkg?.let { packageManager.getLaunchIntentForPackage(it) }
            if (main != null) {
                runCatching { startActivity(main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), opts.toBundle()) }
                    .onSuccess { Log.i(TAG, "opened ${target.pkg} on display $displayId") }
                    .onFailure { Log.w(TAG, "launcher activity of ${target.pkg} failed", it) }
            } else {
                Log.w(TAG, "nothing to open for ${target.pkg}")
            }
        }
        finish()
        if (Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }
}
