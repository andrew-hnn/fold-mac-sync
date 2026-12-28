package io.github.andrewhnn.agent

import io.github.andrewhnn.agent.task.Option
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Route
import io.github.andrewhnn.agent.task.Work
import io.github.andrewhnn.agent.ui.said
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class EntryTest {
    @Test fun survivesBeingSaved() {
        for (end in listOf(Outcome.Answer("Timer set"), Outcome.HandOff("Ready: x. Tap \"Book\" yourself.", "Book"), Outcome.Question("Which one?"), Outcome.Failed("Stopped."))) {
            val entry = Entry(7, Work("xe máy \"thường\"", "Grab", Route.HIDDEN, listOf("Opened Grab"), listOf("Search", "Choose"), 1, listOf(Option("GrabBike", "18.000đ", true)), end, trail = "ab12"))
            assertEquals(entry, Entry.of(JSONObject(entry.json().toString())))
        }
    }

    @Test fun showsOnlyWhatTheUserNeeds() {
        assertEquals("GrabBike, 18,000₫.", Outcome.of("Ready: GrabBike, 18,000₫. Tap \"Book\" yourself.").said())
        assertEquals("Which school?", Outcome.of("I need you: Which school?").said())
        assertEquals("You wake up at 6.", Outcome.Answer("Done: You wake up at 6.").said())
        // What follows the button, such as a changed price, still shows.
        assertEquals("GrabBike.\nThe price is 20.000đ now.", Outcome.HandOff("Ready: GrabBike. Tap \"Book\" yourself.\nThe price is 20.000đ now.").said())
    }

    @Test fun watchingIsNotAFailure() = assertEquals(Outcome.Answer("Watching Grab for you."), Outcome.of("Watching Grab for you."))
}
