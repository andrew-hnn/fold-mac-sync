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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shows what the Mac has open at the end of Android's taskbar, through Android's own Handoff, beside Bridge's
 * "Continue from Mac": a browser's page, or the Android app that goes with another Mac app. The Mac's offer says no
 * address; that is asked for after the tap. Owned by SyncService, on its main scope.
 */
internal class TaskbarHandoff(private val context: Context, private val shizuku: ShizukuClipboard, private val scope: CoroutineScope) {
    /** [app] is the package a tap opens; null for a browser's page. */
    private data class Page(val offer: MacHandoffMessages.Offer, val task: Int, val app: String?)

    private val user = Process.myUid() / 100_000 // UserHandle.PER_USER_RANGE
    private var page: Page? = null
    private var fetching: Int? = null

    private val callback = object : IContinuityCallback.Stub() {
        override fun onRequested(task: Int) {
            scope.launch {
                // The second tap of two.
                if (fetching == task) return@launch
                fetching = task
                val asked = page?.takeIf { it.task == task && MacHandoffInbox.offer.value?.id == it.offer.id }
                // For an app the Mac only has the service's front page, which isn't worth the wait.
                val url = asked?.takeIf { it.app == null }?.let { MacHandoffInbox.request(it.offer) }?.url
                // Never with an address: the phone would open both when the app was already running.
                val component = asked?.app?.let { startable(context, it) }
                val found = url != null || component != null
                // The launcher says nothing when a tap leads nowhere.
                if (found) MacHandoffInbox.dismiss(context)
                // "Continue from Mac" was used meanwhile, and opens it.
                else if (!MacHandoffInbox.fetching) Toast.makeText(context, R.string.mac_handoff_unavailable, Toast.LENGTH_LONG).show()
                shizuku.withService { s ->
                    runCatching { s?.continuityAnswer(task, url, component) }
                    scope.launch { fetching = null }
                }
            }
        }
    }

    fun start() {
        enabled.value = isEnabled(context)
        scope.launch {
            combine(enabled, MacHandoffInbox.offer) { on, offer -> offer?.takeIf { on } }
                .distinctUntilChanged { a, b -> a?.id == b?.id }
                .collectLatest { offer ->
                    if (offer == null) {
                        hide()
                        return@collectLatest
                    }
                    val isPage = offer.browser || isBrowser(offer.app)
                    val task = offer.id.hashCode() and Int.MAX_VALUE
                    // Again and again, because the link ends when Shizuku does, what was opened leaves the taskbar, and apps
                    // come and go. It is the same task to Android each time.
                    while (true) {
                        val app = if (isPage) null else withContext(Dispatchers.IO) { named(context, offer) ?: appFor(offer, launcherApps(context), context.packageName) }
                        val pkg = if (isPage) browser(context) else app
                        if (pkg == null) {
                            hide()
                        } else {
                            page = Page(offer, task, app)
                            shizuku.withService { s ->
                                runCatching { s?.continuityOffer(user, task, pkg, callback) }.onFailure { Log.w(TAG, "offer: ${it.javaClass.simpleName}") }
                            }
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

    private fun hide() {
        if (page == null) return
        page = null
        shizuku.withService { s -> runCatching { s?.continuityClear() } }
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

        /** The app the Mac names, if it is here. Quick, so that the icon follows the Mac without reading every app's label. */
        private fun named(context: Context, offer: MacHandoffMessages.Offer): String? =
            offer.pkg?.takeIf { it != context.packageName && context.packageManager.getLaunchIntentForPackage(it) != null }

        /**
         * The activity that opens [pkg], if anyone may start it: Android starts it from its system process, which wouldn't
         * survive a refusal.
         */
        private fun startable(context: Context, pkg: String): String? {
            val component = context.packageManager.getLaunchIntentForPackage(pkg)?.component ?: return null
            val activity = runCatching { context.packageManager.getActivityInfo(component, 0) }.getOrNull() ?: return null
            return component.flattenToString().takeIf { activity.exported && activity.permission == null }
        }

        /** Package and label of what the launcher lists. Slow, so not on the main thread. */
        private fun launcherApps(context: Context): List<Pair<String, String>> = context.packageManager
            .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(context.packageManager).toString() }

        /** The one of [apps] (package to label) for a Mac app that isn't a browser: the one the Mac names, else one of the same name, as older Macs name none. */
        fun appFor(offer: MacHandoffMessages.Offer, apps: List<Pair<String, String>>, own: String): String? {
            val others = apps.filter { it.first != own }
            return (others.firstOrNull { it.first == offer.pkg } ?: others.firstOrNull { it.second.equals(offer.app, ignoreCase = true) })?.first
        }

        /** The Mac's names for the browsers in MacHandoffSource. Other apps have no page to hand over, only an app to open. For a Mac whose Bridge doesn't say "browser" yet. */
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
