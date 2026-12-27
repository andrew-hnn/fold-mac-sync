package io.github.andrewhnn.agent.task

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveNoticeTest {
    private val work = Work("cheapest bike to school", "Grab", steps = listOf("Opened Grab", "Reading the rides"))

    @Test fun showsTheNewestStepThenTheOptions() {
        assertEquals(LiveNotice.Words("Working in Grab", "Reading the rides", "cheapest bike to school\nReading the rides", "Working"), LiveNotice.words(work))
        val found = LiveNotice.words(work.copy(options = listOf(Option("Standard Bike", "58,000₫"), Option("Saver Bike", "52,000₫", chosen = true))))
        assertEquals("cheapest bike to school\nReading the rides\n✓ Saver Bike, 52,000₫\n• Standard Bike, 58,000₫", found.more)
        assertEquals("2 found", found.chip)
    }

    @Test fun showsTheStepOfThePlan() {
        val words = LiveNotice.words(work.copy(plan = listOf("Set the destination", "Compare the rides", "Select the ride"), at = 2))
        assertEquals("Step 2 of 3: Compare the rides", words.line)
        assertEquals("2/3", words.chip)
    }

    @Test fun endsWithTheOutcome() {
        val ready = LiveNotice.words(work.copy(outcome = Outcome.HandOff("Ready: Saver Bike.", "Book")))
        assertEquals("Grab: Ready", ready.title)
        assertEquals("Ready: Saver Bike.", ready.more)
    }

    @Test fun showsGeminisAnswerWithoutItsSigns() {
        val answer = work.copy(outcome = Outcome.Answer("**Two** rides:\n* `Bike`\n* Car"))
        assertEquals("Two rides:\n• Bike\n• Car", LiveNotice.words(answer.copy(markdown = true)).line)
        assertEquals("**Two** rides:\n* `Bike`\n* Car", LiveNotice.words(answer).line)
    }

    @Test fun keepsALongListShort() {
        val more = LiveNotice.words(work.copy(options = (1..8).map { Option("Ride $it", chosen = it == 8) })).more.lines()
        assertEquals("✓ Ride 8", more[2])
        assertEquals("and 3 more", more.last())
    }
}
