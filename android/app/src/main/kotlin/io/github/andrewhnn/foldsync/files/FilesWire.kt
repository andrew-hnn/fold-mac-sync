package io.github.andrewhnn.foldsync.files

import io.github.andrewhnn.foldsync.protocol.Crypto
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import io.github.andrewhnn.foldsync.transfer.TransferWire
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** Reading the Mac's files. See docs/protocol.md, "The Mac's files". */
internal object FilesWire {
    const val STATE = "files_state"
    const val OPEN = "files_open"
    const val OFFER = "files_offer"
    const val CHUNK_SIZE = 256 * 1024
    private const val REQUEST: Byte = 0x50
    private const val REPLY: Byte = 0x51
    private const val DATA: Byte = 0x52
    private const val IDLE_NS = 5_000_000_000L
    private const val IDLE_ANSWER_MS = 3_000

    data class Entry(val name: String, val dir: Boolean, val size: Long, val modified: Long)

    /** The Mac's answer was no. The connection is fine. */
    class Refused(val error: String) : IOException(error) {
        val denied get() = error == "denied"
    }

    /** [sent] counts what the Mac sent, which is where the next page starts. */
    data class Page(val entries: List<Entry>, val more: Boolean, val sent: Int)

    data class Offer(val id: String, val request: String, val port: Int, val addresses: List<String>) {
        companion object {
            fun parse(body: JSONObject): Offer? {
                val id = body.optString("id").takeIf(TransferWire::isId) ?: return null
                val request = body.optString("request").takeIf(TransferWire::isId) ?: return null
                val port = body.optInt("port").takeIf { it in 1..65535 } ?: return null
                val addresses = body.optJSONArray("addrs") ?: return null
                if (addresses.length() !in 1..6) return null
                val ipv4 = (0 until addresses.length()).map { addresses.optString(it) }
                return if (ipv4.all(TransferWire::isIPv4)) Offer(id, request, port, ipv4) else null
            }
        }
    }

    fun key(direction: ByteArray, id: String): ByteArray =
        Crypto.hkdfSha256(direction, "foldsync-files-v1:$id".toByteArray(), "files".toByteArray(), 32)

    fun entries(reply: JSONObject): List<Entry> {
        val list = reply.optJSONArray("entries") ?: throw IOException("no entries")
        return (0 until list.length()).mapNotNull { i ->
            val e = list.optJSONObject(i) ?: return@mapNotNull null
            val name = e.optString("name")
            if (name.isEmpty() || '/' in name) null
            else Entry(name, e.optBoolean("dir"), e.optLong("size").coerceAtLeast(0), e.optLong("modified"))
        }
    }

    /** One connection to the Mac. One request at a time, guarded by the caller. */
    class Link private constructor(private val socket: Socket, offer: Offer, keys: Crypto.Keys) : Closeable {
        private val writer = ScreenProto.FrameWriter(socket.getOutputStream(), ScreenProto.CounterCipher(key(keys.foldToMac, offer.id)))
        private val reader = ScreenProto.FrameReader(BufferedInputStream(socket.getInputStream(), 64 * 1024),
            ScreenProto.CounterCipher(key(keys.macToFold, offer.id)), CHUNK_SIZE + 17)

        private var answered = System.nanoTime()

        init { writer.write(ScreenProto.HELLO, offer.id.toByteArray()) }

        fun list(path: String, from: Int, timeoutMs: Int): Page {
            val reply = json(JSONObject().put("op", "list").put("path", path).put("at", from), timeoutMs)
            val kept = entries(reply)
            return Page(kept, reply.optBoolean("more"), reply.getJSONArray("entries").length())
        }

        fun stat(path: String, timeoutMs: Int): Entry =
            entries(json(JSONObject().put("op", "stat").put("path", path), timeoutMs)).firstOrNull() ?: throw IOException("no entry")

        /** Up to [CHUNK_SIZE] bytes of [file] as it was at [stat], empty at the end of the file. */
        fun read(path: String, file: Entry, at: Long, timeoutMs: Int): ByteArray {
            val request = JSONObject().put("op", "read").put("path", path).put("at", at).put("count", CHUNK_SIZE)
                .put("size", file.size).put("modified", file.modified)
            val (type, payload) = ask(request, timeoutMs)
            return if (type == DATA) payload else throw refusal(type, payload)
        }

        private fun json(request: JSONObject, timeoutMs: Int): JSONObject {
            val (type, payload) = ask(request, timeoutMs)
            if (type != REPLY) throw IOException("unexpected frame")
            val reply = parse(payload)
            if (reply.has("error")) throw refusal(type, payload)
            return reply
        }

        private fun refusal(type: Byte, payload: ByteArray): IOException {
            if (type != REPLY) return IOException("unexpected frame")
            return Refused(parse(payload).optString("error"))
        }

        private fun parse(payload: ByteArray) = try {
            JSONObject(payload.toString(Charsets.UTF_8))
        } catch (e: JSONException) {
            throw IOException("bad reply", e)
        }

        private fun ask(request: JSONObject, timeoutMs: Int): Pair<Byte, ByteArray> {
            // A connection left alone may be dead. Leave time to try a new one.
            val idle = System.nanoTime() - answered > IDLE_NS
            socket.soTimeout = if (idle) minOf(timeoutMs, IDLE_ANSWER_MS) else timeoutMs
            writer.write(REQUEST, request.toString().toByteArray())
            return reader.read().also { answered = System.nanoTime() }
        }

        override fun close() { runCatching { socket.close() } }

        companion object {
            fun open(offer: Offer, keys: Crypto.Keys, left: () -> Int): Link {
                for (address in offer.addresses) {
                    val socket = Socket()
                    try {
                        socket.tcpNoDelay = true
                        socket.connect(InetSocketAddress(address, offer.port), minOf(left(), 2_000))
                        return Link(socket, offer, keys)
                    } catch (_: IOException) {
                        runCatching { socket.close() }
                    }
                }
                throw IOException("no connection")
            }
        }
    }
}
