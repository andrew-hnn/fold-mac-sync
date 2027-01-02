package io.github.andrewhnn.foldsync.airplay

import android.util.Log
import com.henry.kite.airplay.discovery.AirPlayReceiver
import com.henry.kite.airplay.plist.BinaryPlistReader
import com.henry.kite.airplay.plist.asDict
import com.henry.kite.airplay.plist.asDouble
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The receiver's current AirPlay volume, read from its unauthenticated `GET /info` (`initialVolume`, in dB:
 * -30 quietest .. 0 loudest, -144 muted), as a 0..1 fraction. Null if the receiver does not say.
 */
internal object ReceiverVolume {
    private const val TAG = "FoldSyncAirPlay"
    private const val MIN_DB = -30.0
    private const val TIMEOUT_MS = 3_000

    fun fraction(receiver: AirPlayReceiver): Double? = try {
        // A raw socket: the app's network security config forbids cleartext HttpURLConnection.
        val body = Socket().use { socket ->
            socket.connect(InetSocketAddress(receiver.address, receiver.port), TIMEOUT_MS)
            socket.soTimeout = TIMEOUT_MS
            socket.getOutputStream().write(
                "GET /info HTTP/1.0\r\nUser-Agent: AirPlay/690.7.1\r\n\r\n".toByteArray(Charsets.US_ASCII),
            )
            // Read by Content-Length: AirPlay receivers may keep the connection open after the reply.
            val input = java.io.DataInputStream(socket.getInputStream())
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) head.append(input.readUnsignedByte().toChar())
            val length = Regex("(?im)^content-length:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toInt()
                ?: error("no Content-Length")
            ByteArray(length).also { input.readFully(it) }
        }
        val db = BinaryPlistReader.read(body).asDict()?.get("initialVolume").asDouble()
        db?.let { fractionFor(it) }
    } catch (e: Exception) {
        Log.i(TAG, "Receiver volume unavailable: ${e.message}")
        null
    }

    /** 0 only for a muted receiver; the quietest audible level (-30 dB) stays just above it. */
    fun fractionFor(db: Double): Double = if (db < MIN_DB) 0.0 else ((db - MIN_DB) / -MIN_DB).coerceIn(0.01, 1.0)
}
