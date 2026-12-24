package io.github.andrewhnn.agent.task

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class WalkTest {
    private fun screen(vararg lines: String, bottom: String = ""): Screen {
        val nodes = lines.mapIndexed { i, t -> Node("app", t.removePrefix("field:").removePrefix("on:"), "", 0, i * 100, 1000, i * 100 + 100, tappable = true, field = t.startsWith("field:"), on = t.startsWith("on:")) }
        return Screen.of(Node("app", right = 1000, bottom = 2000, children = nodes + Node("app", bottom, "", 0, 1850, 1000, 1950, tappable = true)))
    }

    /** A model that names [page] and answers each question with the line that contains the words given for it, or 0. */
    private fun model(page: () -> String, vararg answers: Pair<String, String>) = { rules: String, situation: String ->
        if ("kind of page" in rules) "{\"page\":\"${page()}\"}"
        else {
            val words = answers.firstOrNull { it.first in situation.substringAfterLast("\n\n") }?.second?.split("|").orEmpty()
            val ids = situation.lines().filter { l -> words.any { it in l } && l.startsWith("[") }.map { it.substringAfter("[").substringBefore("]") }
            if ("ids" in rules) "{\"ids\":$ids}" else "{\"id\":${ids.firstOrNull() ?: 0}}"
        }
    }

    private fun plan(kind: Plan.Kind, goal: String, form: String) = Plan(kind, goal).also { it.filled = JSONObject(form) }
    private val list = screen("Saver Bike, 3 mins, 52.000₫, 60.000₫", "Standard Bike, 3 mins, 58.000₫", "Saver Car, 104.000₫", bottom = "Book")

    @Test fun takesTheCheapestBike() {
        var page = "home"
        val walk = Walk(plan(Plan.Kind.RIDE, "rẻ nhất", """{"destination":"trường","vehicle":"bike","tier":"cheapest"}"""),
            model({ page }, "opens the service" to "Bike", "enters the place" to "Where to", "saved places" to "Saved", "are motorbike rides" to "Bike"), {})
        assertEquals("tap \"Bike\"", walk.name(walk.choose(screen("Food", "Bike", "Car"))))
        page = "start"
        assertEquals("tap \"Where to?\"", walk.name(walk.choose(screen("Where to?", "Ride later"))))
        page = "places"
        assertEquals("tap \"Saved\"", walk.name(walk.choose(screen("field:Where to?", "Recent", "Saved", "Some University"))))
        assertEquals("tap \"Trường, 1 Some street\"", walk.name(walk.choose(screen("field:Where to?", "Nhà, 2 Other street", "Trường, 1 Some street"))))
        assertEquals("tap \"${list.items[0].label}\"", walk.name(walk.choose(list)))
        assertEquals(Walk.Move.End("Ready: Saver Bike, to trường, 52,000₫, 3 min. Tap \"Book\" yourself."), walk.choose(list))
    }

    @Test fun asksWhenThePlaceIsUnclear() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"trường"}"""), model({ "places" }), {})
        assertEquals(true, walk.name(walk.choose(screen("field:Where to?", "University A", "University B"))) == "end")
    }

    @Test fun handsOverOnlyTheSelectedRide() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x","tier":"cheapest"}"""), model({ "" }, "are motorbike rides" to "Bike"), {})
        val other = screen("Saver Bike, 52.000₫", "on:Standard Bike, 58.000₫", bottom = "Book")
        assertEquals("tap \"Saver Bike, 52.000₫\"", walk.name(walk.choose(other)))
        assertEquals("tap \"Saver Bike, 52.000₫\"", walk.name(walk.choose(other)))
        assertEquals(true, (walk.choose(other) as? Walk.Move.End)?.message?.startsWith("I got stuck"))
        assertEquals(true, (walk.choose(screen("on:Saver Bike, 52.000₫", "Standard Bike, 58.000₫", bottom = "Book")) as? Walk.Move.End)?.message?.startsWith("Ready: Saver Bike"))
    }

    @Test fun findsPremiumInsideTheStandardRide() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x","vehicle":"bike","tier":"premium"}"""),
            model({ "" }, "are motorbike rides" to "Bike", "standard, ordinary" to "Standard", "switches the chosen" to "Plus"), {})
        assertEquals("tap \"${list.items[1].label}\"", walk.name(walk.choose(list)))
        assertEquals("tap \"Plus\"", walk.name(walk.choose(screen("Standard Bike, 3 mins, 58.000₫", "Plus", "Premium Car, 194.000₫", bottom = "Book"))))
        assertEquals(Walk.Move.End("Ready: Standard Bike plus, to x, 69,000₫, 3 min. Tap \"Book\" yourself."),
            walk.choose(screen("Standard Bike, 3 mins, 69.000₫", "Plus", bottom = "Book")))
    }

    @Test fun followsItsOwnSteps() {
        var next = "1"
        val form = """{"outcome":"the app can be installed","steps":["Open the charts","Open the first app","Install it"]}"""
        val answer = model({ "" }, "Open the charts" to "Top charts", "Open the first app" to "1, Some App", "Install it" to "Install")
        val walk = Walk(plan(Plan.Kind.OTHER, "", form), { r, s -> if ("comes next" in r) "{\"next\":\"$next\"}" else answer(r, s) }, {})
        fun store(vararg lines: String) = Screen.of(Node("com.android.vending", right = 1000, bottom = 2000, children =
            lines.mapIndexed { i, t -> Node("com.android.vending", t, "", 0, i * 100, 1000, i * 100 + 100, tappable = true) }))
        assertEquals("tap \"Top charts\"", walk.name(walk.choose(store("For you", "Top charts"))))
        next = "3" // skips ahead, but the second step is still to do
        assertEquals("tap \"1, Some App\"", walk.name(walk.choose(store("1, Some App", "2, Other App"))))
        assertEquals(Walk.Move.End("Ready: Some App. Tap \"Install\" yourself."), walk.choose(store("Some App", "Install", "About this app")))
    }

    @Test fun leavesInstallingAndBuyingToTheUser() {
        val lines = listOf("Install", "Cài đặt", "25.000₫", "₫25,000", "1-tap buy", "Mua", "Pre-register", "1, Some App, 4.5", "Top charts")
        val store = Screen.of(Node("com.android.vending", right = 1000, bottom = 2000, children = lines.mapIndexed { i, t -> Node("com.android.vending", t, "", 0, i * 100, 1000, i * 100 + 100, tappable = true) }))
        assertEquals(lines.take(7), store.items.filter { Guard.last(it, store) }.map { it.label })
    }

    @Test fun ordersWithinTheLimit() {
        var page = "search"
        val walk = Walk(plan(Plan.Kind.ORDER, "dưới 40k", """{"item":"cà phê sữa đá","options":["ít đá"]}"""),
            model({ page }, "or the shop that sells it" to "Cà phê sữa đá", "selects" to "Ít đá"), {})
        assertEquals("type \"cà phê sữa đá\"", walk.name(walk.choose(screen("field:Search", "Near me"))))
        page = "list"
        assertEquals("tap \"Cà phê sữa đá, 35.000₫, 25 mins\"", walk.name(walk.choose(screen("Cà phê sữa đá đặc biệt, 47.000₫", "Cà phê sữa đá, 35.000₫, 25 mins"))))
        assertEquals("tap \"Ít đá\"", walk.name(walk.choose(screen("Ít đá", "Nhiều đá", bottom = "Add to Basket - 35.000"))))
        assertEquals(Walk.Move.End("Ready: Cà phê sữa đá, 35,000₫, 25 min. Tap \"Add to Basket - 35.000\" yourself."), walk.choose(screen("Ít đá", bottom = "Add to Basket - 35.000")))
    }
}
