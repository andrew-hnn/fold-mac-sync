package io.github.andrewhnn.agent.chat

import io.github.andrewhnn.agent.task.Agenda
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Purpose
import io.github.andrewhnn.agent.task.Work
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate

class ChatTest {
    private fun way(text: String, app: String? = null) = Follow.way(text, app, Agenda.asks(text), task = false)

    @Test fun `general questions go to Gemini`() {
        for (s in listOf("why is the sky blue?", "thủ đô của Úc là gì", "write a birthday wish for my mum")) assertEquals(s, Way.GEMINI, way(s))
    }

    @Test fun `the calendar stays on the phone`() {
        for (s in listOf("what's on my calendar tomorrow", "ngày mai mình có lịch gì?")) assertEquals(s, Way.OWN, way(s))
    }

    @Test fun `something in an app goes through its card`() {
        for ((s, app) in listOf("find a bike to school on Grab" to "Grab", "how much is in my Momo" to "Momo", "what is the cheapest ride on Grab" to "Grab", "tìm quán phở trên Grab" to "Grab", "what are my unread messages in Zalo" to "Zalo"))
            assertEquals(s, Way.APP, way(s, app))
    }

    @Test fun `a question about an app itself goes to Gemini`() {
        for ((s, app) in listOf("what is Spotify" to "Spotify", "Grab là gì" to "Grab", "why does Chrome use so much memory?" to "Chrome")) assertEquals(s, Way.GEMINI, way(s, app))
    }

    @Test fun `a question about the phone goes to its Settings`() {
        for (s in listOf("is Do not disturb on", "what Android version does my phone have", "what's this phone's Android version?", "điện thoại này còn bao nhiêu pin?")) {
            assertTrue(s, Purpose.device(s))
            assertEquals(s, Way.APP, way(s, "Settings"))
        }
        assertFalse(Purpose.device("why is the sky blue?"))
    }

    @Test fun `a ride or a watch needs the card even without an app`() = assertEquals(Way.APP, Follow.way("xe máy tới trường", null, own = false, task = true))

    @Test fun `a day after a calendar question is one too`() {
        val today = LocalDate.of(2026, 12, 25) // A Friday.
        for ((s, day) in listOf("and tomorrow?" to 26, "What about Sunday?" to 27, "còn thứ hai thì sao?" to 28, "ngày kia" to 27)) {
            val goal = Follow.up(s)!!
            assertTrue(goal, Agenda.asks(goal))
            assertEquals(s, LocalDate.of(2026, 12, day), Agenda.days(goal, today).first)
        }
        for (s in listOf("and the weather tomorrow?", "thanks", "why?", "and in Hanoi?", "")) assertNull(s, Follow.up(s))
    }

    @Test fun `a day after another question of its own asks that again`() {
        for ((text, before, goal) in listOf(
            Triple("and on Friday?", "What do I teach today?", "What do I teach friday"),
            Triple("còn thứ sáu thì sao?", "Hôm nay mình dạy lớp nào?", "mình dạy lớp nào thứ sáu"),
            Triple("what about yesterday?", "what did I read on 12 December?", "what did I read yesterday"),
            Triple("and last Friday?", "what did I look at in Chrome yesterday", "what did I look at in Chrome last friday"),
            Triple("and tomorrow?", "Which classes does Minh have", "Which classes does Minh have tomorrow"),
        )) assertEquals(goal, Follow.again(text, before))
        for (s in listOf("thanks", "and the weather tomorrow?", "why?", "")) assertNull(s, Follow.again(s, "What do I teach today?"))
    }

    @Test fun `the answer grows and the last event has all of it`() {
        val s = Stream()
        assertFalse(s.read("""{"event":"init","init":{"conversation_id":"c1","tools":[]}}"""))
        assertEquals("c1", s.conversation)
        assertTrue(s.read("""{"event":"step_update","step_update":{"step_index":1,"state":"ACTIVE","step_type":"agent_response","text_delta":"Let me look."}}"""))
        assertTrue(s.read("""{"event":"step_update","step_update":{"step_index":2,"state":"ACTIVE","step_type":"tool","tool_name":"search"}}"""))
        assertTrue(s.looking)
        s.read("""{"event":"step_update","step_update":{"step_index":3,"state":"ACTIVE","step_type":"agent_response","text_delta":"It is "}}""")
        s.read("""{"event":"step_update","step_update":{"step_index":3,"state":"ACTIVE","step_type":"agent_response","text_delta":"sunny."}}""")
        assertEquals("It is sunny.", s.text)
        assertFalse(s.looking)
        assertFalse(s.read("not json"))
        s.read("""{"event":"result","result":{"conversation_id":"c1","status":"SUCCESS","response":"It is sunny.\n"}}""")
        assertEquals("It is sunny.", s.text)
        assertNull(s.error)
    }

