package io.github.andrewhnn.foldsync.protocol

import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import kotlin.math.sqrt

/**
 * Call audio over Wi-Fi (docs/protocol.md, "Call audio (v5)"). Pure JVM except org.json (tests use the real one).
 *
 * Stream frame on the TCP socket: `[u32 big-endian length][envelope]`, envelope as everywhere else
 * (AES-256-GCM, Fold -> Mac with kFoldToMac, Mac -> Fold with kMacToFold). Envelope plaintext:
 * `[u8 type][payload]`.
 */
object AudioFrames {
    /** PCM16 little-endian, 16 kHz, mono; normally 20 ms = 320 samples = 640 bytes. */
    const val TYPE_PCM: Int = 1
    /** End of stream; empty payload. */
    const val TYPE_END: Int = 2
    /** First frame from the Fold: UTF-8 call id of the `audio_offer` it answers. */
    const val TYPE_START: Int = 3

    const val SAMPLE_RATE = 16_000
    const val FRAME_MS = 20
    const val FRAME_SAMPLES = SAMPLE_RATE * FRAME_MS / 1000
    const val FRAME_BYTES = FRAME_SAMPLES * 2
    /** Envelopes longer than this are a protocol error (the connection is closed). */
    const val MAX_ENVELOPE = 16 * 1024

    class Frame(val type: Int, val payload: ByteArray)

    /** Length-prefixed, sealed frame ready for the socket. */
    fun encode(key: ByteArray, type: Int, payload: ByteArray = ByteArray(0)): ByteArray =
        encodeWith(type, payload) { Crypto.seal(key, it) }

    /** Deterministic variant for test vectors only. */
    internal fun encodeWithNonce(key: ByteArray, nonce: ByteArray, type: Int, payload: ByteArray): ByteArray =
        encodeWith(type, payload) { Crypto.sealWithNonce(key, nonce, it) }

    private inline fun encodeWith(type: Int, payload: ByteArray, seal: (ByteArray) -> ByteArray): ByteArray {
        val plain = ByteArray(1 + payload.size)
        plain[0] = type.toByte()
        System.arraycopy(payload, 0, plain, 1, payload.size)
        val env = seal(plain)
        plain.fill(0)
        val out = ByteArray(4 + env.size)
        out[0] = (env.size ushr 24).toByte()
        out[1] = (env.size ushr 16).toByte()
        out[2] = (env.size ushr 8).toByte()
        out[3] = env.size.toByte()
        System.arraycopy(env, 0, out, 4, env.size)
        return out
    }

    /** Opens one envelope; null if it fails authentication or is empty. */
    fun open(key: ByteArray, envelope: ByteArray): Frame? {
        val plain = Crypto.open(key, envelope) ?: return null
        if (plain.isEmpty()) return null
        return Frame(plain[0].toInt() and 0xFF, plain.copyOfRange(1, plain.size))
    }

    /**
     * Reads one length-prefixed envelope (not yet opened). Returns null on a clean EOF before the length.
     * Throws IOException on a bad length or a truncated frame.
     */
    fun readEnvelope(input: DataInputStream): ByteArray? {
        val len = try {
            input.readInt()
        } catch (e: EOFException) {
            return null
        }
        if (len <= 0 || len > MAX_ENVELOPE) throw IOException("bad frame length $len")
        val env = ByteArray(len)
        input.readFully(env)
        return env
    }

    /** PCM16 little-endian bytes from [samples] (first [count]). */
    fun pcmBytes(samples: ShortArray, count: Int = samples.size): ByteArray {
        val out = ByteArray(count * 2)
        for (i in 0 until count) {
            val v = samples[i].toInt()
            out[2 * i] = v.toByte()
            out[2 * i + 1] = (v shr 8).toByte()
        }
        return out
    }

    /** Samples from PCM16 little-endian bytes (an odd trailing byte is ignored). */
    fun pcmSamples(bytes: ByteArray): ShortArray =
        ShortArray(bytes.size / 2) { i -> ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort() }

    /** Root mean square of the first [count] samples; 0 for none. A level only, never content. */
    fun rms(samples: ShortArray, count: Int = samples.size): Int {
        if (count <= 0) return 0
        var sum = 0.0
        for (i in 0 until count) {
            val v = samples[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / count).toInt()
    }
}

/** `audio_offer` body (Mac -> Fold over BLE): where the Mac listens for the call it shows. */
data class AudioOffer(val addrs: List<String>, val port: Int, val call: String, val mic: Boolean) {
    companion object {
        const val T_AUDIO_OFFER = "audio_offer"
        const val MAX_ADDRS = 8

        /** Null if there is no usable IPv4 address, the port is out of range or the call id is empty. */
        fun parse(body: JSONObject): AudioOffer? {
            val port = body.optInt("port", -1)
            if (port !in 1..65535) return null
            val call = body.optString("call", "")
            if (call.isEmpty() || call.length > 64) return null
            val arr: JSONArray = body.optJSONArray("addrs") ?: return null
            val addrs = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val a = arr.optString(i, "")
                if (isIpv4(a) && a !in addrs) addrs += a
                if (addrs.size >= MAX_ADDRS) break
            }
            if (addrs.isEmpty()) return null
            return AudioOffer(addrs, port, call, body.optBoolean("mic", false))
        }

        /** Dotted-quad IPv4 literal (no host names: nothing is resolved). */
        fun isIpv4(s: String): Boolean {
            val parts = s.split('.')
            if (parts.size != 4) return false
            return parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } && p.toInt() <= 255 }
        }
    }
}

/**
 * Which capture source to use for the far end's voice. Starts on VOICE_DOWNLINK. Fed with the RMS level of
 * each 2 s window of the downlink and (if a monitor record could be opened) the uplink. Switches to VOICE_CALL
 * when the downlink stays silent while the uplink is not, or (no monitor) after [blindWindows] silent windows.
 * Once the downlink has carried sound it is trusted and the policy stops asking.
 */
class CaptureSourcePolicy(
    val windowMs: Long = 2_000,
    val silentRms: Int = 30,
    val voiceRms: Int = 200,
    val blindWindows: Int = 3,
) {
    enum class Decision { KEEP, TRUST_DOWNLINK, SWITCH_TO_CALL }

    private var silentCount = 0
    var settled = false
        private set

    /** One finished window. [upRms] null = no uplink monitor. */
    fun onWindow(downRms: Int, upRms: Int?): Decision {
        if (settled) return Decision.KEEP
        if (downRms >= silentRms) {
            settled = true
            return Decision.TRUST_DOWNLINK
        }
        if (upRms != null && upRms >= voiceRms) {
            settled = true
            return Decision.SWITCH_TO_CALL
        }
        silentCount++
        if (upRms == null && silentCount >= blindWindows) {
            settled = true
            return Decision.SWITCH_TO_CALL
        }
        return Decision.KEEP
    }
}
