package io.github.andrewhnn.foldsync.protocol

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Keys and envelope from docs/protocol.md ("Keys", "Envelope"). Pure JVM, no Android imports. */
object Crypto {
    const val VERSION: Byte = 0x01
    const val NONCE_LEN = 12
    const val TAG_LEN = 16
    const val HEADER_LEN = 1 + NONCE_LEN
    const val KEY_LEN = 32

    private val SALT = "foldsync-v1".toByteArray(Charsets.US_ASCII)
    private val INFO_FOLD_TO_MAC = "fold->mac".toByteArray(Charsets.US_ASCII)
    private val INFO_MAC_TO_FOLD = "mac->fold".toByteArray(Charsets.US_ASCII)
    private val random = SecureRandom()

    class Keys(val foldToMac: ByteArray, val macToFold: ByteArray)

    fun deriveKeys(pairKey: ByteArray): Keys {
        require(pairKey.size == KEY_LEN) { "pairKey must be 32 bytes" }
        return Keys(
            foldToMac = hkdfSha256(ikm = pairKey, salt = SALT, info = INFO_FOLD_TO_MAC, length = KEY_LEN),
            macToFold = hkdfSha256(ikm = pairKey, salt = SALT, info = INFO_MAC_TO_FOLD, length = KEY_LEN),
        )
    }

    /** RFC 5869 HKDF with HMAC-SHA256 (extract then expand). */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..255 * 32) { "bad HKDF length" }
        val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(prk, "HmacSHA256")) }
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val n = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n
            counter++
        }
        return out
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    /** version(1) || nonce(12) || AES-256-GCM(ciphertext || tag(16)), AAD = version byte. */
    fun seal(key: ByteArray, plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_LEN).also { random.nextBytes(it) }
        return sealWithNonce(key, nonce, plaintext)
    }

    /** Deterministic variant for test vectors only; never reuse a nonce in production. */
    internal fun sealWithNonce(key: ByteArray, nonce: ByteArray, plaintext: ByteArray): ByteArray {
        require(key.size == KEY_LEN && nonce.size == NONCE_LEN)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LEN * 8, nonce))
        cipher.updateAAD(byteArrayOf(VERSION))
        val ct = cipher.doFinal(plaintext)
        val out = ByteArray(HEADER_LEN + ct.size)
        out[0] = VERSION
        System.arraycopy(nonce, 0, out, 1, NONCE_LEN)
        System.arraycopy(ct, 0, out, HEADER_LEN, ct.size)
        return out
    }

    /** Returns the plaintext, or null if the version is unknown or authentication fails. */
    fun open(key: ByteArray, envelope: ByteArray): ByteArray? {
        if (envelope.size < HEADER_LEN + TAG_LEN || envelope[0] != VERSION) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_LEN * 8, envelope, 1, NONCE_LEN),
            )
            cipher.updateAAD(envelope, 0, 1)
            cipher.doFinal(envelope, HEADER_LEN, envelope.size - HEADER_LEN)
        } catch (e: AEADBadTagException) {
            null
        } catch (e: java.security.GeneralSecurityException) {
            null
        }
    }
}
