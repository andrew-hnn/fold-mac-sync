package io.github.andrewhnn.agent.chat

import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebTest {
    @Test fun `the user can ask for a search in words`() {
        for (s in listOf("search the web for ferries to Phú Quốc", "Please search the web", "can you look up the rules for drones online?", "look on the internet for a sofa", "google how to fold a fitted sheet", "google cheap flights to Hanoi", "Search Google for cheap flights", "Look up the new visa rules on Google", "do a web search for sci-fi books",
            "tìm trên mạng cách nấu phở", "tìm quán bún chả trên mạng", "lên mạng tìm giúp mình vé tàu", "tra google giờ tàu chạy", "xem trên google có gì mới")) assertTrue(s, Web.asked(s))
    }

    @Test fun `naming the web or Google isn't asking for a search`() {
        for (s in listOf("check the internet speed", "how does the web work?", "what is Google?", "open Google Maps", "tìm ảnh trên Google Photos", "tìm bạn trên mạng xã hội", "is the internet down", "google maps", "tra Google Dịch", "Google account settings", "search Google Photos for the beach", "Check if Minh is online", "Tìm tin nhắn của Linh về đơn hàng mua trên mạng", "find the shoes I bought online")) assertFalse(s, Web.asked(s))
    }

    @Test fun `what changes from day to day needs a search`() {
        for (s in listOf("What’s the weather tomorrow?", "weather in Đà Lạt this weekend", "will it rain tonight?", "latest news about the election", "how much does an iPhone 18 cost?", "how much is a ticket to Huế", "gold price", "price of petrol today",
            "is the Louvre open on Mondays?", "what time does Lotte Mart close?", "who won the match last night", "latest version of Android", "who is the current prime minister of Japan",
            "thời tiết ngày mai thế nào", "mai trời có mưa không?", "giá vàng hôm nay", "iPhone 18 giá bao nhiêu", "tỷ giá đô la", "siêu thị mấy giờ đóng cửa?", "Lotte Mart mở cửa đến mấy giờ", "tin tức hôm nay", "lịch thi đấu Ngoại hạng Anh",
            "Tin tức mới nhất là gì?", "Tóm tắt tin tức hôm nay", "Summarize today's news", "Why is the gold price up today?"))
            assertTrue(s, Web.needs(s))
    }

    @Test fun `what stays the same is left to Gemini`() {
        for (s in listOf("why is the sky blue?", "write a poem about the weather", "translate 'how much is a coffee' into Vietnamese", "how much is 5 times 3", "how much is too much coffee?", "is it open?", "what does exchange rate mean", "tỷ giá là gì",
            "đánh giá bao nhiêu là tốt", "thủ đô của Úc là gì", "explain inflation", "translate today's news headline", "what is the plural of news", "viết bài thơ về trời mưa", "who won the second world war")) assertFalse(s, Web.needs(s))
    }

    @Test fun `Gemini is only told to search when it has to`() {
        assertTrue("Search it before" in Chat.prompt("gold price", "c1", web = true))
        assertFalse("Search it before" in Chat.prompt("why?", "c1"))
        assertTrue(Chat.prompt("gold price", null, web = true).endsWith("Message: gold price"))
    }

    @Test fun `only a web search counts as one`() {
        fun tool(name: String) = Stream().apply { read("""{"event":"step_update","step_update":{"step_index":1,"step_type":"tool","tool_name":"$name"}}""") }
        for (s in listOf("search_web", "google_search", "web_search", "search")) assertTrue(s, tool(s).searched)
        for (s in listOf("grep_search", "read_file", "search_files", "")) assertFalse(s, tool(s).searched)
        assertTrue(tool("read_file").looking)
    }

    @Test fun `what goes on with a search is one too`() {
        val weather = Turn(1, "What's the weather in Hanoi tomorrow?", "Sunny.", web = true, searched = true, done = true)
        for (s in listOf("And in Đà Lạt?", "Còn Đà Nẵng thì sao?", "what about Sunday?")) assertTrue(s, Web.goesOn(s, weather))
        for (s in listOf("and why?", "translate it into Vietnamese", "write a poem", "who was Napoleon?")) assertFalse(s, Web.goesOn(s, weather))
        assertFalse(Web.goesOn("And in Đà Lạt?", weather.copy(web = false, searched = false)))
        assertFalse(Web.goesOn("And in Đà Lạt?", null))
    }

    @Test fun `a whole question for the web doesn't go back to a private answer`() {
        for (s in listOf("Will it rain tomorrow?", "How much is gold?")) assertFalse(s, Refer.back(s))
        for (s in listOf("how long does it last?", "will it rain there?", "how much is the ticket?", "who's coming?", "when does that clinic close?")) assertTrue(s, Refer.back(s))
    }

    @Test fun `a private answer further up stays on the phone`() {
        val dentist = Turn(1, "When is my dentist appointment?", done = true, work = Work("When is my dentist appointment?", outcome = Outcome.Answer("Tue 5 Jan, 09:00: Nha Khoa Sao Mai clinic")))
        val sky = Turn(2, "Why is the sky blue?", "Light scatters.", done = true)
        fun further(text: String, vararg turns: Turn) = Refer.further(text, turns.toList()) { true }
        assertTrue(further("What time does that clinic close?", dentist, sky))
        assertFalse(further("What time does that museum close?", dentist, sky))
        assertFalse(further("Is a clinic cheaper than a hospital?", dentist, sky))
        // Gemini knows this one from its own turn.
        assertFalse(further("What time does that clinic close?", dentist, Turn(3, "Name a clinic in Hanoi", "Clinic X.", done = true)))
        assertFalse(Refer.further("What time does that clinic close?", listOf(dentist, sky)) { false })
    }

    @Test fun `a search is still one after a restart`() {
        val talk = Talk(1, listOf(Turn(1, "gold price", "High.", web = true, searched = true, done = true), Turn(2, "why?", "Because.", done = true)), "c1")
        assertEquals(talk, Talk.of(org.json.JSONObject(talk.json().toString())))
    }
}
