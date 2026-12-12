package io.github.andrewhnn.foldsync.transfer

import io.github.andrewhnn.foldsync.protocol.Crypto
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import io.github.andrewhnn.foldsync.protocol.toHex
import io.github.andrewhnn.foldsync.transfer.TransferWire.Metadata
import io.github.andrewhnn.foldsync.transfer.TransferWire.Purpose
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class TransferWireTest {
    private val keys = Crypto.deriveKeys(ByteArray(32) { it.toByte() })
    private val id = "12345678-1234-4321-8000-123456789abc"
    private val payload = ByteArray(TransferWire.CHUNK_SIZE + 17) { it.toByte() }
    private val info = Metadata(Purpose.FILE, "résumé.pdf", "application/pdf", payload.size.toLong())

    @Test fun derivesSameKeyAsSwift() {
        assertEquals("6003fe1eebff4ece1958c55fd804e4c9db78ec09145d5d8d9f72b6f6bc46ffbd",
            TransferWire.key(keys.foldToMac, id).toHex())
    }

    @Test fun sendsChunksAndRequiresPublicationAck() = loopback({ reader, writer ->
        assertEquals(info, Metadata.decode(reader.read().second))
        for (part in payload.asList().chunked(TransferWire.CHUNK_SIZE)) {
            writer.write(0x41)
            val (type, bytes) = reader.read()
            assertEquals(0x42.toByte(), type)
            assertArrayEquals(part.toByteArray(), bytes)
        }
        writer.write(0x41)
        val (type, digest) = reader.read()
        assertEquals(0x43.toByte(), type)
        assertArrayEquals(sha(payload), digest)
        writer.write(0x44)
    }) { session, file ->
        file.writeBytes(payload)
        session.exchange(TransferWire.Source(file, info, null), null) { _, _ ->
            fail("sender should not publish")
            false
        }
    }

    @Test fun receivesAndAcknowledgesAfterPublication() = loopback({ reader, writer ->
        writer.write(0x40, info.encode())
        assertEquals(0x41.toByte(), reader.read().first)
        writer.write(0x42, payload.copyOfRange(0, TransferWire.CHUNK_SIZE))
        assertEquals(0x41.toByte(), reader.read().first)
        writer.write(0x42, payload.copyOfRange(TransferWire.CHUNK_SIZE, payload.size))
        assertEquals(0x41.toByte(), reader.read().first)
        writer.write(0x43, sha(payload))
        assertEquals(0x44.toByte(), reader.read().first)
    }) { session, file ->
        var published = false
        session.exchange(null, file) { staging, actual ->
            assertEquals(info, actual)
            assertArrayEquals(payload, staging.readBytes())
            published = true
            true
        }
        assertTrue(published)
    }

    @Test fun rejectsOversizedMetadataBeforeRequestingBytes() = loopback({ _, writer ->
        writer.write(0x40, info.copy(length = Purpose.FILE.limit + 1).encode())
    }) { session, file ->
        assertThrows(IOException::class.java) {
            session.exchange(null, file) { _, _ -> fail("oversized transfer was published"); false }
        }
        assertEquals(0L, file.length())
    }

    @Test fun fileClipboardMetadataUsesFileBounds() {
        assertTrue(Metadata(Purpose.FILE_CLIPBOARD, "note.txt", "text/plain", 12).valid())
        assertFalse(Metadata(Purpose.FILE_CLIPBOARD, "../note.txt", "text/plain", 12).valid())
        assertFalse(Metadata(Purpose.FILE_CLIPBOARD, "note.txt", "text/plain", Purpose.FILE.limit + 1).valid())
    }

    @Test fun rejectsDisconnectBeforeDigest() = loopback({ reader, writer ->
        writer.write(0x40, info.copy(length = 2).encode())
        assertEquals(0x41.toByte(), reader.read().first)
        writer.write(0x42, byteArrayOf(1))
    }) { session, file ->
        assertThrows(IOException::class.java) {
            session.exchange(null, file) { _, _ -> fail("interrupted transfer was published"); false }
        }
    }

    @Test fun rejectsIncorrectDigest() = loopback({ reader, writer ->
        writer.write(0x40, info.copy(length = 1).encode())
        assertEquals(0x41.toByte(), reader.read().first)
        writer.write(0x42, byteArrayOf(1))
        assertEquals(0x41.toByte(), reader.read().first)
        writer.write(0x43, sha(byteArrayOf(2)))
    }) { session, file ->
        assertThrows(IOException::class.java) {
            session.exchange(null, file) { _, _ -> fail("corrupt transfer was published"); false }
        }
    }

    private fun loopback(
        mac: (ScreenProto.FrameReader, ScreenProto.FrameWriter) -> Unit,
        fold: (TransferWire.Session, File) -> Unit,
    ) {
        val executor = Executors.newSingleThreadExecutor()
        val file = File.createTempFile("fold-transfer-test-", ".part")
        try {
            ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
                val macSide = executor.submit {
                    server.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val reader = ScreenProto.FrameReader(socket.getInputStream(),
                            ScreenProto.CounterCipher(TransferWire.key(keys.foldToMac, id)))
                        val writer = ScreenProto.FrameWriter(socket.getOutputStream(),
                            ScreenProto.CounterCipher(TransferWire.key(keys.macToFold, id)))
                        val hello = reader.read()
                        assertEquals(ScreenProto.HELLO, hello.first)
                        assertArrayEquals(id.toByteArray(), hello.second)
                        mac(reader, writer)
                    }
                }
                val offer = TransferWire.Offer(id, null, Purpose.FILE, server.localPort, listOf("127.0.0.1"))
                val session = TransferWire.Session(offer, keys)
                try {
                    assertTrue(session.connect())
                    fold(session, file)
                    macSide.get(3, TimeUnit.SECONDS)
                } finally {
                    session.close()
                }
            }
        } finally {
            file.delete()
            executor.shutdownNow()
        }
    }

    private fun sha(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}