    @Test fun `an error keeps what was written`() {
        val s = Stream()
        s.read("""{"event":"step_update","step_update":{"step_index":1,"step_type":"agent_response","text_delta":"Half"}}""")
        s.read("""{"event":"result","result":{"status":"ERROR","response":"","error":"quota"}}""")
        assertEquals("Half", s.text)
        assertEquals("quota", s.error)
    }

    @Test fun `the chat is the same after a restart`() {
        val talk = Talk(1, listOf(
            Turn(1, "why?", "Because.", done = true),
            Turn(2, "and now?", trouble = "Stopped.", done = true),
            Turn(3, "timer", done = true, work = Work("timer", outcome = Outcome.Answer("Timer set"))),
        ), "c1")
        assertEquals(talk, Talk.of(JSONObject(talk.json().toString())))
    }

    @Test fun `what was still going on has ended after a restart`() {
        val talk = Talk.of(JSONObject(Talk(1, listOf(Turn(1, "why?", "Bec"), Turn(2, "bike", work = Work("bike", "Grab")))).json().toString()))
        assertFalse(talk.waiting)
        assertNull(talk.conversation)
        assertEquals("Bec", talk.turns[0].text)
        assertTrue(talk.turns[0].trouble!!.isNotEmpty())
        assertTrue(talk.turns[1].work!!.outcome is Outcome.Failed)
    }

    @Test fun `a write to full storage says so and leaves the old file`() {
        val dir = Files.createTempDirectory("chat").toFile()
        try {
            val file = File(dir, "chat.json")
            assertTrue(replace(file, "old".toByteArray()))
            assertEquals("old", file.readText())
            // A second file that can't even be opened.
            val fresh = File(dir, "chat.json.new")
            File(fresh, "in the way").mkdirs()
            assertFalse(replace(file, "new".toByteArray()))
            assertEquals("old", file.readText())
            fresh.deleteRecursively()
            // Linux has a device that is always full.
            assumeTrue(File("/dev/full").exists())
            Files.createSymbolicLink(fresh.toPath(), Path.of("/dev/full"))
            assertFalse(replace(file, "new".toByteArray()))
            assertEquals("old", file.readText())
            assertTrue(replace(file, "new".toByteArray()))
            assertEquals("new", file.readText())
        } finally { dir.deleteRecursively() }
    }

    @Test fun `a copy that agy never named is found at the next start`() {
        fun again(talks: Talks) = Talks.of(JSONObject(talks.json().toString()))
        val chats = Talks(listOf(Talk(1, listOf(Turn(1, "hi", done = true)), "old")))
        assertNull(again(chats).before)
        assertEquals(chats, chats.swept(setOf("old", "other")))
        val noted = again(chats.noted(setOf("old", "other"), null))
        assertEquals(setOf("old", "other"), noted.before)
        // Nothing yet: agy can still write it.
        assertEquals(noted, noted.swept(setOf("old", "other")))
        val swept = noted.swept(setOf("old", "other", "page"))
        assertEquals(setOf("page"), swept.clean)
        assertEquals(swept, again(swept).swept(setOf("old", "other", "page")))
        // It goes on looking, because the one it found can be another one.
        assertEquals(setOf("page", "late"), swept.swept(setOf("old", "other", "page", "late")).clean)
        // A chat that began meanwhile keeps its conversation.
        val both = noted.copy(all = noted.all + Talk(2, listOf(Turn(2, "weather", done = true)), "chat"))
        assertEquals(setOf("page"), both.swept(setOf("old", "other", "chat", "page")).clean)
        assertEquals(both, both.swept(setOf("old", "other", "chat")))
        // A second page doesn't hide the first one's copy, and the first start with no folder counts too.
        assertEquals(setOf("old", "other"), noted.noted(setOf("old", "other", "page"), null).before)
        assertEquals(setOf("page"), again(Talks().noted(emptySet(), null)).swept(setOf("page")).clean)
    }

    @Test fun `a conversation that gets a page is noted by its id`() {
        val noted = Talks().noted(setOf("old"), "old")
        assertEquals(setOf("old"), noted.clean)
        // agy didn't start, so the conversation never got the page.
        assertEquals(Talks(), noted.unsent(Talks(), "old"))
        val marked = Talks(clean = setOf("old"), before = setOf("a"))
        assertEquals(marked, marked.noted(setOf("old"), "old").unsent(marked, "old"))
        val known = noted.known("page", late = false)
        assertEquals(setOf("old", "page"), known.clean)
        assertNull(known.before)
        // The copy of an earlier page turns up after this one.
        val late = noted.known("page", late = true)
        assertEquals(setOf("old", "page"), late.before)
        assertEquals(setOf("old", "page", "first"), late.swept(setOf("old", "page", "first")).clean)
    }
}
