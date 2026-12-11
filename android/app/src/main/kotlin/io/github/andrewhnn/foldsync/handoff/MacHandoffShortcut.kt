package io.github.andrewhnn.foldsync.handoff

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.util.Base64
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.ui.MainActivity
import java.util.concurrent.Executors

/** Publishes the Home screen pin and keeps its artwork current. */
internal object MacHandoffShortcut {
    private const val ID = "continue_from_mac"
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

    fun decodeIcon(base64: String?): Bitmap? {
        if (base64 == null) return null
        val data = runCatching { Base64.decode(base64, Base64.DEFAULT) }.getOrNull() ?: return null
        if (data.size > MacHandoffMessages.ICON_MAX_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outMimeType != "image/png" || bounds.outWidth !in 1..128 || bounds.outHeight !in 1..128) return null
        return BitmapFactory.decodeByteArray(data, 0, data.size)
    }
}
