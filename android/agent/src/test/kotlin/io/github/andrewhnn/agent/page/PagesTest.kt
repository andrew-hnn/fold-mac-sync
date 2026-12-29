package io.github.andrewhnn.agent.page

import org.junit.Assert.*
import org.junit.Test

class PagesTest {
    @Test fun questions() {
        listOf("summarise this page", "summarize this", "what does this say", "what's on my screen", "translate this",
            "translate this page to Vietnamese", "explain this article", "what is this page about", "is this article reliable",
            "trang này nói gì", "tóm tắt trang này", "tóm tắt cái này", "dịch trang này", "bài này nói về gì", "trên màn hình có gì", "cái này là gì",
            "Could you summarize this, please?", "What’s on the screen?", "Tom tat trang nay nhe", "dich trang nay", "bai nay noi ve gi",
            "tren man hinh co gi", "cai nay la gi", "what does this email say", "summarise this chat", "Does this page say when they open?", "what is on the screen right now", "có gì trên màn hình", "read the page").forEach { assertTrue(it, Pages.asks(it)) }
        listOf("turn this off", "play this", "play this song", "what's the weather this week", "is this Friday a holiday",
            "translate good morning to Vietnamese", "how do I say this in French: good morning", "who won this year",
            "what did I read on my screen yesterday", "save this to my calendar", "send this to Minh", "tắt cái này", "mở bài này",
            "tat cai nay", "mo bai nay", "tóm tắt email mới nhất của tôi", "Summarise my last email", "What is the website of Springboard?", "Why is my screen so dim?", "what is the screen size of the iPhone 17",
            "màn hình Samsung có tốt không", "summarise this page and send it to Minh", "share this page, what is it", "How do I fix this screen flicker?", "how do I stop this screen flickering").forEach { assertFalse(it, Pages.asks(it)) }
    }

    @Test fun choosing() {
        fun route(text: String, kind: Kind? = Kind.OPEN, on: Boolean = false, yes: Boolean = false, answered: Boolean = false, search: Boolean = false) =
            Pages.route(text, kind, on, yes, answered, search, false)
        assertEquals(Route.CONFIRM, route("translate this"))
        assertEquals(Route.MISSING, route("translate this", null))
        assertEquals(Route.USUAL, route("translate this", null, answered = true))
        assertEquals(Route.MISSING, route("translate this page", null))
        assertEquals(Route.PRIVATE, route("translate this", Kind.PRIVATE))
        for (text in listOf("what does this say", "summarise that", "translate this")) assertEquals(Route.USUAL, route(text, answered = true))
        assertEquals(Route.CONFIRM, route("translate this page", answered = true))
        assertEquals(Route.GEMINI, route("anything", on = true, yes = true))
        assertEquals(Route.GEMINI, route("and why", on = true, yes = true, answered = true, search = true))
        assertEquals(Route.USUAL, route("and why", yes = true, answered = true))
        assertEquals(Route.USUAL, route("translate this page", on = true, search = true))
        assertEquals(Route.PHONE, route("translate this page", Kind.PHONE))
        assertEquals(Route.PHONE, route("and why", Kind.PHONE, true, true, true))
        assertEquals(Route.USUAL, route("a search", Kind.PHONE, true, true, true, true))
    }
}
