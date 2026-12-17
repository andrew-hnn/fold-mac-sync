package io.github.andrewhnn.foldsync.protocol

import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Screen sharing stream (docs/protocol.md "Screen sharing"). Pure JVM: used by the app (extend
 * mode) and by the Shizuku UserService process (mirror mode).
 */
object ScreenProto {
    const val T_SCREEN_START = "screen_start"
    const val T_SCREEN_STOP = "screen_stop"
    /** Fold -> Mac: please start ("extend", "mirror") or stop ("stop") screen sharing; the Mac then sends screen_start. */
    const val T_SCREEN_ASK = "screen_ask"
    const val ASK_STOP = "stop"

    const val MODE_EXTEND = "extend"
    const val MODE_MIRROR = "mirror"
    /** One app on its own virtual display on the Fold, shown in a Mac window (screen_start "notif_key"/"pkg"). */
    const val MODE_APP = "app"
    /** Universal Control (v8): the Mac's keyboard and mouse drive display 0; no video. */
    const val MODE_CONTROL = "control"

    const val HELLO: Byte = 0x01
    const val SIZE: Byte = 0x02
    /** Fold -> Mac, extend sessions: `{"view": "extend"|"mirror"}`, which Mac screen to show. */
    const val VIEW: Byte = 0x03
    const val VIEW_EXTEND = "extend"
    const val VIEW_MIRROR = "mirror"
    const val DISPLAY_CONTROLS: Byte = 0x04
    const val VIDEO_CONFIG: Byte = 0x10
    const val VIDEO_FRAME: Byte = 0x11
    const val KEYFRAME_REQ: Byte = 0x12
    const val TOUCH_BAR_FRAME: Byte = 0x13
    const val TOUCH: Byte = 0x20
    const val SCROLL: Byte = 0x21
    const val KEY: Byte = 0x22
    const val TEXT: Byte = 0x23
    /** Mac -> Fold: an 8-byte HID boot keyboard report, when the HELLO offered `"kbd":"hid"`. */
    const val HID_REPORT: Byte = 0x24
    const val KBD_HID = "hid"
    const val DISPLAY_SHORTCUT: Byte = 0x25
    const val TOUCH_BAR_TOGGLE: Byte = 0x26
    const val TOUCH_BAR_INPUT: Byte = 0x27
    /** Mac -> Fold, control sessions: `[buttons u8: bit0 primary][x f32][y f32]`, the whole pointer state. */
    const val POINTER: Byte = 0x28
    /** Mac -> Fold, control sessions: the pointer went back to the Mac. */
    const val POINTER_LEAVE: Byte = 0x29
    /**
     * Fold -> Mac, control sessions whose Fold HELLO has `"exit":"fold"`: `[fraction f32]`. The pointer was pushed
     * past the Fold's edge that faces the Mac, this far along it (0..1); the Mac takes it back there.
     */
    const val POINTER_EXIT: Byte = 0x2A
    /**
     * Mac -> Fold, same sessions: `[buttons u8][dx f32][dy f32][side u8]`, a mouse move in Fold pixels (before
     * Android's acceleration) and where the Fold sits next to the Mac (0 left, 1 right, 2 above, 3 below).
     */
    const val POINTER_MOVE: Byte = 0x2B
    /** HELLO key: the Fold decides when the pointer goes back to the Mac (POINTER_MOVE / POINTER_EXIT). */
    const val EXIT_FOLD = "fold"
    const val BUTTON_PRIMARY = 1
    const val TOUCH_BAR_MAX_IMAGE = 512 * 1024
    const val SHORTCUT_UNDO: Byte = 0
    const val SHORTCUT_REDO: Byte = 1
    const val SHORTCUT_ESCAPE: Byte = 2
    const val SHORTCUT_PAINT: Byte = 3
    const val SHORTCUT_ERASE: Byte = 4
    const val SHORTCUT_BRUSH_SMALLER: Byte = 5
    const val SHORTCUT_BRUSH_LARGER: Byte = 6
    const val PING: Byte = 0x30
    /** Reply to a PING that carries a payload (the Mac measures the round trip in control sessions). */
    const val PONG: Byte = 0x31
    const val BYE: Byte = 0x3F

    const val TOUCH_DOWN = 0
    const val TOUCH_UP = 1
    const val TOUCH_MOVE = 2
    const val TOUCH_CANCEL = 3
    const val TOUCH_HOVER = 4
    const val TOUCH_PROXIMITY_EXIT = 5
    const val TOOL_PEN: Byte = 1
    const val TOOL_ERASER: Byte = 2

