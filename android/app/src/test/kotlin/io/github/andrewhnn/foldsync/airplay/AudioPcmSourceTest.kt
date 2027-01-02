package io.github.andrewhnn.foldsync.airplay

import com.henry.kite.capture.AudioPcmSource
import com.henry.kite.capture.PcmInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPcmSourceTest {
    /** Sound that never ends, as the phone's own output is. */
    private class Endless : PcmInput {
        @Volatile var closed = false
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int { Thread.sleep(1); return length }
        override fun close() { closed = true }
    }

    /** What happens when the receiver ends the session: the cast is only cancelled, nobody closes the source. */
    @Test(timeout = 10_000)
    fun endsWhenTheCastIsCancelled() = runBlocking {
        val input = Endless()
        val playing = CompletableDeferred<Unit>()
        val cast = launch(Dispatchers.IO) { AudioPcmSource({ input }, chunkBytes = 64).frames().collect { playing.complete(Unit) } }
        withTimeout(5_000) {
            playing.await()
            cast.cancelAndJoin()
        }
        assertTrue(input.closed)
    }
}
