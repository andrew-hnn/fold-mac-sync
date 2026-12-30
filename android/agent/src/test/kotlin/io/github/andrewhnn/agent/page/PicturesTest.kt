package io.github.andrewhnn.agent.page

import io.github.andrewhnn.agent.chat.Chat
import io.github.andrewhnn.agent.task.McpServer
import io.github.andrewhnn.agent.task.Offered
import io.github.andrewhnn.agent.task.result
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PicturesTest {
    private val open = Page.read("reader", "Reader", listOf("Headlines"))!!
    private val blank = Page.read("reader", "Reader", emptyList(), inspect = true)!!

    @Test fun late() {
        val replies = Screenshots()
        replies.show(true, 1L)
        replies.show(true, 2L)
        assertFalse(replies.received())
        assertFalse(replies.received())
        replies.show(true, 3L)
        assertTrue(replies.received())
        assertFalse(replies.received())
        replies.show(true, 4L)
        replies.show(false, 5L)
        assertFalse(replies.received())
    }

    /** A card that closes early takes its request with it, and Android never answers that one. */
    @Test fun lostScreenshot() {
        val replies = Screenshots()
        replies.show(true, 0)
        replies.show(true, 1000)
        assertFalse(replies.received())
        replies.show(true, 1000 + Screenshots.LOST_MS)
        assertTrue(replies.received())
    }

    /** Android takes one for the side key even while Agent's switch is off. It must not pass as the next card's. */
    @Test fun screenshotWhileOff() {
        val replies = Screenshots()
        replies.show(true, 0, usable = false)
        replies.show(true, 1000)
        assertFalse(replies.received())
        assertFalse(replies.received())
    }

    /** "What is this?" after an answer is about that answer, unless a picture was already asked about. */
    @Test fun afterAnAnswer() {
        assertTrue(Pages.picture("What is this?", false))
        assertFalse(Pages.picture("What is this?", false, answered = true))
        assertFalse(Pages.picture("Explain this", false, answered = true))
        assertTrue(Pages.picture("What is this?", false, follow = true, answered = true))
        assertTrue(Pages.picture("Explain this chart", true, answered = true))
        assertTrue(Pages.picture("Explain this", true, manual = true, answered = true))
    }

    @Test fun blackScreen() {
        val black = -16777216
        fun of(colour: (Int, Int) -> Int) = blank(100, 100) { y, line -> for (x in line.indices) line[x] = colour(x, y) }
        assertTrue(of { _, _ -> black })
        assertTrue("bars", of { x, y -> if (y < 5 || y > 95 || x > 95) -1 else black })
        assertTrue("a button", of { x, y -> if (x in 80..87 && y in 80..87) -1 else black })
        assertFalse("1%", of { x, y -> if (y == 50 && x in 10..80) -1 else black })
        assertFalse("some words", of { x, y -> if (x in 20..80 && y in 40..43) -1 else black })
        assertFalse("a plain red one", of { _, _ -> -65536 })
    }

    @Test fun wholePreview() {
        assertTrue(Viewed().show(0f, 300f, 300))
        val jumped = Viewed()
        assertFalse(jumped.show(0f, 100f, 300))
        assertFalse("the bottom alone", jumped.show(200f, 300f, 300))
        assertFalse(jumped.show(100f, 200f, 300))
        assertTrue(jumped.show(200f, 300f, 300))
        val resized = Viewed()
        assertFalse(resized.show(0f, 200f, 300))
        assertFalse("smaller now", resized.show(50f, 150f, 150))
        assertTrue(resized.show(0f, 150f, 150))
        assertFalse("not laid out", Viewed().show(0f, 0f, 0))
    }

    /** Its text stays on the phone, so its picture does too. */
    @Test fun browserWithoutAddress() {
        val lines = listOf("My notes for today", "Something long enough to read")
        assertEquals(Kind.PHONE, Page.read("com.android.chrome", "Chrome", lines, browser = true)!!.kind)
        assertFalse(Page.read("com.android.chrome", "Chrome", lines, browser = true, inspect = true)!!.picture)
        assertTrue(Page.read("com.android.chrome", "Chrome", lines, address = "https://example.com", browser = true, inspect = true)!!.picture)
        assertTrue(Page.read("com.android.chrome", "Chrome", emptyList(), browser = true, inspect = true)!!.picture)
    }

    /** Browsers allow more signs in an address than Java does. */
    @Test fun oddAddresses() {
        fun page(address: String) = Page.read("com.android.chrome", "Chrome", emptyList(), address, browser = true, inspect = true)!!
        for (address in listOf("https://chase.com/accounts/[123]", "https://user@www.chase.com:443/a|b", "chase.com/{id}", "https://a_b.chase.com/x", "https://chase.com/100%", "https://%63hase.com/[1]"))
            assertEquals(address, Kind.PRIVATE, page(address).kind)
        for (address in listOf("https://portal.example.org/inbox/[1]", "https://portal.example.org/a^b#/mail", "https://portal.example.org/?a=[1]&_task=mail",
            "https://portal.example.org/[x]/%69nbox", "https://portal.example.org/[x]#%2Fm%61il", "https://portal.example.org/[x]?_task=%6Dail"))
            assertFalse(address, page(address).picture)
        assertTrue(page("https://example.org/photos/[1]").picture)
        assertEquals("one that the address bar shows", Kind.PRIVATE, Page.read("com.android.chrome", "Chrome", listOf("chase.com/accounts/[123]", "Welcome back"), "https://frame.example.net", browser = true)!!.kind)
        for (site in listOf("chase%2Ecom", "https://www.chase.com:443/[1]", "chase.com."))
            assertEquals("a site inside the page", Kind.PRIVATE, Page.read("com.android.chrome", "Chrome", listOf("Welcome back"), "https://example.org", browser = true, sites = setOf(site))!!.kind)
        assertEquals("with its dot escaped", Kind.PRIVATE, Page.read("com.android.chrome", "Chrome", listOf("https://chase%2Ecom/accounts", "Welcome back"), "https://frame.example.net", browser = true)!!.kind)
    }

    @Test fun latePicture() {
        val opening = Opening(1, 0, true)
        opening.deliver(null)
        assertEquals(Opening.LATE, opening.why())
        opening.screenshot(null)
        assertEquals("a window hasn't reported", Opening.LATE, opening.why())
        opening.judge(0, 1, Page.read("reader", "Reader", emptyList(), inspect = true))
        assertEquals(Opening.NOTHING, opening.why())
        val blocked = Opening(1, 0, true).also { it.judge(0, 1, null) }
        assertEquals("no picture will come", Opening.NOTHING, blocked.why())
        assertEquals("There’s no page on the home screen.", Opening(1, 0, true).also { it.judge(0, 1, null); it.deliver(null, home = true) }.why())
        val off = Opening(1, 0, true).also { it.missing = "Turn on screenshots."; it.screenshot(null) }
        assertEquals("the text is still on its way", Opening.LATE, off.why())
        off.judge(0, 1, null)
        assertEquals("Turn on screenshots.", off.why())
    }

    /** Android gave the address of a frame, and the address bar has the mail folder. */
    @Test fun mailAroundAnotherSite() {
        for (shown in listOf("example.org/mail?view=thread", "https://example.org/#/mail?view=thread", "www.example.org/inbox")) {
            val page = Page.read("com.android.chrome", "Chrome", listOf(shown, "A letter to read"), "https://frame.example.net", browser = true, sites = setOf("frame.example.net"), inspect = true)!!
            assertEquals(shown, Kind.PHONE, page.kind)
            assertFalse(shown, page.picture)
        }
    }

    /** The heading of an article stands in for the title, but a window's own title still counts. */
    @Test fun titlesOfAllWindows() {
        fun read(vararg windows: String) = Page.read("com.android.chrome", "Chrome", listOf("example.org", "A long article"), "https://example.org", "Gardens in spring", browser = true, inspect = true, windows = windows.toList())!!
        assertTrue(read("com.android.chrome/Main", "Gardens in spring").picture)
        for (private in listOf("Incognito tab", "Sign in", "Available balance", "Account balance - Chrome")) for (page in listOf(read(private), read("Chrome", private))) {
            assertEquals(private, Kind.PRIVATE, page.kind)
            assertFalse(private, page.picture)
        }
        assertFalse(read("Inbox - Mail").picture)
    }

    /** "Try again" after a question about the picture: its words alone would be about the last answer. */
    @Test fun askedAgain() {
        val opening = Opening(1, 0, true)
        assertFalse("no picture went before", opening.sees("What is this?", follow = false, answered = true, again = true))
        opening.sent(true)
        assertTrue(opening.sees("What is this?", follow = true, answered = true, again = true))
        assertTrue(opening.sees("Why?", follow = true, answered = true, again = true))
        opening.manual = false
        assertFalse("taken off by the user", opening.sees("What is this?", follow = true, answered = true, again = true))
        opening.manual = true
        assertTrue(opening.sees("Why?", follow = false, answered = true))
    }

    @Test fun oneQuestionAtATime() {
        val opening = Opening(1, 0, true)
        opening.deliver(Page.read("reader", "Reader", listOf("News"))!!)
        opening.choose(true)
        assertTrue(opening.attached && opening.selected.value)
        opening.attached = false
        opening.textOff = true
        opening.manual = true
        opening.sent(true)
        assertTrue(opening.pictured)
        assertFalse(opening.selected.value)
        assertNull(opening.manual)
        opening.choose(true)
        assertFalse("the text stays off", opening.attached)
        assertTrue(Pages.picture("And on the left?", opening.hasText(true), opening.manual, follow = true, answered = true))
        assertTrue(opening.hasText(false))
        opening.leave()
        assertFalse(opening.pictured)
        opening.sent(true)
        opening.choose(false)
        assertTrue("a question about the text", opening.attached)
        assertTrue("nothing has gone yet", opening.pictured)
        opening.manual = false
        opening.sent(false)
        assertFalse(opening.pictured)
        assertEquals("taken off by the user", false, opening.manual)
    }

    /** The parts go with the card, also when they are ready only after it closed. */
    @Test fun partsGoWithTheCard() {
        val card = Opening(1, 0, true)
        card.keep(listOf(byteArrayOf(1)))
        assertEquals(1, card.parts?.size)
        card.close()
        assertNull(card.parts)
        card.keep(listOf(byteArrayOf(1)))
        assertNull(card.parts)
    }

    /** A conversation that saw only the picture still has to get the text. */
    @Test fun toldIsNotMarked() {
        assertFalse(Chat.told(null))
        assertFalse(Chat.told("picture-only"))
        Chat.tell("with-text")
        assertTrue(Chat.told("with-text"))
        assertFalse(Chat.told("picture-only"))
    }

    /** Looked at means that the pictures were ready to go out. */
    @Test fun seenOnlyWithPictures() {
        var seen = 0
        assertThrows(IllegalStateException::class.java) { SeeScreen({ seen++ }) { error("closed") }.content("see_screen", JSONObject()) }
        assertEquals(0, seen)
        val screen = SeeScreen({ seen++ }) { if (seen == 0) listOf(byteArrayOf(1)) else error("closed") }
        fun call(server: McpServer, name: String) {
            val body = JSONObject().put("id", 1).put("method", "tools/call").put("params", JSONObject().put("name", name)).toString().toByteArray()
            (java.net.URI(server.url).toURL().openConnection() as java.net.HttpURLConnection).run {
                doOutput = true
                setRequestProperty("Authorization", "Bearer ${server.token}")
                outputStream.use { it.write(body) }
                inputStream.use { it.readBytes() }
                disconnect()
            }
            // The count goes up just after the answer.
            Thread.sleep(200)
        }
        McpServer(screen).use {
            call(it, "another")
            assertEquals(0, seen)
            call(it, "see_screen")
            assertEquals(1, seen)
            call(it, "see_screen")
            assertEquals(1, seen)
        }
    }

    @Test fun visibleApps() {
        fun alone(page: Page?) = Windows().apply { read(0, 1, page) }.allowed
        fun beside(page: Page?) = Windows().apply {
            read(1, 2, open)
            assertFalse(allowed)
            read(0, 2, page)
        }.allowed
        assertTrue(alone(blank))
        assertFalse(beside(blank))
        assertTrue(beside(open))
        val browser = Page.read("com.android.chrome", "Chrome", listOf("News"))!!
        assertEquals(Kind.PHONE, browser.kind)
        assertFalse(alone(browser))
        assertFalse(beside(browser))
        listOf(null, Page.read("reader", "Reader", listOf("News"), secret = true),
            Page.read("reader", "Reader", listOf("Private tab")),
            Page.read("reader", "Reader", listOf("Sign in")),
            Page.read("reader", "Reader", emptyList(), secret = true, inspect = true),
            Page.read("reader", "Reader", emptyList(), "https://chase.com", inspect = true),
            Page.read("reader", "Reader", emptyList(), "https://mail.example.org", inspect = true),
            Page.read("reader", "Reader", emptyList(), personal = true, inspect = true),
            Page.read("com.android.bank", "Reader", emptyList(), inspect = true),
            Page.read("com.google.android.gm", "Reader", emptyList(), inspect = true),
            Page.read("reader", "Reader", listOf("News"), personal = true)).forEach {
            assertFalse(alone(it))
            assertFalse(beside(it))
        }
        val repeated = Windows()
        repeated.read(0, 2, open)
        repeated.read(0, 1, open)
        assertFalse(repeated.allowed)
    }

    @Test fun questions() {
        for (text in listOf("Who drew this?", "what is this", "Describe this photo", "What is in this picture?",
            "Explain this chart", "Read the graph", "Where is this map from?", "What colour is this?",
            "what color is it", "Ai vẽ cái này?", "ai ve buc tranh nay", "Đây là gì?", "cai nay la gi",
            "Giải thích biểu đồ này", "doc do thi nay", "Mô tả bản đồ này", "Ảnh này có gì?", "Dịch ảnh này sang tiếng Anh", "cai nay mau gi"))
            assertTrue(text, Pages.picture(text, true))
        for (text in listOf("Read this page", "translate this", "tóm tắt trang này", "bai nay noi gi", "Dịch trang này sang tiếng Anh", "dich bai nay sang tieng anh")) {
            assertFalse(text, Pages.picture(text, true))
            assertTrue(text, Pages.picture(text, false))
        }
        for (text in listOf("What is a map?", "What color is the sky?", "share this image", "open this map",
            "What is this Friday's weather?", "mở ảnh này", "ai ve ban do Viet Nam", "What did I see yesterday?"))
            assertFalse(text, Pages.picture(text, false))
    }

    @Test fun everyPictureNeedsATap() {
        assertTrue(Pages.picture("What about the colours?", true, follow = true))
        assertTrue(Pages.picture("And on the left?", false, follow = true))
        assertFalse(Pages.picture("And why?", true, follow = true))
        assertFalse(Pages.picture("Describe this photo", true, manual = false))
        assertTrue(Pages.picture("What about the left side?", true, manual = true))
        for (answered in listOf(false, true)) {
            assertEquals(Route.CONFIRM, Pages.route("Who drew this?", Kind.OPEN, true, true, answered, false, false, picture = true))
            assertEquals(Route.USUAL, Pages.route("My calendar", Kind.OPEN, true, true, answered, false, true, picture = true))
            assertEquals(Route.PHONE, Pages.route("Who drew this?", Kind.PHONE, true, true, answered, false, false, picture = true))
            assertEquals(Route.PRIVATE, Pages.route("Who drew this?", Kind.PRIVATE, true, true, answered, false, false, picture = true))
        }
    }

    @Test fun cutting() {
        for (height in listOf(1, 7, 8, 64, 101, 2160)) {
            val covered = mutableListOf<Int>()
            val parts = strips(height) { top, rows, quality ->
                if (quality > 48 || rows > (height + 15) / 16) ByteArray(9001) else {
                    covered.addAll(top until top + rows)
                    ByteArray(9000)
                }
            }!!
            assertEquals((0 until height).toList(), covered)
            assertTrue(parts.size <= 16 && parts.all { it.size <= 9000 })
        }
        var tries = 0
        assertNull(strips(2000) { _, _, _ -> tries++; ByteArray(9001) })
        assertTrue(tries in 1..40)
        assertNull(strips(100) { _, rows, _ -> ByteArray(if (rows == 1) 10 else 10000) })
    }

    @Test fun tools() {
        val tool = SeeScreen { listOf(byteArrayOf(1), byteArrayOf(2)) }
        assertEquals(1, tool.list().length())
        assertTrue(tool.result("tap", JSONObject()).getBoolean("isError"))
        assertTrue(tool.result("see_screen", JSONObject().put("x", 1)).getBoolean("isError"))
        val reply = tool.result("see_screen", JSONObject())
        assertFalse(reply.getBoolean("isError"))
        val blocks = reply.getJSONArray("content")
        assertEquals(4, blocks.length())
        for (i in 0..1) {
            assertEquals("Part ${i + 1} of 2, from top to bottom", blocks.getJSONObject(2 * i).getString("text"))
            val image = blocks.getJSONObject(2 * i + 1)
            assertEquals("image", image.getString("type"))
            assertEquals("image/webp", image.getString("mimeType"))
            assertEquals(listOf("AQ==", "Ag==")[i], image.getString("data"))
        }
        val phone = object : Offered {
            override fun list() = JSONArray()
            override fun call(name: String, args: JSONObject) = "Done"
        }
        assertEquals("Done", phone.result("tap", JSONObject()).getJSONArray("content").getJSONObject(0).getString("text"))
    }
}
