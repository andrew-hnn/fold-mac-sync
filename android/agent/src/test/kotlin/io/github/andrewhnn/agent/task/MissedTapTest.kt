package io.github.andrewhnn.agent.task

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class MissedTapTest {
    private fun page(vararg lines: String) = Node("app", right = 1000, bottom = 2000, children = lines.mapIndexed { i, t -> Node("app", t, "", 0, i * 100, 1000, i * 100 + 100, tappable = true) })

    @Test fun doesNotCountATapOnALineThatIsGone() = runBlocking {
        var reads = 0
        var taps = 0
        // The line is gone when it is about to be tapped, and back at the next look. After the tap the test ends.
        val hands = object : Hands {
            override fun screen() = (if (++reads == 2) page("Loading more", "Help") else page("Some Mall", "Another place", "Help")).json().toString()
            override fun tap(x: Int, y: Int) { taps++ }
            override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) {}
            override fun type(x: Int, y: Int, text: String, enter: Boolean) = false
            override fun key(code: Int) {}
            override fun alive() = taps == 0
        }
        val plan = Plan(Plan.Kind.RIDE, "").also { it.filled = JSONObject("""{"destination":"Some Mall","vehicle":"bike"}""") }
        val walk = Walk(plan, { _, _, _ -> error("no question needed") }, {})
        walk.run("app", hands)
        assertEquals(1, taps)
        assertEquals(listOf<Act>(Act.Tap("Some Mall")), walk.acts)
    }

    @Test fun looksAgainBeforeItTaps() {
        var taps = 0
        fun hands(vararg lines: String) = object : Hands {
            override fun screen() = page(*lines).json().toString()
            override fun tap(x: Int, y: Int) { taps++ }
            override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) {}
            override fun type(x: Int, y: Int, text: String, enter: Boolean) = false
            override fun key(code: Int) {}
            override fun alive() = true
        }
        val button = hands("Help", "Confirm pickup").read().items.last()
        fun touch(on: Hands) = on.touch(button, "app") { i, s -> Guard.taps(i, s, Plan.Kind.RIDE) }
        assertEquals(true, touch(hands("Help", "Confirm pickup")))
        // With a price on the page, the same button books.
        assertEquals(false, touch(hands("Bike 25.000đ", "Confirm pickup")))
        assertEquals(false, touch(hands("Finding a driver", "Confirm pickup")))
        assertEquals(1, taps)
    }
}
