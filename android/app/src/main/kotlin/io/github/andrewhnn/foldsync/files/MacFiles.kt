package io.github.andrewhnn.foldsync.files

import android.content.Context
import android.provider.DocumentsContract
import android.util.Log
import io.github.andrewhnn.foldsync.BuildConfig
import io.github.andrewhnn.foldsync.data.PairingStore
import io.github.andrewhnn.foldsync.notif.NotifBridge
import io.github.andrewhnn.foldsync.protocol.Crypto
import io.github.andrewhnn.foldsync.protocol.Message
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantLock

/** The phone's end of the Mac's files: whether the Mac shares them, and the one connection to it. Logs no names. */
internal object MacFiles {
    const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.macfiles"
    /**
     * For everything a question takes. Android's Files app gives a provider 20 s, and then ends its process, which
     * is all of Bridge.
     */
    private const val PATIENCE_MS = 12_000L
    private const val TAG = "FoldSyncFiles"
    /** The id of the Mac that shares its files. */
    private const val KEY = "files_from_mac"

    private class Pending(val request: String, val offer: CompletableFuture<Pair<FilesWire.Offer, Crypto.Keys>>)

    private val lock = ReentrantLock()
    @Volatile private var link: FilesWire.Link? = null
    @Volatile private var pending: Pending? = null

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** The paired Mac's id when it shares its files. */
    fun source(context: Context): String? {
        val id = PairingStore.get(context).load()?.macDeviceId ?: return null
        return id.takeIf { prefs(context).getString(KEY, null) == it }
    }

    /** The Mac's name when it shares its files. Kept while it is away, so that the Files app doesn't lose its place. */
    fun mac(context: Context): String? =
        if (source(context) == null) null else PairingStore.get(context).macName?.ifBlank { null } ?: "Mac"

    fun onState(context: Context, mac: String, on: Boolean) {
        val was = prefs(context).getString(KEY, null)
        val now = if (on) mac else null
        if (was == now) return
        prefs(context).edit().putString(KEY, now).apply()
        // Another Mac, or none: the connection is to the one before.
        drop()
        context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(AUTHORITY), null)
    }

    fun onOffer(body: JSONObject, keys: Crypto.Keys) {
        val offer = FilesWire.Offer.parse(body) ?: return
        pending?.takeIf { it.request == offer.request }?.offer?.complete(offer to keys)
    }

    /** Asks the Mac, over the open connection or a new one. Blocks, so never on the main thread. */
    fun <T> ask(question: (FilesWire.Link, left: () -> Int) -> T): T {
        val end = System.nanoTime() + PATIENCE_MS * 1_000_000
        val left = {
            val ms = (end - System.nanoTime()) / 1_000_000
            if (ms <= 0) throw IOException("out of time")
            ms.toInt().coerceAtLeast(1)
        }
        if (!lock.tryLock(left().toLong(), TimeUnit.MILLISECONDS)) throw IOException("busy")
        try {
            val open = link
            if (open != null) {
                try {
                    return question(open, left)
                } catch (e: FilesWire.Refused) {
                    throw e
                } catch (_: IOException) {
                    // The Mac lets go of a connection that isn't used. The next try says if there is more to it.
                    drop()
                }
            }
            val fresh = connect(left).also { link = it }
            try {
                return question(fresh, left)
            } catch (e: FilesWire.Refused) {
                throw e
            } catch (e: IOException) {
                drop()
                throw e
            }
        } finally {
            lock.unlock()
        }
    }

    private fun connect(left: () -> Int): FilesWire.Link {
        val sink = NotifBridge.sink ?: throw IOException("sync is off")
        val asked = Pending(UUID.randomUUID().toString(), CompletableFuture())
        pending = asked
        try {
            if (!sink.sendToMac(Message.new(FilesWire.OPEN, sink.deviceId, JSONObject().put("id", asked.request)))) throw IOException("not connected")
            val (offer, keys) = try {
                asked.offer.get(left().toLong(), TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                throw IOException("no offer")
            }
            return FilesWire.Link.open(offer, keys, left).also { Log.i(TAG, "connected") }
        } finally {
            pending = null
        }
    }

    private fun drop() {
        link?.close()
        link = null
    }
}
