package io.github.andrewhnn.agent.chat

import io.github.andrewhnn.agent.Command
import io.github.andrewhnn.agent.Commands
import io.github.andrewhnn.agent.Entry
import io.github.andrewhnn.agent.Switch
import io.github.andrewhnn.agent.task.Agenda
import io.github.andrewhnn.agent.task.Option
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Work
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferTest {
    private var ids = 0L
    private fun did(goal: String, answer: String, app: String = "", local: Boolean = false) = Turn(++ids, goal, done = true, work = Work(goal, app, outcome = Outcome.of(answer).let { if (it is Outcome.Failed) Outcome.Answer(answer) else it }, local = local))
    private fun gemini(asked: String, answer: String) = Turn(++ids, asked, answer, done = true)
    private fun code(text: String, vararg turns: Turn) = Refer.code(text, turns.toList(), Agenda::asks, Agenda::asks, { "Grab" in it || Agenda.asks(it) }, now)

    private val now = 1_000L
    private val saver = did("turn on battery saver", "Battery saver is on")
    private val light = did("turn on the flashlight", "Flashlight on")

    // Settings

    @Test fun `it is the setting that was switched last`() {
        for (s in listOf("turn it off again", "Turn it off.", "turn that off", "turn it back off", "off again", "turn off again please", "and now turn it off", "tắt nó đi", "tắt lại", "tắt cái đó đi", "thôi tắt lại đi")) {
            val r = code(s, saver)
            assertEquals(s, Command.Set(Switch.BATTERY, false), r?.command)
            assertTrue(s, r!!.sure)
            assertEquals(s, r.asked)
        }
        for (s in listOf("turn it on again", "back on", "bật lại đi", "bật nó lên")) assertEquals(s, Command.Set(Switch.BATTERY, true), code(s, saver)?.command)
        assertEquals(Command.Flashlight(false), code("turn it off", light)?.command)
    }

    @Test fun `the answer names the setting, also when a mixed sentence was heard in two halves`() =
        assertEquals(Command.Set(Switch.BATTERY, false), code("turn it off again", did("turn on ten tiết kiệm pin", "Battery saver is on"))?.command)

    @Test fun `a question about it changes nothing`() {
        for (s in listOf("is it on?", "is it still on", "is that off now", "nó đang bật không?", "nó còn bật không")) assertEquals(s, Command.Set(Switch.BATTERY, null), code(s, saver)?.command)
    }

    @Test fun `more than a switch isn't one`() {
        for (s in listOf("turn it off at ten", "turn it off in 5 minutes", "don't turn it off", "turn off", "tắt", "turn it down", "tắt nó lúc 10 giờ", "why did you turn it off", "turn it on and call mum")) assertNull(s, code(s, saver)?.command)
    }

    @Test fun `it isn't an older setting when something else was done since`() {
        assertNull(code("turn it off", saver, did("open Spotify", "Opened Spotify"))?.command)
        assertNull(code("turn it off", saver, did("set a timer for 5 minutes", "Timer set for 5 min"))?.command)
        // Gemini does nothing on the phone.
        assertEquals(Command.Set(Switch.BATTERY, false), code("turn it off again", saver, gemini("does battery saver slow it down?", "A little."))?.command)
        assertNull(code("turn it off"))
    }

    @Test fun `more than a switch gets an answer of Agent's own`() {
        for (s in listOf("turn it off at ten", "turn it off in 5 minutes", "don't turn it off", "turn it on and call mum", "tắt nó lúc 10 giờ", "tắt nó đi lúc mười giờ", "đừng tắt nó")) {
            val r = code(s, saver)!!
            assertTrue(s, "Battery saver" in r.answer!!)
            assertNull(s, r.command)
            // The setting can still be meant after that.
            val left = Turn(++ids, s, done = true, work = Work(s, outcome = Outcome.Failed(r.answer!!)))
            assertEquals(s, Command.Set(Switch.BATTERY, false), code("ok turn it off", saver, left)?.command)
        }
        assertTrue("flashlight" in code("turn it off in a minute", light)!!.answer!!)
        for (s in listOf("turn it down", "why did you turn it off", "how do I turn it off at ten")) assertNull(s, code(s, saver))
        assertNull(code("turn it off at ten", saver, gemini("my TV is too bright", "Lower the backlight.")))
        assertNull(code("turn it off at ten", did("open Spotify", "Opened Spotify")))
    }

    @Test fun `it can be something else after Gemini or a while, so the user is asked`() {
        val tv = gemini("my TV is too bright", "Lower the backlight.")
        for (r in listOf(code("turn it off", saver, tv), Refer.switch("turn it off", listOf(saver), saver.id + Talks.PAUSE_MS + 1), code("bluetooth too", saver, tv))) {
            assertNotNull(r!!.command)
            assertFalse(r.sure)
        }
        assertTrue(Refer.switch("turn it off", listOf(saver), saver.id + Talks.PAUSE_MS)!!.sure)
        // Asking changes nothing.
        assertTrue(code("is it on", saver, tv)!!.sure)
    }

    @Test fun `the same for another setting`() {
        assertEquals(Command.Set(Switch.BLUETOOTH, true), code("Bluetooth too", saver)?.command)
        assertTrue(code("Bluetooth too", saver)!!.sure)
        // This can also be a question.
        val r = code("and bluetooth?", saver)!!
        assertEquals(Command.Set(Switch.BLUETOOTH, true), r.command)
        assertFalse(r.sure)
        // The words that the card shows have to lead to the same command.
        assertEquals(r.command, Commands.match(r.text, emptyList()))
        val asked = code("còn bluetooth thì sao?", did("is wifi on", "Wi-Fi is on"))!!
        assertEquals(Command.Set(Switch.BLUETOOTH, null), asked.command)
        assertTrue(asked.sure)
        assertNull(code("and the weather?", saver))
        assertNull(code("bluetooth", saver))
    }

    @Test fun `a spoken one counts only when nobody heard more`() {
        assertEquals(Command.Set(Switch.BATTERY, false), Refer.spoken(listOf(listOf("tơn ít óp"), listOf("turn it off again")), listOf(saver), now)?.command)
        assertTrue(Refer.spoken(listOf(listOf("turn it off again")), listOf(saver), now)!!.sure)
        assertNull(Refer.spoken(listOf(listOf("lúc 10 giờ"), listOf("turn it off")), listOf(saver)))
        assertNull(Refer.spoken(listOf(listOf("tắt"), listOf("dark mode")), listOf(saver)))
        assertNull(Refer.spoken(listOf(listOf("bật lại"), listOf("turn it off")), listOf(saver)))
    }

    // Questions and repeats

    @Test fun `again asks its own question again and lets the user confirm the rest`() {
        val calendar = did("what's on my calendar today", "Answer: Mon 28 Dec, 09:00 to 10:00: Dentist")
        assertTrue(code("check again", calendar)!!.sure)
        for (s in listOf("again", "do it again", "once more", "làm lại đi", "lần nữa")) {
            val r = code(s, did("bike to school on Grab", "Ready: GrabBike. Tap \"Book\" yourself.", "Grab"))!!
            assertEquals("bike to school on Grab", r.text)
            assertFalse(s, r.sure)
        }
        assertNull(code("again", gemini("tell me a joke", "...")))
    }

    @Test fun `another day asks for that day`() = assertEquals("calendar friday", code("and on Friday?", did("what's on my calendar today", "Answer: nothing"))!!.text)

    @Test fun `an answer goes to the question`() {
        val asked = did("bike to school on Grab", "I need you: Which place is \"school\"?", "Grab")
        assertEquals("bike to 12 Lê Lợi on Grab", code("12 Lê Lợi", asked)!!.text)
        for (s in listOf("why is the sky blue", "what is that?", "thanks", "yes", "không")) assertNull(s, code(s, asked))
    }

    @Test fun `the second one is the second in the list`() {
        val list = listOf(Option("Bún chả A", "45k", pick = "Take \"Bún chả A\""), Option("Bún chả B", "50k", pick = "Take \"Bún chả B\""))
        val asked = Turn(1, "bún chả", done = true, work = Work("get bún chả on Grab", "Grab", options = list, outcome = Outcome.Question("I need you: Which one?")))
        for (s in listOf("the second one", "2", "take the second one", "cái thứ hai", "số 2", "Bún chả B")) assertEquals(s, "get bún chả on Grab. Take \"Bún chả B\"", code(s, asked)?.text)
        assertNull(code("the fifth one", asked))
    }

    // What Gemma reads

    @Test fun `only a message that points back needs the session`() {
        for (s in listOf("and Minh?", "how far is it from there?", "book a bike there", "when?", "mấy giờ?", "the cheaper one", "chỗ đó ở đâu", "what about the other one", "còn Lan thì sao", "who is she", "open that", "call her")) assertTrue(s, Refer.leans(s))
        for (s in listOf("why is the sky blue?", "is there a pharmacy in Hanoi", "what time is it in Tokyo", "how long does it take to boil an egg", "photos that I took yesterday", "thanks", "ngày kia có mưa không", "còn bao nhiêu dung lượng trống", "còn mấy ngày nữa là Tết", "find a bike to school on Grab")) assertFalse(s, Refer.leans(s))
    }

    @Test fun `the newest turns fit what Gemma can read`() {
        val turns = List(40) { gemini("question $it", "a".repeat(900)) }
        val said = Refer.situation("and then?", turns, "Monday")
        assertTrue(said.length < 6_000)
        assertTrue("question 39" in said)
        assertFalse("question 3\n" in said)
        assertTrue(said.indexOf("question 38") < said.indexOf("question 39"))
        assertTrue(said.endsWith("Newest message: and then?"))
    }

    private fun read(whole: String, text: String, vararg turns: Turn) = Refer.read("""{"request": ${JSONObject.quote(whole)}}""", text, turns.toList(), Agenda::asks)

    @Test fun `what only the phone knows stays there`() {
        val calendar = did("what's on my calendar today", "Answer: 09:00 to 10:00: Dentist, at 12 Lê Lợi")
        val r = read("Book a bike to 12 Lê Lợi on Grab", "book a bike there on Grab", calendar)
        assertTrue(r.local)
        assertTrue(r.phone)
        assertFalse(r.sure)
        // The user's own words for it are private too, because the question was.
        assertTrue(read("How far is my calendar", "how far is it", calendar).local)
        // A request that came from such an answer hands it on.
        assertTrue(read("Book a car to 12 Lê Lợi on Grab", "a car instead", did("Book a bike to 12 Lê Lợi on Grab", "Ready: GrabBike", "Grab", local = true)).local)
    }

    @Test fun `a name that is a common word too stays there`() {
        for ((answer, whole) in listOf("09:00 to 10:00: Meet An, at Long An" to "Book a bike to Long An on Grab", "09:00 to 10:00: Lunch with An" to "Book a bike to An on Grab", "09:00: Long" to "Book a bike to Long on Grab",
            "09:00: Long An" to "Book a bike to long an on Grab", "09:00: Mai" to "Book a bike to Mai on Grab")) {
            val calendar = did("what's on my calendar today", "Answer: $answer")
            // Also when the user, a ride or Gemini said the common word.
            for (turns in listOf(listOf(calendar), listOf(did("get an order, a long one, on Grab", "Ready: x", "Grab"), gemini("an idea for mai?", "an idea for a long day, mai"), calendar))) {
                val r = Refer.read("""{"request": "$whole"}""", "book a bike there on Grab", turns, Agenda::asks)
                assertEquals(whole, r.text)
                assertTrue("$whole after $answer", r.local && r.phone)
            }
            assertTrue(whole, Refer.read("""{"request": "$whole"}""", "book an early bike there mai, not a long one, on Grab", listOf(calendar), Agenda::asks).local)
        }
        // The user's own place, in a request that Google may see.
        assertFalse(read("Car to Long An on Grab", "and a car?", did("bike to Long An on Grab", "Ready: GrabBike to Long An", "Grab")).local)
        // A common word at the start or in the middle is no name.
        assertFalse(read("An early bike to my school on Grab", "and an early one?", did("bike to school on Grab", "Ready: x", "Grab")).local)
    }

    @Test fun `the user's own words for an app may be used again, and what the app said may not`() {
        val ride = did("bike to school on Grab", "Ready: GrabBike to 12 Lê Lợi, 18.000đ.", "Grab")
        val r = read("Car to school on Grab", "and a car?", ride)
        assertFalse(r.local)
        assertTrue(r.phone)
        assertTrue(read("Car to 12 Lê Lợi on Grab", "and a car?", ride).local)
    }

    @Test fun `Gemini's own answers may go back to it`() {
        val r = read("Book a bike to Quán Ăn Ngon on Grab", "book a bike there on Grab", gemini("a good place for dinner?", "Try **Quán Ăn Ngon**, 18 Phan Bội Châu."))
        assertFalse(r.local)
        assertFalse(r.phone)
    }

    @Test fun `without anything new the user's own words count`() {
        for (answer in listOf("", "no", """{"request": ""}""", """{"request": "Is it on?"}""")) {
            val r = Refer.read(answer, "is it on", listOf(saver)) { false }
            assertEquals("is it on", r.text)
            assertTrue(r.sure && !r.local && !r.phone)
        }
    }

    // Sessions

    private val pause = Talks.PAUSE_MS

    @Test fun `a pause begins a new session, and nothing is lost`() {
        val one = Talks().add(gemini("why?", "Because."), 1_000)
        assertEquals(one, one.rested(1_000 + pause))
        val two = one.rested(1_001 + pause)
        assertTrue(two.now.turns.isEmpty())
        assertEquals("why?", two.earlier.single().turns.single().asked)
        assertEquals(two, two.rested(1_002 + 2 * pause).copy(now = two.now))
        // Something still going on belongs to the session that began it.
        val busy = Talks().add(Turn(900, "bike", work = Work("bike")), 1_000)
        assertEquals(busy, busy.rested(1_001 + pause))
    }

    @Test fun `an answer finds its session after the user began another`() {
        val talks = Talks().add(Turn(500, "why?"), 500).fresh().add(Turn(501, "when?"), 501)
        val done = talks.change(500) { it.copy(text = "Because.", done = true) }
        assertEquals("Because.", done.earlier.single().turns.single().text)
        assertEquals("when?", done.now.turns.single().asked)
    }

    @Test fun `an entry of the history leads to its session and takes its turn along`() {
        val talks = Talks().add(Turn(500, "turn it off again", done = true, work = Work("Turn off Battery saver")), 500).fresh().add(Turn(700, "why?", done = true), 700)
        val entry = Entry(510, Work("Turn off Battery saver"))
        assertEquals(500L, talks.turn(entry)?.id)
        val open = talks.open(500, 9_000)
        assertEquals("turn it off again", open.now.turns.single().asked)
        assertEquals(9_000L, open.now.touched)
        assertEquals("why?", open.earlier.single().turns.single().asked)
        assertTrue(talks.remove(500).earlier.isEmpty())
        // One from before there were sessions, or a later one with the same words.
        assertNull(talks.turn(Entry(490, Work("Turn off Battery saver"))))
    }

    @Test fun `sessions are the same after a restart, and the old chat becomes the first`() {
        val talks = Talks().add(Turn(1, "why?", "Because.", done = true), 5).fresh().add(Turn(2, "x", done = true, work = Work("x", outcome = Outcome.Answer("y"), local = true)), 6)
        assertEquals(talks, Talks.of(JSONObject(talks.json().toString())))
        val old = Talks.of(JSONObject("""{"conversation":"c1","turns":[{"id":7,"asked":"why?","text":"Because.","done":true}]}"""))
        assertEquals("c1", old.now.conversation)
        assertEquals(7L, old.now.touched)
        assertNotNull(old.now.turns.single())
    }

    @Test fun `the oldest sessions go first`() {
        var talks = Talks()
        for (i in 1..450L) talks = talks.fresh().add(Turn(i, "q$i", done = true), i)
        assertEquals("q450", talks.now.turns.single().asked)
        assertEquals("q449", talks.earlier.first().turns.single().asked)
        assertTrue(talks.earlier.size < 400)
    }
}
