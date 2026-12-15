package io.github.andrewhnn.foldsync.assistant

import android.content.Context
import io.github.andrewhnn.foldsync.data.PairingStore
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import io.github.andrewhnn.foldsync.service.SyncService
import java.security.SecureRandom

/**
 * Actions on the paired Mac shared by the launcher shortcuts, the Mac display tile and automation apps
 * (MacActionActivity). Main thread.
 */
object MacActions {
    const val ACTION_USE_AS_DISPLAY = "io.github.andrewhnn.foldsync.action.USE_AS_MAC_DISPLAY"
    const val ACTION_MIRROR = "io.github.andrewhnn.foldsync.action.MIRROR_ON_MAC"
    const val ACTION_STOP_SCREEN = "io.github.andrewhnn.foldsync.action.STOP_SCREEN_SHARING"
    const val ACTION_SEND_CLIPBOARD = "io.github.andrewhnn.foldsync.action.SEND_CLIPBOARD_TO_MAC"
    const val ACTION_SEND_TEXT = "io.github.andrewhnn.foldsync.action.SEND_TEXT_TO_MAC"
    /** Automation apps must send the key shown in FoldSync's settings (MacActionActivity's exported alias). */
    const val EXTRA_KEY = "key"

    private const val PREFS = "automation"
    private const val KEY_SECRET = "key"

    /** screen_ask mode for an action, or null. */
    fun screenMode(action: String?): String? = when (action) {
        ACTION_USE_AS_DISPLAY -> ScreenProto.MODE_EXTEND
        ACTION_MIRROR -> ScreenProto.MODE_MIRROR
        ACTION_STOP_SCREEN -> ScreenProto.ASK_STOP
        else -> null
    }

    /** Asks the Mac to start or stop screen sharing. Null if done, else why not (to show the user). */
    fun askScreen(context: Context, mode: String): String? {
        val sync = SyncService.running
            ?: return if (PairingStore.get(context).isPaired) "FoldSync isn't running" else "FoldSync isn't paired with a Mac"
        return if (sync.askMacScreen(mode)) null else "${sync.macName ?: "The Mac"} isn't connected"
    }

    /** The key automation apps pass as [EXTRA_KEY]; made once per install. */
    fun automationKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_SECRET, null)?.let { return it }
        val bytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val key = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_SECRET, key).apply()
        return key
    }
}
