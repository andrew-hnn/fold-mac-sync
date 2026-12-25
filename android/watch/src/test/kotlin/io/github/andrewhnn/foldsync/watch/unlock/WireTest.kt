package io.github.andrewhnn.foldsync.watch.unlock

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same vectors as WatchUnlockTests.swift, made with a third implementation. */
class WireTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val mac = hex("04159612ddb0085edce0abf66a2e0214b222de801b0464dddfeba9468d2e32bddc2f24874d0c6d6d282f3f1b3662c2521b6fbc33755f739ad38fc87280d0718302")
    private val watch = hex("04f52cef6b4bae821ec4acfb542fe2f3ae99c17149add57bdd9e0f9f7fdb5ce6f3cb13ab1d91bf4bf07a8461dd0f2f8fcf5213d1b8b0afb969db40ea17efa7f32a")
    private val macNonce = ByteArray(32) { 1 }
    private val watchNonce = ByteArray(32) { 2 }
    private val challenge = hex("304502206c98e7a39d9fa0be4eca1f17430371c30c204add72ebb790a45dba82f090e618022100c441dea33ed258714d951a603d3e1b640ce1544acfe124a3df5e67350270b1d0")
    private val attach = hex("304502207bbede6c1fb7612253cfdf2149591325c9c9dc9a81af36617728b12980d41e6f022100a566fc2c9eeb348d4851df2dd64347002bf7931b31bef43b96480c1303c4a665")
    private val unlock = hex("3045022100affd28ad04a17b108956c8b64313ef5885152a93ecc968ba5d427cdb6ea8778102207744bd1c946cbe72bdeb20286a50f8635ad105ca8204ea95d8d94a7a72686f79")

    @Test fun pairing() {
        assertArrayEquals(hex("49253a14146a8d77231d5778a6e6ad2bbfcec915e9bb5a6de4068c18efd117ea"), Wire.commitment(watch, mac, watchNonce))
        assertEquals("071056", Wire.code(watch, mac, macNonce, watchNonce))
    }

    @Test fun keys() {
        assertArrayEquals(mac, Wire.encodeKey(Wire.decodeKey(mac)))
    }

    @Test fun requests() {
        val asked = Wire.parse(byteArrayOf(0x10) + macNonce + challenge) as Wire.Request.Challenge
        assertTrue(Wire.verifyChallenge(asked, mac))
        assertFalse(Wire.verifyChallenge(asked, watch))
        val attached = Wire.parse(byteArrayOf(0x20) + macNonce + attach) as Wire.Request.Attach
        assertTrue(Wire.verifyAttach(attached, mac))
        // An attach request, which doesn't ask the wearer, can't pass as an unlock challenge.
        assertFalse(Wire.verifyChallenge(Wire.Request.Challenge(macNonce, attach), mac))
    }

    @Test fun statements() {
        assertTrue(Wire.verify(Wire.Statement.UNLOCK.bytes(macNonce, mac), unlock, watch))
        assertFalse(Wire.verify(Wire.Statement.LOCK.bytes(macNonce, mac), unlock, watch))
        assertFalse(Wire.verify(Wire.Statement.UNLOCK.bytes(watchNonce, mac), unlock, watch))
    }

    @Test fun malformed() {
        assertNull(Wire.parse(byteArrayOf()))
        assertNull(Wire.parse(byteArrayOf(0x01, 9) + mac))
        assertNull(Wire.parse(byteArrayOf(0x03, 1)))
        assertNull(Wire.parse(byteArrayOf(0x10) + macNonce))
    }
}
