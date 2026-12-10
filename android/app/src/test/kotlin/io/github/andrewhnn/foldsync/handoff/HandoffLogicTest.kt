package io.github.andrewhnn.foldsync.handoff

import io.github.andrewhnn.foldsync.handoff.HandoffLogic.Current
import io.github.andrewhnn.foldsync.handoff.HandoffLogic.Observation
import io.github.andrewhnn.foldsync.handoff.HandoffLogic.Top
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoffLogicTest {
    private val home = setOf("com.sec.android.app.launcher")
    private val own = "io.github.andrewhnn.foldsync"

    private fun task(pkg: String, data: String? = null) = Observation.Task(Top(pkg, "$pkg.Main", data))

    @Test
    fun appOpenAndHomeAndLock() {
        val reddit = HandoffLogic.next(null, task("com.reddit.frontpage", "https://www.reddit.com/r/x/comments/1"), home, own)
        assertEquals(Current("com.reddit.frontpage", "https://www.reddit.com/r/x/comments/1"), reddit)
        assertNull(HandoffLogic.next(reddit, task("com.sec.android.app.launcher"), home, own))
        assertNull(HandoffLogic.next(reddit, Observation.Locked, home, own))
        assertNull(HandoffLogic.next(reddit, task(own), home, own))
        assertNull(HandoffLogic.next(reddit, Observation.Unknown, home, own, unknownStreak = 2))
    }

    @Test
    fun oneFailedReadKeepsTheAppTwoHideIt() {
        val canary = Current("com.chrome.canary", null)
        // A single empty top-task read (seen once right after a deep read) must not flicker the Mac's icon.
        assertEquals(canary, HandoffLogic.next(canary, Observation.Unknown, home, own, unknownStreak = 1))
        assertNull(HandoffLogic.next(canary, Observation.Unknown, home, own, unknownStreak = 2))
        assertNull(HandoffLogic.next(canary, Observation.Unknown, home, own, unknownStreak = 5))
        // Nothing was open: still nothing.
        assertNull(HandoffLogic.next(null, Observation.Unknown, home, own, unknownStreak = 1))
        // Certain reasons stay instant, whatever the streak.
        assertNull(HandoffLogic.next(canary, Observation.Locked, home, own, unknownStreak = 0))
        assertNull(HandoffLogic.next(canary, task("com.sec.android.app.launcher"), home, own, unknownStreak = 0))
    }

    @Test
    fun transientWindowsKeepTheApp() {
        val maps = Current("com.google.android.apps.maps", "geo:0,0?q=Hoan+Kiem+Lake,Hanoi")
        assertEquals(maps, HandoffLogic.next(maps, task("android"), home, own))
        assertEquals(maps, HandoffLogic.next(maps, task("com.android.systemui"), home, own))
    }

    @Test
    fun sameAppWithoutDataKeepsTheFirstLink() {
        val maps = Current("com.google.android.apps.maps", "geo:0,0?q=Hanoi")
        assertEquals(maps, HandoffLogic.next(maps, task("com.google.android.apps.maps"), home, own))
        assertEquals(
            Current("com.google.android.youtube", null),
            HandoffLogic.next(maps, task("com.google.android.youtube"), home, own),
        )
    }

    @Test
    fun onlyMacUsefulLinksAreShared() {
        assertEquals("https://a.b/c", HandoffLogic.shareableLink("https://a.b/c"))
        assertEquals("geo:0,0?q=x", HandoffLogic.shareableLink("geo:0,0?q=x"))
        assertEquals("mailto:a@b.c", HandoffLogic.shareableLink("mailto:a@b.c"))
        assertNull(HandoffLogic.shareableLink("content://media/external/file/1"))
        assertNull(HandoffLogic.shareableLink("foldreview://repo/x"))
        assertNull(HandoffLogic.shareableLink("package:com.x"))
        assertNull(HandoffLogic.shareableLink(null))
        assertNull(HandoffLogic.shareableLink("https://" + "a".repeat(3000)))
    }

    @Test
    fun senderSendsChangesAndHeartbeats() {
        val s = HandoffLogic.Sender()
        val a = Current("a", null)
        assertTrue(s.shouldSend(null, 0)) // first state always goes out, even "nothing open"
        assertFalse(s.shouldSend(null, 60_000)) // nothing open: no heartbeat
        assertTrue(s.shouldSend(a, 61_000))
        assertFalse(s.shouldSend(a, 70_000))
        assertTrue(s.shouldSend(a, 91_000)) // 30 s heartbeat
        assertTrue(s.shouldSend(null, 92_000))
        s.reset()
        assertTrue(s.shouldSend(null, 93_000))
    }

    @Test
    fun handoffBodies() {
        val none = HandoffLogic.handoffBody(null, null, null)
        assertTrue(none.isNull("pkg"))
        val b = HandoffLogic.handoffBody(Current("com.x", "https://x.com/1"), "X", "0123456789abcdef")
        assertEquals("com.x", b.getString("pkg"))
        assertEquals("X", b.getString("app"))
        assertEquals("https://x.com/1", b.getString("link"))
        assertEquals("0123456789abcdef", b.getString("iconHash"))
        assertFalse(b.has("icon"))
        val noIcon = HandoffLogic.handoffBody(Current("com.x", null), null, null)
        assertEquals("com.x", noIcon.getString("app"))
        assertFalse(noIcon.has("link"))
        assertFalse(noIcon.has("iconHash"))
    }

    @Test
    fun iconMessages() {
        val b = HandoffLogic.iconBody("com.x", "0123456789abcdef", "aWNvbg==")
        assertEquals("com.x", b.getString("pkg"))
        assertEquals("0123456789abcdef", b.getString("hash"))
        assertEquals("aWNvbg==", b.getString("icon"))
        val h = HandoffLogic.iconHash("icon".toByteArray())
        assertEquals(16, h.length)
        assertEquals(h, HandoffLogic.iconHash("icon".toByteArray()))
        assertFalse(h == HandoffLogic.iconHash("icon2".toByteArray()))
        // sha256("icon") starts with these bytes.
        assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest("icon".toByteArray()).take(8)
            .joinToString("") { "%02x".format(it) }, h)
        assertEquals("com.x", HandoffLogic.parseOpen(org.json.JSONObject().put("pkg", "com.x").put("hash", "ab")))
    }

    @Test
    fun parseOpen() {
        assertEquals("com.x", HandoffLogic.parseOpen(JSONObject().put("pkg", " com.x ")))
        assertNull(HandoffLogic.parseOpen(JSONObject()))
        assertNull(HandoffLogic.parseOpen(JSONObject().put("pkg", "")))
    }

    @Test
    fun targetBody() {
        val b = HandoffLogic.targetBody(
            HandoffLogic.Target(
                pkg = "com.google.android.youtube",
                mediaTitle = "Big Buck Bunny",
                mediaArtist = "Blender",
                domains = listOf("youtu.be", "youtube.com"),
                live = true,
            ),
        )
        assertEquals("Big Buck Bunny", b.getJSONObject("media").getString("title"))
        assertEquals("Blender", b.getJSONObject("media").getString("artist"))
        assertEquals(2, b.getJSONArray("web").length())
        assertTrue(b.getBoolean("live"))
        assertFalse(b.has("url"))
    }

    // Shapes copied from the Fold 6 (Android 17) output, content replaced.
    private val mediaDump = """
        Sessions Stack - have 2 sessions:
          tag_telecom com.android.server.telecom/tag_telecom/0 (userId=0)
            package=com.android.server.telecom
            active=false
            metadata: null
          youtube com.google.android.youtube/youtube/0 (userId=0)
            SUMMARY: package=com.google.android.youtube, uid=10300, controllers=15, active=true
            ownerPid=11094, ownerUid=10300, userId=0
            package=com.google.android.youtube
            active=true
            state=PlaybackState {state=PLAYING(3), position=0, buffered position=0, speed=1.0}
            metadata: size=7, description=Big Buck Bunny 60fps 4K - Official Blender Foundation Short Film, Blender, Blender
            queueTitle=null, size=0
        Media button session is com.google.android.youtube/youtube (userId=0)
        12-09 16:51:51:351 Succeeded: insert packageName:com.twitter.android, title:Other, artist:x
    """.trimIndent()

    @Test
    fun mediaSessionTitleKeepsCommas() {
        assertEquals(
            "Big Buck Bunny 60fps 4K - Official Blender Foundation Short Film" to "Blender",
            HandoffLogic.parseMediaSession(mediaDump, "com.google.android.youtube"),
        )
        assertNull(HandoffLogic.parseMediaSession(mediaDump, "com.android.server.telecom"))
        assertNull(HandoffLogic.parseMediaSession(mediaDump, "com.twitter.android"))
        val commas = "package=a\nmetadata: size=3, description=One, Two, Three, Artist, null"
        assertEquals("One, Two, Three" to "Artist", HandoffLogic.parseMediaSession(commas, "a"))
    }

    private fun node(pkg: String, id: String = "", text: String = "", desc: String = "") =
        """<node index="0" text="$text" resource-id="$id" class="android.widget.TextView" package="$pkg" content-desc="$desc" bounds="[0,0][1,1]" />"""

    @Test
    fun browserAddressBar() {
        val xml = "<hierarchy>" +
            node("com.android.systemui", "com.android.systemui:id/clock", "14:28") +
            node("com.chrome.canary", "com.chrome.canary:id/url_bar", "en.wikipedia.org/wiki/Handover") +
            "</hierarchy>"
        assertEquals("https://en.wikipedia.org/wiki/Handover", HandoffLogic.parseUiDump(xml, "com.chrome.canary").url)
        assertNull(HandoffLogic.parseUiDump(xml, "com.android.chrome").url)
        val sbrowser = node("com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser:id/location_bar_edit_text", "https://a.vn/x?y=1&amp;z=2")
        assertEquals("https://a.vn/x?y=1&z=2", HandoffLogic.parseUiDump(sbrowser, "com.sec.android.app.sbrowser").url)
    }

    @Test
    fun addressBarText() {
        assertNull(HandoffLogic.addressBarUrl("Search or type URL"))
        assertNull(HandoffLogic.addressBarUrl("handoff"))
        assertNull(HandoffLogic.addressBarUrl(""))
        assertEquals("https://x.com", HandoffLogic.addressBarUrl("x.com"))
        assertEquals("http://192.168.1.1/a", HandoffLogic.addressBarUrl("http://192.168.1.1/a"))
    }

    @Test
    fun mapsPlace() {
        val maps = "com.google.android.apps.maps"
        val xml = node(maps, "$maps:id/search_omnibox_text_box", desc = "Hoan Kiem Lake,Hanoi") +
            node(maps, text = "Hoàn Kiếm Lake", desc = "Hoàn Kiếm Lake") +
            node(maps, text = "Directions", desc = "Directions to Hoàn Kiếm Lake")
        assertEquals("Hoàn Kiếm Lake", HandoffLogic.parseUiDump(xml, maps).place)
        val onlySearch = node(maps, "$maps:id/search_omnibox_text_box", text = "pho near me")
        assertEquals("pho near me", HandoffLogic.parseUiDump(onlySearch, maps).place)
        assertNull(HandoffLogic.parseUiDump(onlySearch, "com.chrome.canary").place)
    }

    @Test
    fun unescape() {
        assertEquals("a&b<c>\"d'e", HandoffLogic.unescapeXml("a&amp;b&lt;c&gt;&quot;d&apos;e"))
        assertEquals("Hồ", HandoffLogic.unescapeXml("H&#7891;"))
        assertEquals("é", HandoffLogic.unescapeXml("&#xe9;"))
    }

    @Test
    fun appLinksShortestFirst() {
        val out = """
            com.reddit.frontpage:
                ID: 14212ed0
                Signatures: [97:0B]
                Domain verification state:
                  old.reddit.com: verified
                  developers.reddit.com: 1024
                  *.redd.it: verified
                  reddit.com: verified
                  www.reddit.com: verified
        """.trimIndent()
        assertEquals(listOf("reddit.com", "www.reddit.com", "old.reddit.com"), HandoffLogic.parseAppLinks(out))
        assertEquals(listOf("youtu.be"), HandoffLogic.parseAppLinks("  youtu.be: system_configured"))
        assertEquals(emptyList<String>(), HandoffLogic.parseAppLinks("Error: no package"))
    }

    @Test
    fun settingsFallbackHomeIsNotHome() {
        val homes = HandoffLogic.homePackages(
            listOf(
                "com.sec.android.app.launcher" to "com.android.launcher3.uioverrides.QuickstepLauncher",
                "com.android.settings" to "com.android.settings.FallbackHome",
            ),
        )
        assertEquals(setOf("com.sec.android.app.launcher"), homes)
    }
}
