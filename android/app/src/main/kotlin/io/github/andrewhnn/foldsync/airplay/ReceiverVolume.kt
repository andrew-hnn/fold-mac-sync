package io.github.andrewhnn.foldsync.airplay

import android.util.Log
import com.henry.kite.airplay.discovery.AirPlayReceiver
import com.henry.kite.airplay.plist.BinaryPlistReader
import com.henry.kite.airplay.plist.asDict
import com.henry.kite.airplay.plist.asDouble
import java.net.HttpURLConnection
import java.net.URL

/**
 * The receiver's current AirPlay volume, read from its unauthenticated `GET /info` (`initialVolume`, in dB:
 * -30 quietest .. 0 loudest, -144 muted), as a 0..1 fraction. Null if the receiver does not say.
 */
internal object ReceiverVolume {
    private const val TAG = "FoldSyncAirPlay"
    private const val MIN_DB = -30.0
    private const val TIMEOUT_MS = 3_000

    fun fraction(receiver: AirPlayReceiver): Double? = try {
        val host = receiver.address.hostAddress?.let { if (':' in it) "[${it.substringBefore('%')}]" else it }
        val conn = URL("http://$host:${receiver.port}/info").openConnection() as HttpURLConnection
        conn.connectTimeout = TIMEOUT_MS
        conn.readTimeout = TIMEOUT_MS
        conn.setRequestProperty("User-Agent", "AirPlay/690.7.1")
        val body = try {
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
        val db = BinaryPlistReader.read(body).asDict()?.get("initialVolume").asDouble()
        db?.let { if (it <= MIN_DB) 0.0 else ((it - MIN_DB) / -MIN_DB).coerceIn(0.0, 1.0) }
    } catch (e: Exception) {
        Log.i(TAG, "Receiver volume unavailable: ${e.message}")
        null
    }
}