    const val MAX_FRAME = 16 * 1024 * 1024
    const val PING_INTERVAL_MS = 2_000L
    const val PEER_TIMEOUT_MS = 6_000L

    private val SALT_PREFIX = "foldsync-screen-v1".toByteArray(Charsets.US_ASCII)
    private val INFO = "screen".toByteArray(Charsets.US_ASCII)

    /** Session key for one direction from that direction's pairing key and the session salt. */
    fun sessionKey(directionKey: ByteArray, salt: ByteArray): ByteArray =
        Crypto.hkdfSha256(ikm = directionKey, salt = SALT_PREFIX + salt, info = INFO, length = Crypto.KEY_LEN)

    private val BLE_SALT = "foldsync-control-ble".toByteArray(Charsets.US_ASCII)
    private val BLE_INFO = "ble".toByteArray(Charsets.US_ASCII)

    /**
     * Key for a control session's frames over BLE (docs/protocol.md "Universal Control over Bluetooth"),
     * from that direction's session key. Separate from the TCP key so the two counters never share nonces.
     */
    fun bleKey(sessionKey: ByteArray): ByteArray =
        Crypto.hkdfSha256(ikm = sessionKey, salt = BLE_SALT, info = BLE_INFO, length = Crypto.KEY_LEN)

    fun decodeSalt(b64url: String): ByteArray? = try {
        Base64.getUrlDecoder().decode(b64url).takeIf { it.size == 16 }
    } catch (e: IllegalArgumentException) {
        null
    }

    /** AES-256-GCM with a counter nonce (4 zero bytes || u64 BE counter). One instance per direction. */
    class CounterCipher(key: ByteArray) {
        private val spec = SecretKeySpec(key, "AES")
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        private var counter = 0L

        @Synchronized
        fun seal(plain: ByteArray): ByteArray {
            cipher.init(Cipher.ENCRYPT_MODE, spec, GCMParameterSpec(128, nonce(counter++)))
            return cipher.doFinal(plain)
        }

        /** Null if authentication fails (wrong key, tampering, reordering). */
        @Synchronized
        fun open(sealed: ByteArray): ByteArray? = try {
            cipher.init(Cipher.DECRYPT_MODE, spec, GCMParameterSpec(128, nonce(counter++)))
            cipher.doFinal(sealed)
        } catch (e: AEADBadTagException) {
            null
        } catch (e: java.security.GeneralSecurityException) {
            null
        }

        private fun nonce(c: Long): ByteArray = ByteBuffer.allocate(12).putInt(0).putLong(c).array()
    }

    /** Writes `[len u32][sealed]` frames. Thread-safe; one writer per socket. */
    class FrameWriter(private val out: OutputStream, private val cipher: CounterCipher) {
        @Synchronized
        fun write(type: Byte, payload: ByteArray = ByteArray(0), offset: Int = 0, length: Int = payload.size) {
            val plain = ByteArray(1 + length)
            plain[0] = type
            System.arraycopy(payload, offset, plain, 1, length)
            val sealed = cipher.seal(plain)
            val header = ByteBuffer.allocate(4).putInt(sealed.size).array()
            out.write(header)
            out.write(sealed)
            out.flush()
        }
    }

    /** Reads frames; returns `type` and payload. Throws on EOF, oversize or a frame that fails to decrypt. */
    class FrameReader(input: java.io.InputStream, private val cipher: CounterCipher,
                      private val frameLimit: Int = MAX_FRAME) {
        private val data = DataInputStream(input)

        fun read(): Pair<Byte, ByteArray> {
            val len = try {
                data.readInt()
            } catch (e: EOFException) {
                throw EOFException("peer closed")
            }
            if (len < 17 || len > frameLimit) throw IOException("bad frame length $len")
            val sealed = ByteArray(len)
            data.readFully(sealed)
            val plain = cipher.open(sealed) ?: throw IOException("frame failed to decrypt")
            return plain[0] to plain.copyOfRange(1, plain.size)
        }
    }

    // ---- payload codecs ----

    fun view(view: String): ByteArray = JSONObject().put("view", view).toString().toByteArray(Charsets.UTF_8)

    /** "extend" or "mirror", or null for anything else. */
    fun parseView(p: ByteArray): String? = try {
        JSONObject(String(p, Charsets.UTF_8)).optString("view").takeIf { it == VIEW_EXTEND || it == VIEW_MIRROR }
    } catch (e: org.json.JSONException) {
        null
    }

