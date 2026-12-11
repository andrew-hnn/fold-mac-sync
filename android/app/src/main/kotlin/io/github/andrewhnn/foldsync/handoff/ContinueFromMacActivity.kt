package io.github.andrewhnn.foldsync.handoff

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import io.github.andrewhnn.foldsync.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ContinueFromMacActivity : ComponentActivity() {
    private var launch: Job? = null

    override fun onResume() {
        super.onResume()
        if (isFinishing || launch != null) return

        val offer = MacHandoffInbox.offer.value
        val fromNotification = intent.hasExtra(MacHandoffInbox.EXTRA_OFFER)
        val validEntry = if (fromNotification) {
            val token = MacHandoffMessages.uuid(intent.getStringExtra(MacHandoffInbox.EXTRA_OFFER))
            token != null && offer?.id == token
        } else {
            intent.action == Intent.ACTION_MAIN && intent.data == null && callingPackage == null
        }
        if (offer == null || !validEntry) {
            closeWithMessage(R.string.mac_handoff_empty)
            return
        }

        launch = lifecycleScope.launch {
            val target = MacHandoffInbox.request(offer)
            if (target != null && launchTarget(target)) {
                MacHandoffInbox.dismiss(this@ContinueFromMacActivity)
                finishAndRemoveTask()
            } else {
                closeWithMessage(R.string.mac_handoff_unavailable)
            }
        }
    }

    override fun onPause() {
        launch?.cancel()
        if (!isFinishing) finishAndRemoveTask()
        super.onPause()
    }

    private fun closeWithMessage(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finishAndRemoveTask()
    }

    private fun launchTarget(target: MacHandoffMessages.Target): Boolean {
        val app = target.pkg?.takeUnless { it == packageName }?.let(packageManager::getLaunchIntentForPackage)
        if (app != null && tryLaunch(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return true
        val url = target.url ?: return false
        val web = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return tryLaunch(web)
    }

    private fun tryLaunch(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
