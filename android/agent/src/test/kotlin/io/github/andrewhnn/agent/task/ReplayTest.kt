package io.github.andrewhnn.agent.task

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayTest {
    private fun node(vararg lines: String, bottom: String = "", app: String = "app"): Node {
        val nodes = lines.mapIndexed { i, t -> Node(app, t.removePrefix("field:"), "", 0, i * 100, 1000, i * 100 + 100, tappable = true, field = t.startsWith("field:")) }
        return Node(app, right = 1000, bottom = 2000, children = nodes + Node(app, bottom, "", 0, 1850, 1000, 1950, tappable = true))
    }

    /** Shows one screen after another: each tap and each typed text moves to the next. */
    private class Fake(private vararg val screens: Node) : Hands {
        var at = 0
        val done = mutableListOf<String>()
        override fun screen() = screens[at].json().toString()
        private fun next(what: String) { done += what; if (at < screens.lastIndex) at++ }
        override fun tap(x: Int, y: Int) = next("tap $y")
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = next("swipe")
        override fun type(x: Int, y: Int, text: String, enter: Boolean): Boolean { next("type $text"); return true }
        override fun key(code: Int) = next("key $code")
        override fun alive() = true
    }

    private fun replay(hands: Fake, vararg acts: Act) = runBlocking { Replay(acts.toList(), "app", hands, {}, kind = Plan.Kind.RIDE, settleMs = 0).run() }

    private fun screen(vararg lines: String, bottom: String = "") = Screen.of(node(*lines, bottom = bottom))
    private val option = Option("Saver Bike", "52,000₫, 3 min", chosen = true)

    @Test fun repeatsTheSteps() {
        val hands = Fake(node("Food", "Bike"), node("field:Where to?", "Recent"), node("Some Place, 2 km"),
            node("Saver Bike, 5 mins, 55.000₫", "Standard Bike, 58.000₫", bottom = "Book"))
        assertEquals(null, replay(hands, Act.Tap("Bike"), Act.Type("Where to?", "some place"), Act.Tap("Some Place, 3 km")))
        assertEquals(listOf("tap 150", "type some place", "tap 50"), hands.done)
    }

    @Test fun findsARowThatLostItsOldPrice() {
        val hands = Fake(node("Saver Bike, 4 mins, 50.000₫", "Saver Car, 104.000₫"), node("Saver Bike, 50.000₫", bottom = "Book"))
        assertEquals(null, replay(hands, Act.Tap("Saver Bike, 3 mins, 52.000₫, 60.000₫")))
        assertEquals(listOf("tap 50"), hands.done)
    }

    @Test fun skipsAnAdvertThatIsGone() {
        val hands = Fake(node("Bike"), node("Ride", bottom = "Book"))
        assertEquals(null, replay(hands, Act.Tap("Dismiss"), Act.Tap("Bike")))
        assertEquals(listOf("tap 50"), hands.done)
    }

    @Test fun neverDoesALastOrForbiddenTap() {
        for (label in listOf("Book", "Add to Basket - 35.000", "Delete")) {
            val hands = Fake(node("Something", label))
            val end = replay(hands, Act.Tap(label)).orEmpty()
            assertTrue(hands.done.isEmpty())
            assertTrue(end, "yours" in end)
        }
    }

    @Test fun stopsWhenALineIsMissingOrUnclear() {
        val missing = replay(Fake(node("Food")), Act.Tap("Bike")).orEmpty()
        assertTrue(missing, "can't find \"Bike\"" in missing)
        val hands = Fake(node("Ride 1, 20.000₫", "Ride 2, 30.000₫"))
        val unclear = replay(hands, Act.Tap("Ride 3, 40.000₫")).orEmpty()
        assertTrue(unclear, "more than one" in unclear)
        assertTrue(hands.done.isEmpty())
        assertTrue(replay(hands) != null)
    }

    @Test fun stopsAtALoginAndInAnotherApp() {
        val login = Fake(node("Enter OTP", "Bike"))
        assertTrue(replay(login, Act.Tap("Bike")) != null)
        val other = Fake(node("Bike", app = "other"))
        assertTrue(replay(other, Act.Down) != null)
        assertTrue(login.done.isEmpty() && other.done.isEmpty())
    }

    @Test fun wordsThePriceDifference() {
        assertEquals(null, Replay.priceChange(option, screen("Saver Bike, 52.000₫")))
        assertEquals("The price changed from 52,000₫ to 45,000₫, 7,000₫ less.", Replay.priceChange(option, screen("Saver Bike, 45.000₫")))
        assertEquals(null, Replay.priceChange(Option("Coffee", "35,000₫"), screen("Coffee", bottom = "Add to Basket - 35.000")))
        assertEquals(null, Replay.priceChange(option, screen("Saver Bike")))
        assertEquals(null, Replay.priceChange(null, screen("Saver Bike, 45.000₫")))
    }
}
