package io.github.andrewhnn.foldsync.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HoverServiceCleanupTest {
    private val me = "io.github.andrewhnn.foldsync/io.github.andrewhnn.foldsync.screen.HoverHighlightService"
    private val other = "com.example.reader/com.example.reader.ReaderService"

    @Test fun nothingToRemove() {
        assertNull(HoverServiceCleanup.without(null))
        assertNull(HoverServiceCleanup.without("null"))
        assertNull(HoverServiceCleanup.without(""))
        assertNull(HoverServiceCleanup.without(other))
    }

    @Test fun removesOnlyFoldSync() {
        assertEquals(other, HoverServiceCleanup.without("$other:$me"))
        assertEquals(other, HoverServiceCleanup.without("$me:$other"))
        assertEquals(other, HoverServiceCleanup.without("io.github.andrewhnn.foldsync/.screen.HoverHighlightService:$other"))
    }

    @Test fun removingTheLastLeavesEmpty() {
        assertEquals("", HoverServiceCleanup.without(me))
    }
}
