package io.github.andrewhnn.foldsync.handoff

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.util.Log
import android.widget.Toast
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.shizuku.IContinuityCallback
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Shows the page the Mac has open at the end of Android's taskbar, through Android's own Handoff, beside Bridge's
 * "Continue from Mac". The Mac's offer says no address; that is asked for after the tap. Owned by SyncService, on its main scope.
 */
internal class TaskbarHandoff(private val context: Context, private val shizuku: ShizukuClipboard, private val scope: CoroutineScope) {
    private data class Page(val offer: MacHandoffMessages.Offer, val task: Int)

    private val user = Process.myUid() / 100_000 // UserHandle.PER_USER_RANGE
    private var page: Page? = null
    private var fetching: Int? = null

    private val callback = object : IContinuityCallback.Stub() {
        override fun onRequested(task: Int) {
            scope.launch {
                // The second tap of two.
                if (fetching == task) return@launch
                fetching = task
                val asked = page?.takeIf { it.task == task }
                val url = asked?.let { MacHandoffInbox.request(it.offer) }?.url
                fetching = null
                // The launcher says nothing when a tap leads nowhere.
                if (url != null) MacHandoffInbox.dismiss(context)
                // "Continue from Mac" was used meanwhile, and opens it.
                else if (!MacHandoffInbox.fetching) Toast.makeText(context, R.string.mac_handoff_unavailable, Toast.LENGTH_LONG).show()
                shizuku.withService { s -> runCatching { s?.continuityAnswer(task, url) } }
            }
        }
    }

    fun start() {
        enabled.value = isEnabled(context)
        scope.launch {
            combine(enabled, MacHandoffInbox.offer) { on, offer -> offer?.takeIf { on && (it.browser || isBrowser(it.app)) } }
                .distinctUntilChanged { a, b -> a?.id == b?.id }
                .collectLatest { offer ->
                    if (offer == null) {
                        val was = page
                        page = null
                        if (was != null) shizuku.withService { s -> runCatching { s?.continuityClear() } }
                        return@collectLatest
                    }
                    val next = Page(offer, offer.id.hashCode() and Int.MAX_VALUE)
                    page = next
                    // Again and again, because the link ends when Shizuku does, and a page that was opened leaves the taskbar.
                    // It is the same page to Android each time.
                    while (true) {
                        val browser = browser(context)
                        if (browser != null) shizuku.withService { s ->
                            runCatching { s?.continuityOffer(user, next.task, browser, callback) }.onFailure { Log.w(TAG, "offer: ${it.javaClass.simpleName}") }
                        }
                        delay(AGAIN_MS)
                    }
                }
        }
        scope.launch {
            enabled.collectLatest { on ->
                if (on) shizuku.setHold(true, HOLD)
                while (!on && prefs(context).getBoolean(KEY_USED, false)) {
                    shizuku.withService { s ->
                        val result = runCatching { s?.continuityUndo(user) }.getOrNull()
                        if (result == "ok" && !isEnabled(context)) prefs(context).edit().remove(KEY_USED).apply()
                    }
                    delay(UNDO_AGAIN_MS)
                }
                // Not before, or the service ends in the middle of it.
                if (!on) shizuku.setHold(false, HOLD)
            }
        }
    }

    companion object {
        private const val TAG = "FoldSyncTaskbar"
        private const val AGAIN_MS = 30_000L
        private const val UNDO_AGAIN_MS = 5_000L
        private const val HOLD = "taskbar handoff"
        private const val KEY = "taskbar_handoff"
        /** Set while something may have to be undone on the phone. */
        private const val KEY_USED = "taskbar_handoff_used"
        private val enabled = MutableStateFlow(false)

        /** The launcher only shows a task of an app it has, so it goes by the browser that will open it. Null without a default one. */
        fun browser(context: Context): String? = context.packageManager
            .resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName?.takeIf { context.packageManager.getLaunchIntentForPackage(it) != null }

        /** The Mac's names for the browsers in MacHandoffSource. Other apps have no page to hand over. For a Mac whose Bridge doesn't say "browser" yet. */
        private val BROWSERS = setOf(
            "Safari", "Safari Technology Preview", "Google Chrome", "Google Chrome Beta", "Google Chrome Canary",
            "Firefox", "Firefox Nightly", "Firefox Developer Edition", "Microsoft Edge", "Brave Browser", "Arc", "Opera", "Vivaldi", "Zen", "Zen Browser",
        )

        fun isBrowser(app: String) = app in BROWSERS

        private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

        fun isEnabled(context: Context) = prefs(context).getBoolean(KEY, false)

        fun setEnabled(context: Context, on: Boolean) {
            prefs(context).edit().putBoolean(KEY, on).apply { if (on) putBoolean(KEY_USED, true) }.apply()
            enabled.value = on
        }
    }
}
