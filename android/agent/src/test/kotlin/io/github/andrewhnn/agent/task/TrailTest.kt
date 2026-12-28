package io.github.andrewhnn.agent.task

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailTest {
    private val mark = { words: String -> "m" + words.hashCode() }

    private fun page(vararg lines: String) = Node("app", right = 1000, bottom = 2000, children = lines.mapIndexed { i, t ->
        Node("app", t.removePrefix("field:").removePrefix("text:"), if (t.startsWith("field:")) "search_field" else "", 0, i * 100, 1000, i * 100 + 100, tappable = !t.startsWith("text:"), field = t.startsWith("field:"))
    })

    /** An app with pages that open each other. [links] is the page behind a line, by the start of its words. */
    private class App(private val pages: Map<String, Node>, private val links: Map<String, String>) : Hands {
        val open = mutableListOf("home")
        val taps = mutableListOf<String>()
        override val hidden = true
        override fun screen() = pages.getValue(open.last()).json().toString()
        override fun tap(x: Int, y: Int) {
            val label = pages.getValue(open.last()).children.first { y in it.top until it.bottom }.text
            taps += label
            links.entries.firstOrNull { label.startsWith(it.key) }?.let { open += it.value }
        }
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) { pages["${open.last()} below"]?.let { if (y2 < y1) open[open.lastIndex] = "${open.last()} below" } }
        override fun type(x: Int, y: Int, text: String, enter: Boolean) = true.also { taps += "type $text"; open += "results" }
        override fun key(code: Int) { if (open.size > 1) open.removeAt(open.lastIndex) }
        override fun alive() = true
    }

    /** Opens the first line that has one of [ways], and reads the answer off a line with "Total". Counts what it is asked. */
    private class Model(private vararg val ways: String) : Ask {
        var led = 0
        var read = 0
        override fun invoke(rules: String, situation: String, shape: String): String {
            val lines = situation.lines()
            if ("find the lines of a page" in rules) {
                read++
                val id = lines.firstOrNull { it.startsWith("L") && "Total" in it }?.drop(1)?.substringBefore(":")
                return "{\"ids\":[${id.orEmpty()}],\"match\":\"${if (id == null) "different" else "same"}\"}"
            }
            led++
            val id = ways.firstNotNullOfOrNull { way -> lines.firstOrNull { it.startsWith("[") && way in it } }?.drop(1)?.substringBefore("]")
            return "{\"id\":${id ?: 0},\"leads\":\"${if (id == null) "no" else "yes"}\"}"
        }
    }

    private fun lookup(goal: String = "how much did I spend") = Plan(Plan.Kind.LOOKUP, goal).also { it.filled = JSONObject("""{"thing":"spend"}""") }
    private fun run(app: App, model: Model, before: List<Step> = emptyList(), plan: Plan = lookup()): Triple<String, Walk, List<Step>?> {
        val walk = Walk(plan, model, {}, trail = Trail(before, mark), settleMs = 320)
        val end = runBlocking { walk.run("app", app) }
        return Triple(end, walk, walk.trail.after(end, walk.lost))
    }

    private val home = page("Offers", "Account", "Help", "Inbox")
    private val account = page("Profile picture", "Statements, 3 new", "Language", "Terms")
    private val statements = page("text:This year", "text:Total 120 paid", "Export list")
    private val links = mapOf("Account" to "account", "Statements" to "statements", "Offers" to "offers", "Inbox" to "offers")
    private val pages = mapOf("home" to home, "account" to account, "statements" to statements, "offers" to page("Deal one", "Deal two", "Deal three"))

    @Test fun goesTheSameWayWithoutAsking() {
        val first = Model("Account", "Statements")
        val (end, _, steps) = run(App(pages, links), first)
        assertEquals("Answer: Total 120 paid", end)
        assertEquals(2, steps!!.size)
        // The page before the last was asked for the answer too, and the last one twice, because it could go on below.
        assertEquals(listOf(2, 3), listOf(first.led, first.read))
        // The number beside the name may change, and the answer is read again.
        val again = Model()
        val app = App(pages + ("account" to page("Profile picture", "Statements, 7 new", "Language", "Terms")) + ("statements" to page("text:This year", "text:Total 95 paid", "Export list")), links)
        val (now, walk, same) = run(app, again, steps)
        assertEquals("Answer: Total 95 paid", now)
        assertEquals(listOf("Account", "Statements, 7 new"), app.taps)
        assertEquals(listOf(0, 2), listOf(again.led, again.read))
        assertTrue(walk.trail.used)
        assertEquals(steps, same)
    }

    @Test fun asksOnlyWhereThePageHasChanged() {
        val steps = run(App(pages, links), Model("Account", "Statements")).third!!
        val changed = page("Profile picture", "Spending", "Language", "Terms")
        val model = Model("Spending")
        val app = App(pages + ("account" to changed), links + ("Spending" to "statements"))
        val (end, _, repaired) = run(app, model, steps)
        assertEquals("Answer: Total 120 paid", end)
        assertEquals(listOf("Account", "Spending"), app.taps)
        assertEquals(1, model.led)
        // From now on it goes the new way.
        val next = Model()
        assertEquals("Answer: Total 120 paid", run(App(pages + ("account" to changed), links + ("Spending" to "statements")), next, repaired!!).first)
        assertEquals(0, next.led)
    }

    @Test fun goesOnAfterAPageThatIsGone() {
        val steps = run(App(pages, links), Model("Account", "Statements")).third!!
        // The first page now has what used to stand one page further.
        val app = App(pages + ("home" to page("Offers", "Statements, 3 new", "Help", "Inbox")), links)
        val model = Model()
        assertEquals("Answer: Total 120 paid", run(app, model, steps).first)
        assertEquals(listOf("Statements, 3 new"), app.taps)
    }

    @Test fun forgetsWrongTurns() {
        val app = App(pages, links)
        val (end, _, steps) = run(app, Model("Offers", "Account", "Statements"))
        assertEquals("Answer: Total 120 paid", end)
        assertEquals("Offers", app.taps.first())
        assertEquals(listOf("account", "statements").map(mark), steps!!.map { it.name })
    }

    @Test fun forgetsAWayThatLeadsNowhere() {
        val steps = run(App(pages, links), Model("Account", "Statements")).third!!
        val (end, walk, after) = run(App(pages + ("statements" to page("text:Nothing here", "Export list", "Print it")), links), Model(), steps)
        assertTrue(end, end.startsWith("I need you: "))
        assertTrue(walk.lost)
        assertEquals(emptyList<Step>(), after)
        // Something else went wrong, which says nothing about the way.
        assertEquals(null, walk.trail.after("Stopped, because another app came to the front.", false))
        assertEquals(null, Trail().after("I got stuck: x.", true))
    }

    @Test fun takesNoneOfTwoAlike() {
        val step = Trail.of(listOf(Act.Tap("Order 12, on its way")), mark)
        fun next(vararg lines: String) = Trail(step, mark).next(Screen.of(page(*lines)).items)?.first?.label
        assertEquals("Order 12, on its way", next("Order 12, on its way", "Help"))
        // Another number in the name is another thing.
        assertEquals(null, next("Order 13, on its way", "Help"))
        assertEquals(null, next("Order 12, delivered", "Help"))
        assertEquals(null, next("Order 12, on its way", "Order 12, on its way"))
    }

    @Test fun scrollsToWhereTheLineStood() {
        val long = pages + ("home" to page("Offers", "Help", "Inbox", "Rewards")) + ("home below" to page("Partners", "Account", "Settings", "About us"))
        val steps = run(App(long, links), Model("Account", "Statements")).third!!
        assertEquals(1, steps[0].downs)
        val model = Model()
        assertEquals("Answer: Total 120 paid", run(App(long, links), model, steps).first)
        assertEquals(listOf(0, 2), listOf(model.led, model.read))
    }

    @Test fun neverTapsWhatTheGuardStops() {
        for (label in listOf("Delete account", "Pay now", "Turn on alerts")) {
            val app = App(mapOf("home" to page("Offers", label, "Help", "Inbox")), emptyMap())
            val (_, walk, _) = run(app, Model(), Trail.of(listOf(Act.Tap(label)), mark))
            assertFalse(label, label in app.taps)
            assertFalse(label, walk.trail.used)
        }
    }

    @Test fun remembersTheWayIntoARideButNotThePlace() {
        fun screen(vararg lines: String) = Screen.of(page(*lines))
        fun walk(to: String, ask: Ask, before: List<Step> = emptyList()) = Walk(Plan(Plan.Kind.RIDE, "").also { it.filled = JSONObject("""{"destination":"$to","vehicle":"bike"}""") }, ask, {}, trail = Trail(before, mark))
        var name = "home"
        val model = Ask { rules, situation, _ -> if ("kind of page" in rules) "{\"page\":\"$name\"}" else "{\"id\":${situation.lines().first { "Two wheels" in it || "Your trip" in it }.drop(1).substringBefore("]")}}" }
        val first = walk("Some Mall", model)
        assertEquals("tap \"Two wheels\"", first.name(first.choose(screen("Food", "Two wheels", "Mart"))))
        name = "start"
        assertEquals("tap \"Your trip\"", first.name(first.choose(screen("Your trip", "Ride later", "Offers"))))
        assertEquals("tap \"Some Mall, 2 km\"", first.name(first.choose(screen("field:Search", "Some Mall, 2 km"))))
        val steps = first.trail.after("Ready: Bike, to Some Mall. Tap \"Book\" yourself.", false)!!
        assertEquals(listOf("home", "start"), steps.map { it.role })
        assertFalse(steps.any { it.name == mark("some mall") })
        // Another place, the same way, without a question.
        val next = walk("Other Tower", { _, _, _ -> error("no question needed") }, steps)
        assertEquals("tap \"Two wheels\"", next.name(next.choose(screen("Food", "Two wheels", "Mart"))))
        assertEquals("tap \"Your trip\"", next.name(next.choose(screen("Your trip", "Ride later", "Offers"))))
        assertEquals("tap \"Other Tower, 5 km\"", next.name(next.choose(screen("field:Search", "Other Tower, 5 km", "Some Mall, 2 km"))))
    }

    @Test fun learnsTheWayThatGeminiFound() {
        val acts = listOf(Act.Tap("Close"), Act.Tap("Offers"), Act.Back, Act.Tap("Account"), Act.Down, Act.Down, Act.Up, Act.Tap("Statements, 3 new"))
        val steps = Trail.of(acts, mark)
        assertEquals(listOf("account" to 0, "statements" to 1).map { (n, d) -> mark(n) to d }, steps.map { it.name to it.downs })
        val app = App(pages + ("account" to page("Profile picture", "Language", "Terms", "Privacy")) + ("account below" to account), links)
        val model = Model()
        assertEquals("Answer: Total 120 paid", run(app, model, steps).first)
        assertEquals(0, model.led)
        assertEquals(1, Trail.of(listOf(Act.Tap("Search"), Act.Type("Search", "spend")), mark).size)
    }

    @Test fun keepsNothingPastADay() {
        for (day in listOf("Friday", "Fri 26", "26 Dec", "Thứ 6", "tomorrow", "9:30 Maths", "26/12")) assertEquals(day, 1, Trail.of(listOf(Act.Tap("Calendar"), Act.Tap(day), Act.Tap("More")), mark).size)
        for (name in listOf("Marketing", "Second floor", "Monitor", "Group 7")) assertEquals(name, 2, Trail.of(listOf(Act.Tap("Calendar"), Act.Tap(name)), mark).size)
    }

    @Test fun oneWayForRequestsThatMeanTheSame() {
        fun key(goal: String, kind: Plan.Kind = Plan.Kind.LOOKUP) = Trail.key(kind, goal, "app", "School")
        assertEquals(1, listOf("what's my schedule tomorrow in School", "show my schedule on Friday in School", "check my schedule in School").map { key(it) }.toSet().size)
        assertEquals(key("my schedule in School"), key("my schedule in School", Plan.Kind.OTHER))
        assertTrue(key("what's my schedule in School") != key("what's my balance in School"))
        assertEquals(Trail.key(Plan.Kind.RIDE, "a bike to A", "app", "X", "bike"), Trail.key(Plan.Kind.RIDE, "đặt xe đến B", "app", "X"))
        assertTrue(Trail.key(Plan.Kind.RIDE, "a car to A", "app", "X", "car") != Trail.key(Plan.Kind.RIDE, "a bike to A", "app", "X", "bike"))
    }

    @Test fun survivesBeingSaved() {
        val steps = listOf(Step("a", "b", "home", 0), Step("c", "d", "", 2))
        assertEquals(steps, Step.all(JSONArray(steps.map { it.json() }).toString()))
        assertEquals(emptyList<Step>(), Step.all("broken"))
    }

    @Test fun skipsTheSearchThatFoundNothing() {
        val nothing = page("field:big spend", "text:No results", "text:Try other words", "Help", "Back to home")
        val found = page("field:spend", "Statements, 3 new", "Help", "Feedback", "Tips")
        /** Finds something only for the short search. */
        class Searching : Hands by App(emptyMap(), emptyMap()) {
            val typed = mutableListOf<String>()
            var now = page("field:Search", "Offers", "Help", "Inbox", "About")
            override val hidden = true
            override fun screen() = now.json().toString()
            override fun tap(x: Int, y: Int) { if (now.children.first { y in it.top until it.bottom }.text.startsWith("Statements")) now = statements }
            override fun type(x: Int, y: Int, text: String, enter: Boolean): Boolean { typed += text; now = if (text == "spend") found else nothing; return true }
        }
        fun go(before: List<Step>, ask: Ask): Triple<String, List<String>, List<Step>?> {
            val hands = Searching()
            val plan = Plan(Plan.Kind.LOOKUP, "how big spend").also { it.filled = JSONObject("""{"thing":"big spend"}""") }
            val walk = Walk(plan, ask, {}, trail = Trail(before, mark), settleMs = 320)
            val end = runBlocking { walk.run("app", hands) }
            return Triple(end, hands.typed, walk.trail.after(end, walk.lost))
        }
        val (end, typed, steps) = go(emptyList(), Model("Statements"))
        assertEquals("Answer: Total 120 paid", end)
        assertEquals(listOf("big spend", "spend"), typed)
        assertEquals(listOf(mark("search") to 1, mark("statements") to -1), steps!!.map { it.name to it.query })
        val model = Model()
        assertEquals(Triple("Answer: Total 120 paid", listOf("spend"), steps), go(steps, model))
        assertEquals(0, model.led)
    }

    @Test fun understandsTheSameRequestWithoutReadingItAgain() {
        val goal = "What Android version does my phone have, today"
        fun plan(form: String, kind: Plan.Kind = Plan.Kind.LOOKUP) = Plan(kind, goal).also { it.filled = JSONObject(form) }
        val first = plan("""{"thing":"android version","wanted":"","day":"today","details":["my phone","made up"]}""")
        val saved = Reading.of(first, goal)!!
        // No word of the request is kept.
        assertFalse(saved.toString(), listOf("android", "phone", "today").any { saved.toString().contains(it, ignoreCase = true) })
        val again = Reading.plan(goal, JSONObject(saved.toString()))!!
        assertEquals(Plan.Kind.LOOKUP, again.kind)
        assertEquals(first.wish.thing.lowercase(), again.wish.thing.lowercase())
        assertEquals(first.wish.details, again.wish.details)
        // Words in another order can't be found again, and a ride has its own reading.
        assertEquals(null, Reading.of(plan("""{"thing":"version android"}"""), goal))
        assertEquals(null, Reading.of(plan("""{"destination":"phone"}""", Plan.Kind.RIDE), goal))
        assertEquals(null, Reading.plan("short", saved))
        // One that names nothing is read again.
        assertEquals(null, Reading.of(plan("""{"details":[]}"""), goal)?.let { Reading.plan(goal, it) })
    }

    /** What is kept after opening [labels] for [goal]. */
    private fun keeps(vararg labels: String, goal: String = "", role: String = "") = Trail(mark = mark, goal = goal).let { t -> labels.forEach { t.took(it, role) }; t.after("Answer: x", false)?.size ?: 0 }
    private fun follows(kept: String, shown: String): Boolean {
        val steps = Trail(mark = mark).let { it.took(kept); it.after("Answer: x", false)!! }
        return Trail(steps, mark).next(listOf(Screen.Item(1, shown, 1, 1, field = false, on = false, icon = false))) != null
    }

    @Test fun keepsOnlyLinesThatStayTheSame() {
        // A day, a price, a number alone, and words that belong to whatever stands above them.
        for (line in listOf("12", "May 12", "12 May", "Bún chả, 45.000đ", "See all", "Xem tất cả", "Next", "Edit")) assertEquals(line, 1, keeps("Account", line, "Terms"))
        assertEquals(2, keeps("Account", "Maybe later list"))
        assertEquals(0, keeps("12 Main Street, District 1", role = "home"))
    }

    @Test fun looksUpTheNewestEachTime() {
        assertEquals(1, keeps("Orders", "Shoes from the market", goal = "what is my latest order"))
        assertEquals(1, keeps("Orders", "Order 12, shoes", "Receipt", goal = "đơn hàng mới nhất của tôi"))
        assertEquals(2, keeps("Orders", "Shoes from the market", goal = "what is in my shoes order"))
        assertEquals(1, Trail.of(listOf(Act.Tap("Orders"), Act.Tap("Shoes")), mark, "my last order").size)
    }

    @Test fun takesNoLineWithAnotherNumberInItsName() {
        assertFalse(follows("Phone 128GB, black", "Phone 256GB, black"))
        assertFalse(follows("Lan, 0901234567", "Lan, 0907654321"))
        assertTrue(follows("Battery 76%", "Battery 12%"))
        assertTrue(follows("Statements, 3 new", "Statements, 7 new"))
    }

    @Test fun keepsTheWholeWayAfterAShortcut() {
        val steps = Trail(mark = mark).let { it.took("Account"); it.took("Statements"); it.after("Answer: x", false)!! }
        // The app was on the page already, or halfway there.
        assertEquals(null, Trail(steps, mark).after("Answer: x", false))
        assertEquals(null, Trail(steps, mark).also { it.took("Statements") }.after("Answer: x", false))
        // A line that led nowhere is really gone.
        assertEquals(1, Trail(steps, mark).also { it.took("Account"); it.dead("Account"); it.took("Statements") }.after("Answer: x", false)!!.size)
    }

    @Test fun forgetsAWayThatDidNotEndWell() {
        val steps = Trail(mark = mark).let { it.took("Account"); it.after("Answer: x", false)!! }
        assertEquals(emptyList<Step>(), Trail(steps, mark).after("Answer: The page doesn't say.", true))
        assertEquals(emptyList<Step>(), Trail(steps, mark).also { it.out() }.after("Stopped, because another app came to the front.", false))
        // Not a find, but no proof against the old way either.
        assertEquals(null, Trail(steps, mark).also { it.took("Help") }.after("Answer: The page doesn't say.", false))
        assertEquals(null, Trail(mark = mark).after("Answer: The page doesn't say.", true))
    }

    @Test fun doesNotOfferTheRefusedLineAgain() {
        val steps = run(App(pages, links), Model("Account", "Statements")).third!!
        val other = pages + ("account" to page("Profile picture", "Statements, 3 new", "Spending", "Terms")) + ("spending" to statements)
        val app = App(other, links + ("Spending" to "spending"))
        val walk = Walk(lookup(), Model("Account", "Statements", "Spending"), {}, trail = Trail(emptyList(), mark, listOf(steps.last())), settleMs = 320)
        assertEquals("Answer: Total 120 paid", runBlocking { walk.run("app", app) })
        assertEquals(listOf("Account", "Spending"), app.taps)
    }

    @Test fun leavesTheLastButtonToTheUser() {
        val steps = Trail(mark = mark).let { it.took("Account"); it.took("Pay now"); it.after("Answer: x", false)!! }
        val app = App(pages + ("account" to page("Pay now", "Profile picture", "Language", "Terms")), links)
        val (end, _, _) = run(app, Model(), steps, Plan(Plan.Kind.OTHER, "open my statements").also { it.filled = JSONObject("""{"thing":"statements"}""") })
        assertFalse(app.taps.toString(), "Pay now" in app.taps)
        assertFalse(end, "Pay now" in end)
    }

    @Test fun passesAPopUpThatIsGoneWithoutAsking() {
        val steps = Trail(mark = mark).let { it.took("Close the tour"); it.took("Account"); it.took("Statements, 3 new"); it.after("Answer: x", false)!! }
        val model = Model()
        val app = App(pages, links)
        val (end, _, _) = run(app, model, steps)
        assertEquals("Answer: Total 120 paid", end)
        assertEquals(listOf("Account", "Statements, 3 new"), app.taps)
        assertEquals(0, model.led)
    }

    @Test fun tellsWordsApartByTheirAccents() {
        fun key(goal: String) = Trail.key(Plan.Kind.LOOKUP, goal, "app", "X")
        assertTrue(key("danh sách bạn") != key("danh sách bán"))
        // The same letters, written in two ways.
        assertEquals(key("danh sách bạn"), key(java.text.Normalizer.normalize("danh sách bạn", java.text.Normalizer.Form.NFD)))
    }

    @Test fun readsDamagedSteps() {
        assertEquals(10, Step.all("""[{"name":"a","line":"b","downs":99999}]""").single().downs)
        assertEquals(0, Step.all("""[{"name":"a","line":"b","downs":-5}]""").single().downs)
    }

    @Test fun remembersOnlyWhatGeminiGotSomewhereWith() {
        val tools = PhoneTools("app", App(pages, links), "how much did I spend") {}
        tools.call("classify", JSONObject("""{"kind":"lookup"}"""))
        val first = tools.call("fill_in", JSONObject().put("form", """{"thing":"spend"}"""))
        fun id(page: String, label: String) = page.lines().first { label in it }.substringAfter("[").substringBefore("]").toInt()
        fun tap(page: String, label: String) = tools.call("tap", JSONObject().put("id", id(page, label)))
        // Neither does anything.
        val same = tap(first, "Help")
        tools.call("back", JSONObject())
        val account = tap(same, "Account")
        tap(account, "Statements")
        assertEquals(listOf(Act.Tap("Account"), Act.Tap("Statements, 3 new")), tools.way)
    }
}
