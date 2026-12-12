package io.github.andrewhnn.foldsync.transfer

import io.github.andrewhnn.foldsync.protocol.Crypto
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID

internal object TransferWire {
    const val CAPABILITY = "transferV1"
    const val FILE_CLIPBOARD_CAPABILITY = "fileClipboardV1"
    const val REQUEST = "transfer_request"
    const val OFFER = "transfer_offer"
    const val CANCEL = "transfer_cancel"
    const val CHUNK_SIZE = 256 * 1024
    const val IDLE_MS = 20_000
    const val TOTAL_MS = 600_000L
    private const val METADATA: Byte = 0x40
    private const val PULL: Byte = 0x41
    private const val CHUNK: Byte = 0x42
    private const val DIGEST: Byte = 0x43
    private const val ACK: Byte = 0x44

    enum class Purpose(val wire: String, val limit: Long) {
        CLIPBOARD("clipboard", 32L * 1024 * 1024),
        FILE("file", 512L * 1024 * 1024),
        FILE_CLIPBOARD("fileClipboard", 512L * 1024 * 1024);

        companion object {
            fun parse(value: String) = entries.firstOrNull { it.wire == value }
        }
    }

    data class Metadata(val purpose: Purpose, val name: String, val mime: String, val length: Long) {
        fun valid(): Boolean = length in 0..purpose.limit &&
            name.isNotBlank() && name != "." && name != ".." && name.toByteArray().size <= 200 &&
            name.none { it == '/' || it == '\\' || it.isISOControl() } &&
            mime.length <= 127 && '/' in mime && mime.all { it.code in 33..126 } &&
            (purpose != Purpose.CLIPBOARD || (length > 0 && mime in setOf("image/png", "image/jpeg")))

        fun encode(): ByteArray = JSONObject().put("purpose", purpose.wire).put("name", name)
            .put("mime", mime).put("length", length).toString().toByteArray()

        companion object {
            fun decode(payload: ByteArray): Metadata {
                val json = JSONObject(payload.toString(Charsets.UTF_8))
                val purpose = Purpose.parse(json.getString("purpose")) ?: throw IOException("bad purpose")
                val length = when (val number = json.get("length")) {
                    is Int -> number.toLong()
                    is Long -> number
                    else -> throw IOException("bad length")
                }
                return Metadata(purpose, json.getString("name"), json.getString("mime"), length)
            }
        }
    }

    data class Source(val file: File, val info: Metadata, val revision: Long?)

    data class Offer(val id: String, val requestId: String?, val purpose: Purpose, val port: Int, val addresses: List<String>) {
        companion object {
            fun parse(body: JSONObject): Offer? {
                val id = body.optString("id").takeIf(::isId) ?: return null
                val request = body.optString("request").takeIf { it.isNotEmpty() }
                if (request != null && !isId(request)) return null
                val purpose = Purpose.parse(body.optString("purpose")) ?: return null
                val port = body.optInt("port").takeIf { it in 1..65535 } ?: return null
                val addresses = body.optJSONArray("addrs") ?: return null
                if (addresses.length() !in 1..6) return null
                val ipv4 = (0 until addresses.length()).map { addresses.optString(it) }
                if (!ipv4.all(::isIPv4)) return null
                return Offer(id, request, purpose, port, ipv4)
            }
        }
    }

    fun isId(id: String): Boolean = id.length == 36 && runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

    private fun isIPv4(value: String): Boolean {
        val bytes = value.split('.')
        return bytes.size == 4 && bytes.all { part ->
            part.length in 1..3 && part.all { it in '0'..'9' } && part.toInt() in 0..255
        }
    }

    fun key(direction: ByteArray, id: String): ByteArray =
        Crypto.hkdfSha256(direction, "foldsync-transfer-v1:$id".toByteArray(), "transfer".toByteArray(), 32)

    internal class Session(private val offer: Offer, private val keys: Crypto.Keys) {
        @Volatile private var socket: Socket? = null
        @Volatile private var cancelled = false

        fun connect(): Boolean {
            for (address in offer.addresses) {
                val candidate = Socket()
                socket = candidate
                try {
                    if (cancelled) {
                        candidate.close()
                        return false
                    }
                    candidate.tcpNoDelay = true
                    candidate.soTimeout = IDLE_MS
                    candidate.connect(InetSocketAddress(address, offer.port), 2_000)
                    return true
                } catch (_: IOException) {
                    candidate.close()
                }
            }
            return false
        }

        fun exchange(source: Source?, staging: File?, publish: (File, Metadata) -> Boolean) {
            val connection = socket ?: throw IOException("not connected")
            val writer = ScreenProto.FrameWriter(BufferedOutputStream(connection.getOutputStream(), 64 * 1024),
                ScreenProto.CounterCipher(key(keys.foldToMac, offer.id)))
            val reader = ScreenProto.FrameReader(BufferedInputStream(connection.getInputStream(), 64 * 1024),
                ScreenProto.CounterCipher(key(keys.macToFold, offer.id)), CHUNK_SIZE + 17)
            writer.write(ScreenProto.HELLO, offer.id.toByteArray())
            val hash = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            if (source != null) {
                writer.write(METADATA, source.info.encode())
                source.file.inputStream().use { input ->
                    val buffer = ByteArray(CHUNK_SIZE)
                    while (bytes < source.info.length) {
                        expect(reader.read(), PULL)
                        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), source.info.length - bytes).toInt())
                        if (count <= 0) throw IOException("short source")
                        bytes += count
                        hash.update(buffer, 0, count)
                        writer.write(CHUNK, buffer.copyOf(count))
                    }
                    expect(reader.read(), PULL)
                    if (input.read() != -1) throw IOException("source grew")
                }
                writer.write(DIGEST, hash.digest())
                expect(reader.read(), ACK)
                return
            }
            val (type, payload) = reader.read()
            if (type != METADATA || payload.size > 1024) throw IOException("invalid metadata frame")
            val info = Metadata.decode(payload)
            if (info.purpose != offer.purpose || !info.valid()) throw IOException("invalid metadata")
            if (staging == null) throw IOException("missing staging file")
            staging.outputStream().use { out ->
                while (true) {
                    writer.write(PULL)
                    val (kind, data) = reader.read()
                    when (kind) {
                        CHUNK -> {
                            if (data.isEmpty() || data.size > CHUNK_SIZE || data.size > info.length - bytes)
                                throw IOException("invalid chunk size")
                            out.write(data)
                            hash.update(data)
                            bytes += data.size
                        }
                        DIGEST -> {
                            if (bytes != info.length || !MessageDigest.isEqual(data, hash.digest()))
                                throw IOException("content hash mismatch")
                            break
                        }
                        else -> throw IOException("unexpected frame")
                    }
                }
            }
            if (cancelled || !publish(staging, info)) throw IOException("publication rejected")
            writer.write(ACK)
        }

        fun close() {
            cancelled = true
            runCatching { socket?.close() }
        }

        private fun expect(frame: Pair<Byte, ByteArray>, expected: Byte) {
            if (frame.first != expected || frame.second.isNotEmpty()) throw IOException("unexpected frame")
        }
    }
}
