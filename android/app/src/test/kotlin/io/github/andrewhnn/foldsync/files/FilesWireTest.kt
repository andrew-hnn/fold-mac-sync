package io.github.andrewhnn.foldsync.files

import io.github.andrewhnn.foldsync.protocol.Crypto
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread

class FilesWireTest {
    private val keys = Crypto.deriveKeys(ByteArray(32) { it.toByte() })

    private val file = FilesWire.Entry("a.txt", false, 10, 5)

    /** A Mac that gives these answers in turn and then hangs up. */
    private fun <T> withMac(vararg answers: Pair<Int, ByteArray>, asked: MutableList<JSONObject> = mutableListOf(), body: (FilesWire.Link) -> T): T {
        val id = UUID.randomUUID().toString()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val mac = thread {
                server.accept().use { socket ->
                    val reader = ScreenProto.FrameReader(socket.getInputStream(), ScreenProto.CounterCipher(FilesWire.key(keys.foldToMac, id)))
                    val writer = ScreenProto.FrameWriter(socket.getOutputStream(), ScreenProto.CounterCipher(FilesWire.key(keys.macToFold, id)))
                    val (type, hello) = reader.read()
                    check(type == ScreenProto.HELLO && String(hello) == id)
                    for ((kind, payload) in answers) {
                        asked += JSONObject(String(reader.read().second))
                        writer.write(kind.toByte(), payload)
                    }
                }
            }
            val offer = FilesWire.Offer(id, UUID.randomUUID().toString(), server.localPort, listOf("127.0.0.1"))
            return FilesWire.Link.open(offer, keys) { 2_000 }.use(body).also { mac.join(2_000) }
        }
    }

    @Test fun listsAndReads() {
        val asked = mutableListOf<JSONObject>()
        withMac(
            0x51 to """{"entries":[{"name":"Work","dir":true,"size":0,"modified":5},{"name":"a/b","dir":false,"size":1,"modified":5}],"more":true}""".toByteArray(),
            0x52 to byteArrayOf(1, 2, 3),
            asked = asked,
        ) { link ->
            val (entries, more, sent) = link.list("Documents", 400, 2_000)
            assertEquals("a name with a slash is no name", listOf(FilesWire.Entry("Work", true, 0, 5)), entries)
            assertTrue(more)
            assertEquals("the next page starts after all that was sent", 2, sent)
            assertArrayEquals(byteArrayOf(1, 2, 3), link.read("Documents/a.txt", file, 7, 2_000))
        }
        assertEquals(400, asked[0].getInt("at"))
        assertEquals("Documents/a.txt", asked[1].getString("path"))
        assertEquals(7, asked[1].getInt("at"))
        assertEquals(10, asked[1].getInt("size"))
        assertEquals(5, asked[1].getInt("modified"))
    }

    @Test fun aNoIsNotABrokenConnection() {
        withMac(
            0x51 to """{"error":"denied"}""".toByteArray(),
            0x51 to """{"error":"missing"}""".toByteArray(),
            0x51 to "nonsense".toByteArray(),
        ) { link ->
            assertTrue(assertThrows(FilesWire.Refused::class.java) { link.list("Desktop", 0, 2_000) }.denied)
            assertEquals(false, assertThrows(FilesWire.Refused::class.java) { link.read("gone", file, 0, 2_000) }.denied)
            assertEquals(IOException::class.java, assertThrows(IOException::class.java) { link.stat("x", 2_000) }.javaClass)
            assertThrows(IOException::class.java) { link.stat("x", 2_000) }
        }
    }

    @Test fun aReplacedFileIsAReadError() {
        withMac(0x51 to """{"error":"changed"}""".toByteArray()) { link ->
            assertEquals("changed", assertThrows(FilesWire.Refused::class.java) { link.read("a.txt", file, 0, 2_000) }.error)
        }
    }

    @Test fun offerNeedsAllItsParts() {
        val body = JSONObject("""{"id":"${UUID.randomUUID()}","request":"${UUID.randomUUID()}","port":5000,"addrs":["192.168.1.2"]}""")
        assertEquals(5000, FilesWire.Offer.parse(body)?.port)
        for (key in listOf("id", "request", "port", "addrs")) assertNull(key, FilesWire.Offer.parse(JSONObject(body.toString()).apply { remove(key) }))
        assertNull(FilesWire.Offer.parse(JSONObject(body.toString()).put("addrs", org.json.JSONArray(listOf("example.org")))))
    }
}
