package io.github.andrewhnn.agent.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FunctionMatchTest {
    private val offers = listOf("findAlarms", "createAlarm", "updateAlarm", "findTimers", "createTimer", "findFiles", "createNote", "findNotes", "findPersons", "makeCall", "showAlarm")
        .map { Offer(Fn("app", "x#A_$it"), Level.READ, "", false) }

    private fun choose(goal: String, named: Boolean = false, trust: (Fn) -> Double = { FunctionMatch.trust(it, 0, 0) }) = when (val c = FunctionMatch.choose(goal, offers, named, trust)) {
        is FunctionMatch.Choice.Use -> c.offer.function.name
        is FunctionMatch.Choice.Ask -> "ask"
        FunctionMatch.Choice.Screen -> "screen"
    }

    @Test fun usesAProvenFunctionThatFits() {
        for (goal in listOf("What's my next alarm?", "Báo thức tiếp theo của tôi là mấy giờ?", "My alarms")) assertEquals(goal, "findAlarms", choose(goal))
        assertEquals("findFiles", choose("Find the pdf files about the lease"))
    }

    @Test fun asksWhenItIsUnsure() {
        // Never tried on the phone, two things at once, and a word that the names don't have.
        assertEquals("ask", choose("Create a note that says milk"))
        assertEquals("ask", choose("Find my alarms and then turn them off"))
        assertEquals("ask", choose("How late do I get up?", named = true))
        assertEquals("ask", choose("Delete my alarm"))
    }

    @Test fun leavesTheRestToTheScreen() {
        for (goal in listOf("Đặt xe máy đến trường trên Grab", "How much storage is left?", "Order a coffee")) assertEquals(goal, "screen", choose(goal))
    }

    @Test fun learnsWhatWorks() {
        val note = offers.first { it.function.name == "createNote" }.function
        assertEquals("createNote", choose("Create a note that says milk") { if (it == note) FunctionMatch.trust(it, 4, 0) else 0.5 })
        val alarms = offers[0].function
        assertTrue(FunctionMatch.trust(alarms, 0, 1) < 0.75)
        assertEquals("ask", choose("What's my next alarm?") { if (it == alarms) FunctionMatch.trust(it, 0, 1) else 0.6 })
    }
}
