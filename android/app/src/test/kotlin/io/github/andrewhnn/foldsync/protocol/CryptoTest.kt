package io.github.andrewhnn.foldsync.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CryptoTest {

    @Test
    fun hkdf_rfc5869_testCase1() {
        val okm = Crypto.hkdfSha256(
            ikm = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"),
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42,
        )
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            okm.toHex(),
        )
    }

    @Test
    fun hkdf_rfc5869_testCase1_prk() {
        val prk = Crypto.hmacSha256(hex("000102030405060708090a0b0c"), hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"))
        assertEquals("077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5", prk.toHex())
    }

    /** Cross-platform vector (computed independently in Python); the Mac tests should use the same. */
    @Test
    fun directionKeys_vector() {
        val keys = Crypto.deriveKeys(ByteArray(32) { it.toByte() })
        assertEquals("bdec9cf393e450b243ab9fc4079687c494a22b833e1353025f0379f8d2d096f6", keys.foldToMac.toHex())
        assertEquals("00db48f1735261ec2af1e05e3474a97a078efb881c69ec4783083bd27f209753", keys.macToFold.toHex())
    }

    @Test
    fun envelope_vector() {
        val keys = Crypto.deriveKeys(ByteArray(32) { it.toByte() })
        val pt = """{"id":"x","t":"ping","ts":0,"from":"y","body":{}}""".toByteArray()
        val env = Crypto.sealWithNonce(keys.foldToMac, ByteArray(12) { it.toByte() }, pt)
        assertEquals(
            "01000102030405060708090a0b53ee497dfcce5fa7b2a74542b57c09b442f0bacc77bb47d3e2b5253879e4a07f6b" +
                "2aac5941e6751376384014c18878afd681a097a95cc4a029b7480108c6675b6a",
            env.toHex(),
        )
        assertArrayEquals(pt, Crypto.open(keys.foldToMac, env))
    }

    @Test
    fun seal_open_roundTrip() {
        val keys = Crypto.deriveKeys(ByteArray(32) { (it * 7).toByte() })
        val pt = "héllo clipboard ✓".toByteArray(Charsets.UTF_8)
        val env = Crypto.seal(keys.foldToMac, pt)
        assertEquals(Crypto.VERSION, env[0])
        assertEquals(1 + 12 + pt.size + 16, env.size)
        assertArrayEquals(pt, Crypto.open(keys.foldToMac, env))
    }

    @Test
    fun open_rejectsWrongKeyTamperAndVersion() {
        val keys = Crypto.deriveKeys(ByteArray(32))
        val env = Crypto.seal(keys.foldToMac, "secret".toByteArray())
        assertNull(Crypto.open(keys.macToFold, env))
        assertNull(Crypto.open(keys.foldToMac, env.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }))
        assertNull(Crypto.open(keys.foldToMac, env.copyOf().also { it[0] = 2 }))
        assertNull(Crypto.open(keys.foldToMac, env.copyOf(20)))
    }

    @Test
    fun seal_usesFreshNonces() {
        val key = Crypto.deriveKeys(ByteArray(32)).foldToMac
        val a = Crypto.seal(key, "x".toByteArray())
        val b = Crypto.seal(key, "x".toByteArray())
        assertFalse(a.copyOfRange(1, 13).contentEquals(b.copyOfRange(1, 13)))
    }
}
