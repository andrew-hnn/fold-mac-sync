package io.github.andrewhnn.foldsync.handoff

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import androidx.core.graphics.drawable.toBitmap
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.ui.MainActivity
import java.util.concurrent.Executors

/** Publishes the Home screen pin and keeps its artwork current. */
internal object MacHandoffShortcut {
    private const val ID = "continue_from_mac"
    private const val ICON_SIZE = 192
    private val updates = Executors.newSingleThreadExecutor()

    fun pin(context: Context, bitmap: Bitmap?): Boolean {
        val manager = context.getSystemService(ShortcutManager::class.java)
        return runCatching { manager.requestPinShortcut(shortcut(context, bitmap), null) }.getOrDefault(false)
    }

    fun update(context: Context, bitmap: Bitmap?) {
        updates.execute {
            val manager = context.getSystemService(ShortcutManager::class.java)
            runCatching {
                if (manager.pinnedShortcuts.any { it.id == ID }) {
                    manager.updateShortcuts(listOf(shortcut(context, bitmap)))
                }
            }
        }
    }

    private fun shortcut(context: Context, bitmap: Bitmap?): ShortcutInfo {
        val icon = bitmap?.let(Icon::createWithBitmap) ?: Icon.createWithResource(context, R.drawable.ic_continue_from_mac)
        val intent = Intent(context, ContinueFromMacActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return ShortcutInfo.Builder(context, ID)
            .setActivity(ComponentName(context, MainActivity::class.java))
            .setShortLabel(context.getString(R.string.mac_handoff_title))
            .setIntent(intent)
            .setIcon(icon)
            .build()
    }

    /** The icon of the Android app that [offer] opens, a browser for a page. Null when that isn't known. */
    fun icon(context: Context, offer: MacHandoffMessages.Offer): Bitmap? {
        val browser = offer.browser || TaskbarHandoff.isBrowser(offer.app)
        if (!browser && offer.pkg == null) return null
        val packages = context.packageManager
        val app = offer.pkg?.takeIf { !browser && packages.getLaunchIntentForPackage(it) != null } ?: TaskbarHandoff.browser(context)
        return app?.let { runCatching { packages.getApplicationIcon(it).toBitmap(ICON_SIZE, ICON_SIZE) }.getOrNull() }
    }
}
