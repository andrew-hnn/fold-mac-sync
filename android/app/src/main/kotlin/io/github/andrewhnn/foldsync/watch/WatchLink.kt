package io.github.andrewhnn.foldsync.watch

import android.content.Context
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

    private val _state = MutableStateFlow(Watch())
    val state: StateFlow<Watch> = _state
    private var misses = 0

    suspend fun refresh(context: Context) = ask(context, STATE)

    suspend fun lockMac(context: Context) = ask(context, LOCK)

    fun lookAgain() { _state.value = Watch() }

    private suspend fun ask(context: Context, path: String) {
        val app = context.applicationContext
        var node: Node? = null
        try {
            withTimeout(ANSWER_MS) {
                val nodes = Wearable.getNodeClient(app).connectedNodes.await()
                node = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
                val to = node ?: return@withTimeout
                val answer = Wearable.getMessageClient(app).sendRequest(to.id, path, ByteArray(0)).await()
                misses = 0
                _state.value = parse(to.displayName, String(answer))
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
    }

    internal fun parse(name: String, answer: String): Watch {
        val o = JSONObject(answer)
        return Watch(
            Watch.Link.READY, name, o.optInt("battery", -1).takeIf { it in 0..100 }, o.optBoolean("charging"),
            running = o.optBoolean("running"), paired = o.optBoolean("paired"), asking = o.optBoolean("asking"), canLock = o.optBoolean("canLock"),
        )
    }
}
