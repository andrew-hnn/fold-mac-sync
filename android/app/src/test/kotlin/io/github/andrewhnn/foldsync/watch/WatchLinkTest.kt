package io.github.andrewhnn.foldsync.watch

import io.github.andrewhnn.foldsync.ui.Watch
import org.junit.Assert.assertEquals
import org.json.JSONObject
import org.junit.Test

class WatchLinkTest {
    @Test fun `reads the watch's answer`() = assertEquals(
        Watch(Watch.Link.READY, "Watch8", 76, true, running = true, paired = true, asking = false, canLock = true),
        WatchLink.parse("Watch8", JSONObject("""{"battery":76,"charging":true,"running":true,"paired":true,"asking":false,"canLock":true}""")),
    )

    @Test fun `an unknown battery is no battery`() =
        assertEquals(null, WatchLink.parse("Watch8", JSONObject("""{"battery":-2147483648,"new":1}""")).battery)
}