    fun touch(action: Int, pointer: Int, x: Float, y: Float): ByteArray =
        ByteBuffer.allocate(10).put(action.toByte()).put(pointer.toByte()).putFloat(x).putFloat(y).array()

    fun penTouch(
        action: Int, x: Float, y: Float, tool: Byte, pressure: Float, tilt: Float, orientation: Float
    ): ByteArray = ByteBuffer.allocate(23)
        .put(action.toByte()).put(0.toByte()).putFloat(x).putFloat(y)
        .put(tool).putFloat(pressure).putFloat(tilt).putFloat(orientation).array()

    data class Touch(val action: Int, val pointer: Int, val x: Float, val y: Float)

    fun parseTouch(p: ByteArray): Touch? {
        if (p.size < 10) return null
        val b = ByteBuffer.wrap(p)
        return Touch(b.get().toInt() and 0xFF, b.get().toInt() and 0xFF, b.float, b.float)
    }

    fun scroll(x: Float, y: Float, dx: Float, dy: Float): ByteArray =
        ByteBuffer.allocate(16).putFloat(x).putFloat(y).putFloat(dx).putFloat(dy).array()

    data class Scroll(val x: Float, val y: Float, val dx: Float, val dy: Float)

    fun parseScroll(p: ByteArray): Scroll? {
        if (p.size < 16) return null
        val b = ByteBuffer.wrap(p)
        return Scroll(b.float, b.float, b.float, b.float)
    }

    fun pointer(buttons: Int, x: Float, y: Float): ByteArray =
        ByteBuffer.allocate(9).put(buttons.toByte()).putFloat(x).putFloat(y).array()

    data class Pointer(val buttons: Int, val x: Float, val y: Float)

    fun parsePointer(p: ByteArray): Pointer? {
        if (p.size < 9) return null
        val b = ByteBuffer.wrap(p)
        val ptr = Pointer(b.get().toInt() and 0xFF, b.float, b.float)
        return ptr.takeIf { it.x.isFinite() && it.y.isFinite() }
    }

    data class PointerMove(val buttons: Int, val dx: Float, val dy: Float, val side: Int)

    fun pointerMove(buttons: Int, dx: Float, dy: Float, side: Int): ByteArray =
        ByteBuffer.allocate(10).put(buttons.toByte()).putFloat(dx).putFloat(dy).put(side.toByte()).array()

    fun parsePointerMove(p: ByteArray): PointerMove? {
        if (p.size < 10) return null
        val b = ByteBuffer.wrap(p)
        val m = PointerMove(b.get().toInt() and 0xFF, b.float, b.float, b.get().toInt() and 0xFF)
        return m.takeIf { it.dx.isFinite() && it.dy.isFinite() && it.side in 0..3 }
    }

    fun pointerExit(fraction: Float): ByteArray = ByteBuffer.allocate(4).putFloat(fraction).array()

    data class Key(val action: Int, val keycode: Int, val meta: Int)

    fun parseKey(p: ByteArray): Key? {
        if (p.size < 9) return null
        val b = ByteBuffer.wrap(p)
        return Key(b.get().toInt() and 0xFF, b.int, b.int)
    }

    /** `[w u32][h u32][annex B SPS/PPS]` */
    fun videoConfig(w: Int, h: Int, csd: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + csd.size).putInt(w).putInt(h).put(csd).array()

    data class VideoConfig(val w: Int, val h: Int, val csd: ByteArray)

    fun parseVideoConfig(p: ByteArray): VideoConfig? {
        if (p.size < 8) return null
        val b = ByteBuffer.wrap(p)
        return VideoConfig(b.int, b.int, p.copyOfRange(8, p.size))
    }

    const val FRAME_HEADER = 9

    /** Header for VIDEO_FRAME: `[flags u8][pts u64]`, followed by the access unit. */
    fun frameHeader(into: ByteArray, key: Boolean, ptsUs: Long) {
        into[0] = if (key) 1 else 0
        ByteBuffer.wrap(into, 1, 8).putLong(ptsUs)
    }

    data class VideoFrame(val key: Boolean, val ptsUs: Long, val data: ByteArray, val offset: Int)

    fun parseVideoFrame(p: ByteArray): VideoFrame? {
        if (p.size < FRAME_HEADER) return null
        return VideoFrame((p[0].toInt() and 1) != 0, ByteBuffer.wrap(p, 1, 8).long, p, FRAME_HEADER)
    }
}
