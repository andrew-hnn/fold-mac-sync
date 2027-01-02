package io.github.andrewhnn.foldsync.handoff

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class MacHandoffMessagesTest {
    @Test fun requestIdentifiesTheOfferAndTheTap() {
        val offerId = UUID.randomUUID()
        val requestId = UUID.randomUUID()
        val offer = MacHandoffMessages.offer(JSONObject()
            .put("offerId", offerId.toString().uppercase())
            .put("app", "Safari"))!!
        val request = MacHandoffMessages.open("fold", offer, requestId)
        assertEquals(offerId.toString(), request.body.getString("offerId"))
        assertEquals(requestId.toString(), request.body.getString("requestId"))
        assertNull(MacHandoffMessages.offer(JSONObject().put("app", "Safari")))
    }

    @Test fun offerKeepsItsIdentityWhenIconIsMissingOrTooLarge() {
        val body = JSONObject().put("offerId", UUID.randomUUID().toString()).put("app", "Safari")
        assertEquals("cG5n", MacHandoffMessages.offer(body.put("icon", "cG5n"))?.icon)
        val highResolutionIcon = "a".repeat(8192)
        assertEquals(highResolutionIcon, MacHandoffMessages.offer(body.put("icon", highResolutionIcon))?.icon)
        val tooLarge = "a".repeat((MacHandoffMessages.ICON_MAX_BYTES + 2) / 3 * 4 + 1)
        assertNull(MacHandoffMessages.offer(body.put("icon", tooLarge))?.icon)
        assertEquals("Safari", MacHandoffMessages.offer(body)?.app)
    }

    @Test fun offerSaysWhetherItIsABrowser() {
        val body = JSONObject().put("offerId", UUID.randomUUID().toString()).put("app", "Trình duyệt")
        assertEquals(false, MacHandoffMessages.offer(body)?.browser)
        assertEquals(true, MacHandoffMessages.offer(body.put("browser", true))?.browser)
    }

    @Test fun offerNamesTheAndroidApp() {
        val body = JSONObject().put("offerId", UUID.randomUUID().toString()).put("app", "Spotify")
        assertNull(MacHandoffMessages.offer(body)?.pkg)
        assertEquals("com.spotify.music", MacHandoffMessages.offer(body.put("pkg", "com.spotify.music"))?.pkg)
        assertNull(MacHandoffMessages.offer(body.put("pkg", "com.spotify/music"))?.pkg)
    }

    @Test fun targetAcceptsWebUrlsAndRejectsOtherSchemesAndCredentials() {
        val safe = "https://example.org/reading?next=2#resume"
        assertEquals(safe, MacHandoffMessages.target(JSONObject().put("url", safe))?.url)
        for (url in listOf("file:///tmp/private.txt", "intent://example.org", "https:///article",
            "https://user:password@example.org", "https://example.org/" + "a".repeat(4096))) {
            assertNull(MacHandoffMessages.target(JSONObject().put("url", url)))
        }
        assertEquals("com.spotify.music",
            MacHandoffMessages.target(JSONObject().put("pkg", "com.spotify.music"))?.pkg)
        assertNull(MacHandoffMessages.target(JSONObject().put("pkg", "com.spotify/music")))
        assertNull(MacHandoffMessages.target(JSONObject()))
    }
}
