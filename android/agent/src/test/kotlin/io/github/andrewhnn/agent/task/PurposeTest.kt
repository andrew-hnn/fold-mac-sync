package io.github.andrewhnn.agent.task

import org.junit.Assert.assertEquals
import org.junit.Test

class PurposeTest {
    private val apps = listOf("Grab", "Xanh SM", "be", "ShopeeFood", "Gmail", "Email", "Photos", "Settings")
    private fun of(goal: String) = Purpose.of(goal, apps)?.let { "${it.first} ${it.second}" }

    @Test fun offersTheAppsThatFit() {
        for (goal in listOf("book a bike", "book a bike to school", "get me a taxi", "đặt xe về nhà", "đặt xe máy", "I need a car")) assertEquals(goal, "RIDE [Grab, Xanh SM, be]", of(goal))
        for (goal in listOf("order a milk tea", "đặt trà sữa ít đường", "gọi cho mình một tô phở", "order mì xào")) assertEquals(goal, "FOOD [Grab, be, ShopeeFood]", of(goal))
        for (goal in listOf("search my mails from yesterday", "find my email about the exam", "tìm thư của trường hôm qua")) assertEquals(goal, "MAIL [Gmail, Email]", of(goal))
    }

    @Test fun takesTheAppThatIsNamed() {
        for (goal in listOf("book a grab bike", "đặt GrabBike về nhà", "book a bike on be", "find mails from yesterday in Gmail", "search in emails from yesterday", "đặt trà sữa trên ShopeeFood")) assertEquals(goal, null, of(goal))
    }

    @Test fun leavesOtherRequestsAlone() {
        for (goal in listOf("buy a bike charger", "why is the sky blue", "book a table for dinner", "call mum", "open Settings", "send an email to Minh")) assertEquals(goal, null, of(goal))
        assertEquals(null, Purpose.of("book a bike", listOf("Settings")))
    }

    @Test fun writesTheChoiceIntoTheRequest() {
        assertEquals("book a bike on Grab", Purpose.on("book a bike?", "Grab"))
        assertEquals("đặt xe về nhà trên be", Purpose.on("đặt xe về nhà", "be"))
        for ((goal, app) in listOf("book a bike" to "be", "tìm thư hôm qua" to "Email", "my mails from yesterday" to "Gmail")) assertEquals(goal, null, of(Purpose.on(goal, app)))
    }
}
