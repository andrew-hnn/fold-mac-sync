package io.github.andrewhnn.foldsync.assistant

import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint
import io.github.andrewhnn.foldsync.data.PairingStore
import io.github.andrewhnn.foldsync.protocol.Message
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import io.github.andrewhnn.foldsync.service.SyncService
import io.github.andrewhnn.foldsync.service.SyncState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What happened when FoldSync was asked to do something on the paired Mac. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class MacActionResult(
    /** True if the request reached the Mac (or, for text, will reach it as soon as the Mac reconnects). */
    val done: Boolean,
    /** A short sentence to tell the user, e.g. "Sent to MacBook Pro's clipboard." */
    val message: String,
)

/** The link between this phone and its paired Mac. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class MacConnection(
    /** True if the phone is paired with a Mac. */
    val paired: Boolean,
    /** True if the Mac is connected right now (over Bluetooth). */
    val connected: Boolean,
    /** The Mac's name, if paired. */
    val macName: String?,
    /** A short sentence describing the connection, to tell the user. */
    val summary: String,
)

/**
 * FoldSync's actions for assistants such as Gemini (Jetpack AppFunctions, Android 16+). The compiler generates
 * the concrete service, FoldSyncAppFunctionService, and the function schema; AndroidManifest.xml registers it.
 *
 * Everything runs in the app's process through the running SyncService: it is the Bluetooth link to the Mac.
 * Test with `adb shell cmd app_function list-app-functions --package io.github.andrewhnn.foldsync`.
 */
@RequiresApi(36)
@AppFunctionServiceEntryPoint(
    serviceName = "FoldSyncAppFunctionService",
    appFunctionXmlFileName = "foldsync_app_functions",
)
abstract class FoldSyncFunctions : AppFunctionService() {

    /**
     * Sends text from this phone to the clipboard of the user's paired Mac, ready to paste there. Use when the
     * user asks to send, copy or paste something to their Mac or computer (a link, an address, a note).
     *
     * @param text The exact text to put on the Mac's clipboard (up to 32 KB).
     * @return Whether it was sent, and a sentence to tell the user.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun sendTextToMac(text: String): MacActionResult = onMain {
        if (text.isEmpty()) throw AppFunctionInvalidArgumentException("The text is empty.")
        if (text.toByteArray(Charsets.UTF_8).size > Message.CLIP_MAX_BYTES) {
            throw AppFunctionInvalidArgumentException("The text is over 32 KB, too long for the clipboard.")
        }
        val sync = service() ?: return@onMain notRunning()
        val name = sync.macName ?: "the Mac"
        when {
            !sync.sendTextToMac(text) -> MacActionResult(false, "That text is too long to send.")
            sync.isMacSubscribed -> MacActionResult(true, "Sent to $name's clipboard.")
            else -> MacActionResult(true, "$name isn't connected right now. It'll get the text when it reconnects.")
        }
    }

    /**
     * Tells whether this phone is paired and connected with the user's Mac through FoldSync.
     *
     * @return The pairing and connection state, with a sentence to tell the user.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getMacConnection(): MacConnection = onMain {
        val store = PairingStore.get(this@FoldSyncFunctions)
        val name = store.macName?.takeIf { it.isNotBlank() }
        val sync = SyncService.running
        when {
            !store.isPaired -> MacConnection(false, false, null, "FoldSync isn't paired with a Mac.")
            sync == null -> MacConnection(true, false, name, "FoldSync isn't running. Open FoldSync to reconnect to ${name ?: "the Mac"}.")
            sync.isMacSubscribed -> MacConnection(true, true, name, "Connected to ${name ?: "the Mac"}.")
            else -> {
                val ble = SyncState.status.value.ble
                val why = if (ble == SyncState.Ble.BLUETOOTH_OFF) " Bluetooth is off." else ""
                MacConnection(true, false, name, "${name ?: "The Mac"} isn't connected.$why")
            }
        }
    }

    /**
     * Uses this phone as a second display for the user's Mac (extends the Mac's desktop onto the phone).
     * The Mac starts the session; it needs both devices on the same network.
     *
     * @return Whether the Mac was asked, and a sentence to tell the user.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun useAsMacDisplay(): MacActionResult = askScreen(ScreenProto.MODE_EXTEND, "Asked %s to use this phone as a display.")

    /**
     * Shows this phone's screen in a window on the user's Mac, where it can be used with the Mac's mouse and
     * keyboard (phone mirroring).
     *
     * @return Whether the Mac was asked, and a sentence to tell the user.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun mirrorOnMac(): MacActionResult = askScreen(ScreenProto.MODE_MIRROR, "Asked %s to show this phone's screen.")

    /**
     * Stops screen sharing with the user's Mac: stops using the phone as a display, or closes its mirrored screen.
     *
     * @return Whether the Mac was asked, and a sentence to tell the user.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun stopScreenSharingWithMac(): MacActionResult = askScreen(ScreenProto.ASK_STOP, "Asked %s to stop screen sharing.")

    private suspend fun askScreen(mode: String, done: String): MacActionResult = onMain {
        val sync = service() ?: return@onMain notRunning()
        val name = sync.macName ?: "the Mac"
        if (sync.askMacScreen(mode)) {
            MacActionResult(true, done.format(name))
        } else {
            MacActionResult(false, "${name.replaceFirstChar { it.uppercase() }} isn't connected right now.")
        }
    }

    private fun service(): SyncService? = SyncService.running

    private fun notRunning(): MacActionResult {
        val paired = PairingStore.get(this).isPaired
        return MacActionResult(
            false,
            if (paired) "FoldSync isn't running. Open FoldSync to reconnect to your Mac." else "FoldSync isn't paired with a Mac.",
        )
    }

    /** SyncService's state belongs to the main thread. */
    private suspend fun <T> onMain(block: suspend () -> T): T = withContext(Dispatchers.Main) { block() }
}
