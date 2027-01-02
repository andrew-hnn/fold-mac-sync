package io.github.andrewhnn.foldsync.watch

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import io.github.andrewhnn.foldsync.ui.Watch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * Asks Bridge on the watch how it is doing (android/watch, PhoneRequests.kt), over Google's Data Layer, which only
 * connects apps with the same id and signature. Asks only while the Watch tab is open. The phone can have the watch lock the Mac;
 * unlocking always takes a tap on the watch.
 */
object WatchLink {
    private const val TAG = "BridgeWatch"
    private const val STATE = "/bridge/state"
    private const val LOCK = "/bridge/lock"
    private const val ANSWER_MS = 6_000L
    private const val OLD_MS = 30_000L

    private val _state = MutableStateFlow(Watch())
    val state: StateFlow<Watch> = _state
    private var misses = 0
    private var heard = 0L

    /** What was said long ago is not shown as if it were now. */
    suspend fun refresh(context: Context) {
        if (SystemClock.elapsedRealtime() - heard > OLD_MS) lookAgain()
        ask(context, STATE)
    }

    /** False if the watch could not pass it on. */
    suspend fun lockMac(context: Context): Boolean = ask(context, LOCK)?.optBoolean("locked") == true

    fun startOver() { _state.value = Watch() }

    private fun lookAgain() { if (_state.value.link == Watch.Link.READY || _state.value.link == Watch.Link.LOOKING) _state.value = Watch() }

    private suspend fun ask(context: Context, path: String): JSONObject? {
        val app = context.applicationContext
        var node: Node? = null
        var said: JSONObject? = null
        try {
            withTimeout(ANSWER_MS) {
                val nodes = Wearable.getNodeClient(app).connectedNodes.await()
                node = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
                val to = node ?: return@withTimeout
                val answer = Wearable.getMessageClient(app).sendRequest(to.id, path, ByteArray(0)).await()
                misses = 0
                heard = SystemClock.elapsedRealtime()
                said = JSONObject(String(answer)).also { _state.value = parse(to.displayName, it) }
            }
            if (node == null) _state.value = Watch(Watch.Link.NO_WATCH)
        } catch (e: Exception) {
            if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            Log.i(TAG, "$path: no answer (${e.javaClass.simpleName})")
            val to = node
            // One lost answer says little: the watch may have been asleep.
            if (to == null) _state.value = Watch(Watch.Link.NO_WATCH)
            else if (++misses > 1 || _state.value.link != Watch.Link.READY) _state.value = Watch(Watch.Link.NO_BRIDGE, to.displayName)
        }
        return said
    }

    internal fun parse(name: String, o: JSONObject): Watch =
        Watch(
            Watch.Link.READY, name, o.optInt("battery", -1).takeIf { it in 0..100 }, o.optBoolean("charging"),
            running = o.optBoolean("running"), paired = o.optBoolean("paired"), asking = o.optBoolean("asking"), canLock = o.optBoolean("canLock"),
        )
}
