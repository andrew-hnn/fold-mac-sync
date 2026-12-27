package io.github.andrewhnn.foldsync.watch.unlock

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec

/** Messages and proofs, matching FoldSyncCore/WatchUnlock.swift (docs/watch-unlock.md). No Android classes. */
object Wire {
    const val VERSION: Byte = 1
    const val SERVICE = "6b0f0101-5f2e-4d4c-9a51-46d0c0a51a00"
    const val REQUEST = "6b0f0102-5f2e-4d4c-9a51-46d0c0a51a00"
    const val REPLY = "6b0f0103-5f2e-4d4c-9a51-46d0c0a51a00"
    const val NONCE = 32
    const val PUBLIC_KEY = 65

    enum class Refusal(val code: Byte) {
        NOT_PAIRED(1), WATCH_LOCKED(2), BAD_SIGNATURE(3), NO_SCREEN_LOCK(4), PAIRING_CLOSED(5), FAILED(6), DECLINED(7)
    }

    sealed interface Request {
        class PairHello(val macKey: ByteArray) : Request
        class PairNonce(val nonce: ByteArray) : Request
        class Challenge(val nonce: ByteArray, val signature: ByteArray) : Request
        class Attach(val nonce: ByteArray, val signature: ByteArray) : Request
    }

    fun parse(data: ByteArray): Request? = when {
        data.isEmpty() -> null
        data[0] == 0x01.toByte() && data.size == 2 + PUBLIC_KEY && data[1] == VERSION -> Request.PairHello(data.copyOfRange(2, data.size))
        data[0] == 0x03.toByte() && data.size == 1 + NONCE -> Request.PairNonce(data.copyOfRange(1, data.size))
        data[0] == 0x10.toByte() && data.size > 1 + NONCE ->
            Request.Challenge(data.copyOfRange(1, 1 + NONCE), data.copyOfRange(1 + NONCE, data.size))
        data[0] == 0x20.toByte() && data.size > 1 + NONCE ->
            Request.Attach(data.copyOfRange(1, 1 + NONCE), data.copyOfRange(1 + NONCE, data.size))
        else -> null
    }

    fun pairCommit(watchKey: ByteArray, commitment: ByteArray) = byteArrayOf(0x02) + watchKey + commitment
    fun pairReveal(nonce: ByteArray) = byteArrayOf(0x04) + nonce
    fun pairConfirmed() = byteArrayOf(0x05)
    fun refused(why: Refusal) = byteArrayOf(0x1F, why.code)

    /** What a watch signature says. Each has its own prefix, so one can't stand in for another. */
    enum class Statement(val prefix: String, val type: Byte) {
        UNLOCK("foldsync-unlock-proof-v1", 0x11),
        ATTACHED("foldsync-unlock-attached-v1", 0x21),
        LOCK("foldsync-unlock-lock-v1", 0x22);

        fun bytes(nonce: ByteArray, macKey: ByteArray) = prefix.toByteArray() + nonce + macKey
        fun reply(signature: ByteArray) = byteArrayOf(type) + signature
    }

    fun verifyChallenge(r: Request.Challenge, macKey: ByteArray) = verify("foldsync-unlock-challenge-v1".toByteArray() + r.nonce, r.signature, macKey)
    fun verifyAttach(r: Request.Attach, macKey: ByteArray) = verify("foldsync-unlock-attach-v1".toByteArray() + r.nonce, r.signature, macKey)

    fun verify(message: ByteArray, signature: ByteArray, key: ByteArray): Boolean = runCatching {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(decodeKey(key))
            update(message)
            verify(signature)
        }
    }.getOrDefault(false)

    fun commitment(watchKey: ByteArray, macKey: ByteArray, watchNonce: ByteArray) =
        sha256("foldsync-unlock-commit-v1".toByteArray() + watchKey + macKey + watchNonce)

    /** The six digits both screens show. */
    fun code(watchKey: ByteArray, macKey: ByteArray, macNonce: ByteArray, watchNonce: ByteArray): String {
        val hash = sha256("foldsync-unlock-code-v1".toByteArray() + watchKey + macKey + macNonce + watchNonce)
        return BigInteger(1, hash.copyOf(4)).mod(BigInteger.valueOf(1_000_000)).toString().padStart(6, '0')
    }

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    /** Uncompressed P-256 point (X9.63). */
    fun encodeKey(key: PublicKey): ByteArray {
        val point = (key as ECPublicKey).w
        return byteArrayOf(4) + fixed(point.affineX) + fixed(point.affineY)
    }

    fun decodeKey(data: ByteArray): PublicKey {
        require(data.size == PUBLIC_KEY && data[0] == 4.toByte())
        val x = BigInteger(1, data.copyOfRange(1, 33))
        val y = BigInteger(1, data.copyOfRange(33, 65))
        val p256 = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), p256))
    }

    private fun fixed(n: BigInteger): ByteArray {
        val raw = n.toByteArray()
        return if (raw.size >= 32) raw.copyOfRange(raw.size - 32, raw.size) else ByteArray(32 - raw.size) + raw
    }
}
