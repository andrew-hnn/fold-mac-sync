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
    private fun model(page: () -> String, vararg answers: Pair<String, String>) = Ask { rules, situation, shape ->
        if ("kind of page" in rules) "{\"page\":\"${page()}\"}"
        else {
            val words = answers.firstOrNull { it.first in situation.substringAfterLast("\n\n") }?.second?.split("|").orEmpty()
            val ids = situation.lines().filter { l -> words.any { it in l } && l.startsWith("[") }.map { it.substringAfter("[").substringBefore("]") }
            if ("ids" in rules) "{\"ids\":$ids}" else "{\"id\":${ids.firstOrNull() ?: 0},\"leads\":\"${if (ids.isEmpty()) "no" else "yes"}\"}"
        }
    }

    private fun plan(kind: Plan.Kind, goal: String, form: String) = Plan(kind, goal).also { it.filled = JSONObject(form) }
    private val list = screen("Saver Bike, 3 mins, 52.000₫, 60.000₫", "Standard Bike, 3 mins, 58.000₫", "Saver Car, 104.000₫", bottom = "Book")

    @Test fun offersOnlyTheLinesOnTheScreen() {
        val style = """"x-guidance":{"whitespace_flexible":false,"key_separator":": ","item_separator":", "}"""
        val shapes = mutableListOf<String>()
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x","vehicle":"bike"}"""), { rules, _, shape -> shapes += shape; if ("kind of page" in rules) "{\"page\":\"home\"}" else "{\"id\":0}" }, {})
        walk.lineOn(screen("Food", "Rides", bottom = "Help"), "Which line opens rides?")
        walk.choose(screen("Food", "Rides", bottom = "Help"))
        assertEquals("""{$style,"type":"object","properties":{"id":{"enum":[0,1,2,3]}},"required":["id"],"additionalProperties":false}""", shapes[0])
        assertEquals("""{$style,"type":"object","properties":{"page":{"enum":["popup","home","start","places","pickup","other"]}},"required":["page"],"additionalProperties":false}""", shapes[1])
        for (kind in Plan.Kind.entries) JSONObject(Plan(kind, "x").shape)
    }

    @Test fun takesTheCheapestBike() {
        var page = "home"
        val walk = Walk(plan(Plan.Kind.RIDE, "rẻ nhất", """{"destination":"trường","vehicle":"bike","tier":"cheapest"}"""),
            model({ page }, "opens the service" to "Bike", "saved places" to "Saved"), {})
        assertEquals("tap \"Bike\"", walk.name(walk.choose(screen("Food", "Bike", "Car"))))
        page = "start"
        assertEquals("tap \"Where to?\"", walk.name(walk.choose(screen("Where to?", "Some University", "Ride later"))))
        page = "places"
        assertEquals("tap \"Saved\"", walk.name(walk.choose(screen("field:Where to?", "Recent", "Saved", "Some University"))))
        assertEquals("tap \"Trường, 1 Some street\"", walk.name(walk.choose(screen("field:Where to?", "Nhà, 2 Other street", "Trường, 1 Some street"))))
        assertEquals("tap \"${list.items[0].label}\"", walk.name(walk.choose(list)))
        assertEquals(Walk.Move.End("Ready: Saver Bike, to Trường, 52,000₫, 3 min. Tap \"Book\" yourself."), walk.choose(list))
    }

    @Test fun knowsTheNextTapWithoutTheModel() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"Some Mall","vehicle":"bike"}"""), { _, _, _ -> error("no question needed") }, {})
        val home = screen("Food", "Bike", "Car")
        assertEquals(true, walk.knows(home))
        assertEquals("tap \"Bike\"", walk.name(walk.choose(home)))
        // The page it just left can still be there.
        assertEquals(false, walk.knows(home))
        assertEquals("tap \"Where to?\"", walk.name(walk.choose(screen("Where to?", "Ride later"))))
        assertEquals("tap \"Some Mall, 1 Some street\"", walk.name(walk.choose(screen("field:Where to?", "Some Mall, 1 Some street"))))
        // All rides have to be there before one is chosen.
        assertEquals(false, walk.knows(list))
    }

    @Test fun asksWhenThePlaceIsUnclear() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"trường"}"""), model({ "places" }), {})
        assertEquals(true, walk.name(walk.choose(screen("field:Where to?", "University A", "University B"))) == "end")
    }

    @Test fun handsOverOnlyTheSelectedRide() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x","tier":"cheapest"}"""), model({ "" }, "are motorbike rides" to "Bike"), {})
        walk.choose(screen("x"))
        val other = screen("Saver Bike, 52.000₫", "on:Standard Bike, 58.000₫", "Saver Car, 104.000₫", bottom = "Book")
        assertEquals("tap \"Saver Bike, 52.000₫\"", walk.name(walk.choose(other)))
        assertEquals("tap \"Saver Bike, 52.000₫\"", walk.name(walk.choose(other)))
        assertEquals(true, (walk.choose(other) as? Walk.Move.End)?.message?.startsWith("I got stuck"))
        assertEquals(true, (walk.choose(screen("on:Saver Bike, 52.000₫", "Standard Bike, 58.000₫", bottom = "Book")) as? Walk.Move.End)?.message?.startsWith("Ready: Saver Bike"))
    }

    @Test fun readsTheWholeListFirst() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x","vehicle":"bike","tier":"cheapest"}"""), model({ "" }), {})
        walk.choose(screen("x"))
        assertEquals(Walk.Move.Scroll, walk.choose(screen("Standard Bike, 58.000₫", bottom = "Book")))
        assertEquals("tap \"Saver Bike, 52.000₫\"", walk.name(walk.choose(screen("Saver Bike, 52.000₫", "Saver Car, 104.000₫", bottom = "Book"))))
    }

    @Test fun keepsWhatItFound() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x","vehicle":"bike","tier":"cheapest"}"""), model({ "" }), {})
        walk.choose(screen("x"))
        walk.choose(list)
        assertEquals(listOf(Option("Saver Bike", "52,000₫, 3 min", true), Option("Standard Bike", "58,000₫, 3 min")), walk.options)
        val end = walk.choose(list) as Walk.Move.End
        assertEquals(Outcome.HandOff(end.message, "Book"), Outcome.of(end.message))
        assertEquals(true, Outcome.of("I need you: Which one?") is Outcome.Question && Outcome.of("I got stuck: x") is Outcome.Failed)
    }

    @Test fun typesIntoTheDestination() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"Some Mall"}"""), model({ "places" }), {})
        val move = walk.choose(screen("field:Tower A", "field:Where to?", "Recent")) as Walk.Move.Type
        assertEquals("Where to?" to "Some Mall", move.item.label to move.text)
        val other = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"Some Mall"}"""), model({ "places" }), {})
        assertEquals("Place B", (other.choose(screen("field:Tower A", "field:Place B")) as Walk.Move.Type).item.label)
    }

    @Test fun looksInsideBeforeItGivesUpOnPremium() {
        // Asked too early, a model takes the nearest thing it sees.
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x","vehicle":"bike","tier":"premium"}"""), model({ "" }, "The user wants" to "Saver"), {})
        walk.choose(screen("x"))
        repeat(2) { assertEquals("tap \"${list.items[1].label}\"", walk.name(walk.choose(list))) }
        assertEquals(true, (walk.choose(list) as Walk.Move.End).message.startsWith("I need you: Which ride"))
    }

    @Test fun neverReordersAndLeavesAdverts() {
        val walk = Walk(plan(Plan.Kind.ORDER, "", """{"item":"cà phê sữa đá"}"""), model({ "food" }), {})
        walk.choose(screen("field:Search"))
        assertEquals("tap \"Cà phê sữa đá, 29.000₫\"", walk.name(walk.choose(screen("Order again: Cà phê sữa đá, 27.000₫", "Cà phê sữa đá, 29.000₫"))))
        val advert = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(Node("app", "Dismiss", "", 0, 1850, 450, 1950, tappable = true), Node("app", "Đặt ngay!", "", 550, 1850, 1000, 1950, tappable = true))))
        assertEquals(listOf(false, true), advert.items.map { Guard.last(it, advert) || Guard.never(it, advert) })
    }

    @Test fun tellsWhichStepItIsAt() {
        val plan = plan(Plan.Kind.RIDE, "", """{"destination":"x","vehicle":"bike","tier":"cheapest"}""")
        val seen = mutableListOf<Int>()
        plan.onStep = { seen += it.at }
        val walk = Walk(plan, model({ "places" }), {})
        walk.choose(screen("field:Where to?", "x"))
        walk.choose(list)
        walk.choose(list)
        plan.at = 2
        assertEquals(listOf(1, 3, 5), seen)
    }

    @Test fun guessesTheSchoolOnlyOnce() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"trường"}"""), model({ "places" }, "saved places" to "Saved", "recently" to "Recent", "clearly that place" to "Tower"), {})
        walk.choose(screen("field:Where to?", "Recent", "Saved"))
        walk.choose(screen("field:Where to?", "Recent", "Saved", "trường, 102.38 km"))
        val places = screen("field:Pickup school", "Current location", "Tower A, 0.06 km", "Some College, 0.1 km", "Đại học Nào Đó, 7.4 km", "A Shop, 2 km")
        assertEquals("tap \"Đại học Nào Đó, 7.4 km\"", walk.name(walk.choose(places)))
        assertEquals(Walk.Move.Wait, walk.choose(places))
        val end = walk.choose(places) as Walk.Move.End
        assertEquals(end.message, true, end.message.startsWith("I need you: Which place") && end.message.contains("102 km"))
    }

    @Test fun readsTheTierInBothLanguages() {
        fun tier(goal: String, said: String = "") = plan(Plan.Kind.RIDE, goal, """{"tier":"$said"}""").tier
        assertEquals(listOf("premium", "cheapest", "normal"), listOf("đặt xe máy loại cao cấp đến trường", "xe rẻ nhất về nhà", "Đặt GrabBike thường đến Some Mall").map { tier(it) })
        assertEquals("premium", tier("to school", "cao cấp"))
        assertEquals("electric", tier("an electric bike", "electric"))
    }

    /** A model that says the answer is in the lines with [proof], in the words of [answer]. */
    private fun looker(proof: String, answer: String, sees: (String) -> Unit = {}) = Ask { rules, situation, shape ->
        when {
            "comes next" in rules -> "{\"next\":\"A\"}"
            "answer a request" in rules -> situation.substringAfter("Lines:\n").let { text -> sees(text)
                "{\"ids\":${text.lines().filter { Regex(proof).containsMatchIn(it.substringAfter(": ")) }.map { it.substringAfter("L").substringBefore(":") }},\"answer\":\"$answer\",\"match\":\"same\"}" }
            else -> model({ "" }, "leads to" to "Schedule")(rules, situation, shape)
        }
    }
    private fun lookup(steps: String = "\"Open the schedule\"") = plan(Plan.Kind.LOOKUP, "lịch hôm nay", """{"question":"today's classes","steps":[$steps]}""")

    @Test fun answersFromTheWholePage() {
        var read = ""
        val walk = Walk(lookup(), looker("\\d\\d:|Class", "07:30 Class A, 15:45 Class B") { read = it }, {})
        assertEquals("tap \"Schedule\"", walk.name(walk.choose(screen("Home", "Schedule"))))
        assertEquals(Walk.Move.Scroll, walk.choose(screen("Today", "07:30", "Class A", bottom = "Menu")))
        repeat(4) { assertEquals(Walk.Move.Scroll, walk.choose(screen("Today", "Class A", "15:4$it", "Class B", bottom = "Menu"))) }
        assertEquals(Walk.Move.Scroll, walk.choose(screen("Today", "15:45", "Class B", bottom = "Menu")))
        // The same again is the end of the page.
        assertEquals(Walk.Move.End("Answer: 07:30 Class A, 15:45 Class B"), walk.choose(screen("Today", "15:45", "Class B", bottom = "Menu")))
        assertEquals(true, read.startsWith("L1: Today\nL2: 07:30\nL3: Class A\nL4: Menu\nL5: 15:40"))
    }

    @Test fun readsALongPageInParts() {
        // Each screen has new lines, about 1,000 characters, and the answer stands on the ninth.
        fun page(n: Int) = screen(*(0..9).map { "Row $n.$it " + (if (n == 9 && it == 4) "Needle 42 " else "") + "word ".repeat(18) }.toTypedArray())
        fun walk(goal: String, words: String) = Walk(plan(Plan.Kind.LOOKUP, goal, """{"question":"q","steps":[]}"""), looker(words, "42"), {})
        fun turns(walk: Walk, last: Int): Pair<Int, Walk.Move> { for (n in 1..40) { val m = walk.choose(page(minOf(n, last))); if (m is Walk.Move.End) return n to m }; return 0 to Walk.Move.Wait }
        val (n, end) = turns(walk("where is it", "Needle"), 20)
        assertEquals("Answer: 42", (end as Walk.Move.End).message)
        assertEquals(true, n in 9..14)
        // All of it counts, so it reads on to the end, or says that it didn't.
        assertEquals(21, turns(walk("how many are there", "Needle"), 20).first)
        assertEquals("Answer: 42 (I didn't read to the end of the page.)", (turns(walk("how many are there", "Needle"), 40).second as Walk.Move.End).message)
    }

    @Test fun wantsProofForAnAnswer() {
        fun plain(vararg lines: String) = Screen.of(Node("app", right = 1000, bottom = 2000, children = lines.mapIndexed { i, t -> Node("app", t, "", 0, i * 100, 1000, i * 100 + 100, tappable = t.startsWith("Schedule")) }))
        val page = plain("Settings", "Schedule", "No sessions scheduled for today.", "a", "b", "c", "d")
        fun first(proof: String, answer: String) = Walk(lookup(), looker(proof, answer), {}).let { it.name(it.choose(page)) to it }
        // A heading and the way to a page are no answers.
        assertEquals("tap \"Schedule\"", first("Settings|Schedule$", "Settings").first)
        assertEquals(Walk.Move.End("Answer: Nothing today"), Walk(lookup(), looker("No sessions", "Nothing today"), {}).choose(page))
        // Its own words don't count when the line doesn't prove them.
        for (wrong in listOf("The lines do not specify that", "41 sessions", "")) assertEquals(Walk.Move.End("Answer: No sessions scheduled for today."), Walk(lookup(), looker("No sessions", wrong), {}).choose(page))
    }

    @Test fun knowsTheDayAndWhatIsOff() {
        assertEquals("Friday, 25 December 2026, 02:09 (tomorrow is Saturday, 26 December)", Plan.now(java.time.LocalDateTime.of(2026, 12, 25, 2, 9)))
        fun alarm(top: Int, time: String, on: Boolean) = Node("app", time, "", 0, top, 1000, top + 100, tappable = true, children = listOf(Node("app", "", "", 800, top, 900, top + 100, tappable = true, on = on, switch = true)))
        val clock = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(alarm(0, "06:00", true), alarm(100, "08:35", false))))
        assertEquals(listOf("06:00 (on)", "08:35 (off)"), clock.items.map { it.text })
        assertEquals(listOf("06:00", "08:35"), clock.items.map { it.label })
        // Such a row opens the alarm. Only its switch turns it on or off.
        assertEquals(listOf("[1]{button} 06:00 (on)", "[2]{button} 08:35 (off)"), clock.items.map { it.line() })
    }

    @Test fun findsItsWayPageByPage() {
        // The wrong page first, back again, and then the right one. A page without the way isn't a reason to tap anything.
        val steps = mutableListOf<String>()
        val walk = Walk(lookup("\"\""), looker("Free", "Free: 93 GB").let { l -> Ask { r, s, shape -> if ("leads to" in s) model({ "" }, "leads to" to "Battery|Storage")(r, s, shape) else l(r, s, shape) } }, {})
        fun turn(vararg lines: String) { steps += walk.name(walk.choose(screen(*lines))) }
        turn("Display", "Battery", "Storage")
        repeat(5) { turn("Usage", "Charging") }
        turn("Display", "Battery", "Storage")
        assertEquals(listOf("tap \"Battery\"", "Scroll", "Scroll", "Scroll", "Scroll", "Back", "tap \"Storage\""), steps)
        assertEquals(Walk.Move.End("Answer: Free: 93 GB"), walk.choose(screen("Free 93 GB", "Apps", "Photos", "Music", "Other")))
    }

    @Test fun theNewerInstructionsCanSayNone() {
        val page = screen("Clock", "Timer is running", "Alarm")
        fun walk(leads: String, match: String) = Walk(lookup(), { rules, _, _ -> when {
            "line to open next" in rules -> """{"page":"x","offers":"y","leads":"$leads","id":3}"""
            "answer a request" in rules -> """{"wants":"x","ids":[2],"states":"y","match":"$match"}"""
            else -> """{"subject":"a","value":"b"}"""
        } }, {})
        // The line itself is the answer when the model only names it.
        assertEquals(listOf("Timer is running", null), listOf("same", "different").map { walk("no", it).answerOn(page) })
        assertEquals(listOf("Alarm", null), listOf("yes", "no").map { walk(it, "same").wayOn(page) })
    }

    @Test fun anotherDayIsNoAnswer() {
        val at = java.time.LocalDateTime.of(2026, 12, 25, 9, 0) // A Friday.
        assertEquals(listOf(true, false, false, false, true), listOf("Sunday, 30°", "Sat, 28°", "28°", "Thứ bảy | Chủ nhật", "Hôm nay, 25°").map { Plan.otherDay("weather tomorrow", it, at) })
        assertEquals(false, Plan.otherDay("battery level", "Sunday", at))
    }

    @Test fun givesUpAfterAFewPages() {
        val walk = Walk(lookup(), model({ "" }, "leads to" to "Link"), {})
        val moves = (1..30).map { walk.choose(screen("Link $it", "Other")) }
        assertEquals(5, moves.count { it is Walk.Move.Tap })
        assertEquals(true, (moves.first { it is Walk.Move.End } as Walk.Move.End).message.startsWith("I need you"))
    }

    @Test fun takesNoneForAnAnswer() {
        fun page(vararg tappable: Boolean) = Screen.of(Node("app", right = 1000, bottom = 2000, children = tappable.mapIndexed { i, t -> Node("app", "Line $i", "", 0, i * 100, 1000, i * 100 + 100, tappable = t) }))
        var questions = 0
        fun walk(id: Int) = Walk(lookup(), { _, _, _ -> questions++; "{\"id\":$id}" }, {})
        assertEquals(null, walk(0).lineOn(page(true, false), "Which line?"))
        assertEquals(1, questions)
        // Where nothing says that it can be tapped, all of it is offered.
        assertEquals("Line 1", walk(2).lineOn(page(false, false), "Which line?"))
    }

    @Test fun isAsStrictAsARideWhereMoneyIsShown() {
        fun page(vararg lines: String) = Screen.of(Node("app", right = 1000, bottom = 2000, children = lines.mapIndexed { i, t -> Node("app", if (t.endsWith("Tile")) "" else t, t, 0, i * 100, 1000, i * 100 + 100, tappable = true) }))
        fun allowed(s: Screen, kind: Plan.Kind) = s.items.filter { Guard.taps(it, s, kind) }.map { it.label }
        val priced = page("Continue", "goTile", "Bike, 52.000₫")
        for (kind in listOf(Plan.Kind.RIDE, Plan.Kind.LOOKUP, Plan.Kind.OTHER)) assertEquals("$kind", listOf("Bike, 52.000₫"), allowed(priced, kind))
        assertEquals(listOf("go Tile"), allowed(page("Continue", "goTile"), Plan.Kind.LOOKUP))
    }

    @Test fun waitsForThePage() {
        assertEquals(listOf(true, true, false), listOf("Loading...", "Đang tải…", "Loading dock").map { screen("Home", it).loading })
    }

    @Test fun readsAWebRowOnce() {
        fun text(t: String, vararg inside: Node, tap: Boolean = false) = Node("app", t, "", 0, 100, 1000, 200, tappable = tap, children = inside.toList())
        val whole = "A1 English 3 / 10 sessions " + "x".repeat(100)
        val page = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(text(whole, text("A1"), text("English")), text("B2 Maths", text("B2"), text("Maths"), tap = true), text("A1"))))
        assertEquals(listOf(whole, "B2 Maths", "A1"), page.items.map { it.text })
        assertEquals(90, page.items[0].label.length)
        assertEquals("""{"a":"web"}""", named("""{"a":"browser"}""", "web", setOf("browser")))
        assertEquals("""{"a":"other"}""", named("""{"a":"other"}""", "web", setOf("browser")))
    }

    @Test fun joinsPages() = assertEquals(listOf("Head", "1", "a", "2", "a", "Menu", "3", "a"),
        Walk.joined(listOf(listOf("Head", "1", "a", "2", "a", "Menu"), listOf("Head", "2", "a", "3", "a", "Menu"))))

    @Test fun aQuestionNeverSwitches() {
        fun row(name: String, top: Int, on: Boolean) = Node("app", name, "", 0, top, 1000, top + 100, tappable = true, children = listOf(Node("app", "", "", 800, top, 900, top + 100, tappable = true, on = on, switch = true)))
        fun page(on: Boolean) = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(row(if (on) "On, Switch, Show on Apps screen" else "Off, Switch, Show on Apps screen", 0, on), row("Wi-Fi", 100, on), Node("app", "About", "", 0, 200, 1000, 300, tappable = true))))
        val (named, plain, about) = page(false).items.filter { it.x < 700 }
        assertEquals(listOf(true, true, false), listOf(named, plain, about).map(Guard::changes))
        assertEquals(listOf(false, false, true), listOf(named, plain, about).map { Guard.taps(it, page(false), Plan.Kind.LOOKUP) })
        // A row that says it is a switch is one for every task. The other one can open a page.
        assertEquals(listOf(false, true, true), listOf(named, plain, about).map { Guard.taps(it, page(false), Plan.Kind.OTHER) })
        assertEquals("Show on Apps screen", Wish.name(named))
        assertEquals(listOf(false, true), page(true).items.filter { it.label == "Wi-Fi" }.let { listOf(Guard.switched(it[0], page(true)), Guard.switched(plain, page(true))) })
        // The model called this one something to do.
        val other = Ask { _, _, _ -> """{"kind":"other"}""" }
        for (goal in listOf("is Do not disturb on", "Is my Wi-Fi off?", "do I have any alarms", "Wi-Fi có bật không?")) assertEquals(goal, Plan.Kind.LOOKUP, Plan.make(goal, "Settings", emptyList(), other).kind)
        for (goal in listOf("turn on Wi-Fi", "do not disturb on", "bật Wi-Fi được không", "can you turn off Bluetooth")) assertEquals(goal, Plan.Kind.OTHER, Plan.make(goal, "Settings", emptyList(), other).kind)
        // Its own row, with a switch that can be tapped by itself, is the last tap, or done already.
        fun turn(goal: String, on: Boolean) = Walk(plan(Plan.Kind.OTHER, goal, """{"thing":"Wi-Fi"}"""), { _, _, _ -> error("no question needed") }, {}).choose(page(on))
        assertEquals(Walk.Move.End("Ready: Wi-Fi. Tap \"Wi-Fi\" yourself."), turn("turn on Wi-Fi", false))
        assertEquals(Walk.Move.End("Done: Wi-Fi is on."), turn("turn on Wi-Fi", true))
        assertEquals(Walk.Move.End("Done: Wi-Fi is off."), turn("turn off Wi-Fi", false))
        assertEquals("Do not disturb", Plan.make("is Do not disturb on", "Settings", emptyList(), other).wish.what)
    }

    @Test fun readsASwitchByItsName() {
        fun row(name: String, top: Int, on: Boolean, inner: String = "") = Node("app", name, "", 0, top, 1000, top + 100, tappable = true, children = listOf(Node("app", inner, "", 800, top, 900, top + 100, tappable = true, on = on, switch = true, spoken = true)))
        val page = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(row("Do not disturb", 0, false, "Do not disturb"), row("Sleeping", 100, true), row("Wi-Fi, Some Net", 200, true), row("Bluetooth", 300, false))))
        fun asked(goal: String) = Plan.make(goal, "Settings", emptyList()) { _, _, _ -> """{"kind":"other"}""" }.let { Walk(it, { _, _, _ -> error("no question needed") }, {}).choose(page) }
        assertEquals(Walk.Move.End("Answer: Do not disturb is off."), asked("is Do not disturb on"))
        assertEquals(Walk.Move.End("Answer: Wi-Fi is on."), asked("is my Wi-Fi on?"))
        assertEquals(Walk.Move.End("Answer: Bluetooth đang tắt."), asked("Bluetooth có bật không?"))
        assertEquals("Bluetooth", Plan.make("Bluetooth có bật không?", "Settings", emptyList()) { _, _, _ -> """{"kind":"lookup"}""" }.wish.thing)
        // A line with a state isn't only a way to another page.
        assertEquals(listOf(false, false, false, false), page.rows().map { it.menu })
        assertEquals(listOf(null, null, null, "hotspot"), listOf("what is on today", "which alarms are on", "is my 7:00 alarm on", "is the hotspot off?").map(Wish::state))
    }

    @Test fun aSearchFieldIsNoAnswer() {
        val rows = listOf(Node("app", "storage in Settings", "", 0, 0, 800, 100, field = true, filled = true), Node("app", "Clear search field", "", 800, 0, 1000, 100, tappable = true),
            Node("app", "Device care, new suggestions here", "", 0, 100, 1000, 200, tappable = true), Node("app", "86 GB used of 256 GB", "", 0, 200, 1000, 300))
        val page = Screen.of(Node("app", right = 1000, bottom = 2000, children = rows))
        assertEquals(listOf("storage in Settings", "", ""), page.rows().map { it.typed })
        fun on(goal: String) = Walk(plan(Plan.Kind.LOOKUP, goal, """{"thing":"storage"}"""), { _, situation, _ ->
            assertEquals(false, "field:" in situation)
            """{"ids":[1,2],"match":"same"}"""
        }, {}).answerOn(page)
        assertEquals("86 GB used of 256 GB", on("how much storage is used"))
        assertEquals("Device care, new suggestions here; 86 GB used of 256 GB", on("what is said about storage"))
        // Earlier searches stand there with a button to take them out.
        fun before(across: Int) = listOf("apps use the most storage", "storage").flatMapIndexed { i, q -> (if (across == 1) 0 else 500 * i).let { x -> (if (across == 1) 100 * i else 0).let { y ->
            listOf(Node("app", q, "", x, y, x + 400, y + 100, tappable = true), Node("app", "", "Delete $q", x + 400, y, x + 500, y + 100, tappable = true)) } } }
        for (across in listOf(1, 2)) assertEquals(null, Walk(plan(Plan.Kind.LOOKUP, "which apps use the most storage", """{"thing":"storage"}"""), { _, _, _ -> """{"ids":[1,2],"match":"same"}""" }, {}).answerOn(Screen.of(Node("app", right = 1000, bottom = 2000, children = before(across)))))
        // A page's name is no amount, and how much a search found is no answer.
        fun only(goal: String, vararg lines: String) = Walk(plan(Plan.Kind.LOOKUP, goal, """{"thing":"storage"}"""), { _, _, _ -> """{"ids":[1],"match":"same"}""" }, {}).answerOn(screen(*lines))
        assertEquals(null, only("how much storage is left", "Device care, new suggestions here", "Storage"))
        assertEquals("No storage in use", only("how much storage is used", "No storage in use", "Storage"))
        assertEquals(listOf(null, null), listOf("Results (10)", "Kết quả tìm kiếm: 3").map { only("which apps use storage", it, "Apps") })
    }

    /** A browser with its bar at the top, and [page] below it. */
    private fun browser(address: String, vararg page: String, web: Boolean = false, app: String = "com.chrome.canary", top: Int = 0) = Node(app, right = 1000, top = top, bottom = top + 2000, children = listOf(
        Node(app, address, "url_bar", 0, top, 800, top + 100, field = true), Node(app, "Tabs", "", 800, top, 1000, top + 100, tappable = true),
        Node(app, "", "", 0, top + 100, 1000, top + 2000, web = web, children = page.mapIndexed { i, t -> Node(app, t, "", 0, top + 800 + 100 * i, 1000, top + 900 + 100 * i, tappable = true) })))

    @Test fun noticesThatABrowserHidesItsPage() {
        fun hides(root: Node, browser: Boolean = true) = Screen.of(Node.parse(root.json()), browser).hides
        for (address in listOf("en.wikipedia.org/wiki/Tea", "best tea", "localhost:3000", "")) assertEquals(address, true, hides(browser(address)))
        // In a window further down, and a web app, which has no bar.
        assertEquals(listOf(true, true), listOf(hides(browser("example.com", top = 1000)), hides(Node("org.chromium.webapk.a1", right = 1000, bottom = 2000))))
        // A page, one that is still empty, the browser's own page or question, and another app.
        assertEquals(listOf(false, false, false, false), listOf(hides(browser("example.com", "Some text", web = true)), hides(browser("example.com", web = true)), hides(browser("Search or type URL", "Downloads")), hides(browser("example.com"), browser = false)))
    }

    /** A browser that shows each of [pages] for some readings, and the last one for good. */
    private class Browser(private vararg val pages: Node, private val each: Int = 3) : Hands {
        private var reads = 0
        override val browser = true
        override fun screen() = pages[(reads++ / each).coerceAtMost(pages.lastIndex)].json().toString()
        override fun tap(x: Int, y: Int) {}
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) {}
        override fun type(x: Int, y: Int, text: String, enter: Boolean) = true
        override fun key(code: Int) {}
        override fun alive() = true
    }

    @Test fun saysSoOnlyWhenItLasts() {
        fun end(kind: Plan.Kind, vararg pages: Node): Pair<String, Boolean> {
            val walk = Walk(plan(kind, "how much is it", """{"thing":"price"}"""), { rules, _, _ -> if ("find the lines of a page" in rules) """{"ids":[3],"match":"same"}""" else "{}" }, {}, settleMs = 200)
            return kotlinx.coroutines.runBlocking { walk.run("com.chrome.canary", Browser(*pages)) } to walk.lost
        }
        val hidden = browser("example.com")
        assertEquals(Guard.HIDDEN to false, end(Plan.Kind.LOOKUP, hidden))
        // A slow page is read as before.
        assertEquals("Answer: Price 120", end(Plan.Kind.LOOKUP, hidden, hidden, browser("example.com", "Our tea shop", "Price 120", "More about us", "Contact", "Imprint", web = true)).first)
        // Something else than a question goes on with the browser's own buttons, and says so only at the end.
        assertEquals(Guard.HIDDEN to false, end(Plan.Kind.OTHER, hidden))
        // The browser's own page has nothing hidden.
        assertEquals(true, end(Plan.Kind.OTHER, browser("Search or type URL", "Downloads")).second)
    }

    @Test fun onlyLooks() {
        val rows = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(Node("app", "Wi-Fi", "", 0, 0, 1000, 100, tappable = true, children = listOf(Node("app", "", "", 800, 0, 900, 100, switch = true))),
            Node("app", "Battery", "", 0, 100, 1000, 200, tappable = true), Node("app", "Message", "", 0, 200, 1000, 300, field = true), Node("app", "Search", "", 0, 300, 1000, 400, field = true))))
        assertEquals(listOf(true, false, true, false), rows.items.map(Guard::changes))
        val lookup = plan(Plan.Kind.LOOKUP, "x", """{"question":"x","steps":["Wi-Fi"]}""")
        assertEquals(true, Walk(lookup, { r, _, _ -> if ("comes next" in r) "{\"next\":1}" else "{\"id\":1}" }, {}).choose(rows) !is Walk.Move.Tap)
        assertEquals("Give the answer.", lookup.problem(JSONObject("""{"status":"done"}"""), rows))
        assertEquals("Answer: 80%", lookup.summary(JSONObject("""{"status":"done","answer":"80%"}"""), rows))
    }

    @Test fun opensTheRideForNow() {
        fun first(vararg lines: String) = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x","vehicle":"bike"}"""), model({ "home" }, "opens the service" to "Ride later|Moto"), {}).let { it.name(it.choose(screen(*lines))) }
        assertEquals("tap \"Bike\"", first("Ride later", "Food", "Bike"))
        assertEquals("tap \"Moto taxi\"", first("Ride later", "Food", "Moto taxi"))
    }

    @Test fun leavesAFarSavedPlace() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"trường"}"""), model({ "places" }, "saved places" to "Saved", "recently" to "Recent", "clearly that place" to "University"), {})
        assertEquals("tap \"Saved\"", walk.name(walk.choose(screen("field:Where to?", "Recent", "Saved"))))
        assertEquals("tap \"Recent\"", walk.name(walk.choose(screen("field:Where to?", "Recent", "Saved", "trường, 102.38 km"))))
        assertEquals("tap \"Some University, 7.4 km\"", walk.name(walk.choose(screen("field:Where to?", "Recent", "Saved", "Some University, 7.4 km"))))
        assertEquals("tap \"Choose This Pickup\"", walk.name(walk.choose(screen("Gate 1", "Gate 2", "Choose This Pickup"))))
        val end = walk.also { it.choose(list) }.choose(list) as Walk.Move.End
        assertEquals(end.message, true, end.message.contains("Standard Bike") && end.message.contains("102 km"))
    }

    @Test fun closesAnAdvertThatBooks() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x"}"""), model({ "popup" }, "closes this" to "Dismiss"), {})
        assertEquals(Walk.Move.Back, walk.choose(screen("Saver Bike, 52.000₫", "Standard Bike, 58.000₫")))
        assertEquals("tap \"Dismiss\"", walk.name(walk.choose(screen("Ride for less", "Dismiss", bottom = "Đặt ngay!"))))
        assertEquals(Walk.Move.Back, walk.choose(screen("Ride for less", bottom = "Đặt ngay!")))
    }

    @Test fun findsPremiumInsideTheStandardRide() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x","vehicle":"bike","tier":"premium"}"""),
            model({ "" }, "nothing" to "nothing"), {})
        walk.choose(screen("x"))
        assertEquals("tap \"${list.items[1].label}\"", walk.name(walk.choose(list)))
        assertEquals("tap \"Standard Bike, 3 mins, 58.000₫\"", walk.name(walk.choose(screen("Standard Bike, 3 mins, 58.000₫", "Saver Bike, 52.000₫", "EV (Electric Vehicle), 1.443.000₫, 3 mins away, •, 4, Plus", "Four wheels, 200.000₫, Plus", bottom = "Book"))))
        assertEquals("tap \"Plus\"", walk.name(walk.choose(screen("Standard Bike, 3 mins, 58.000₫", "Plus", "Premium Car, 194.000₫", bottom = "Book"))))
        assertEquals(Walk.Move.End("Ready: Standard Bike Plus, to x, 69,000₫, 3 min. Tap \"Book\" yourself."),
            walk.choose(screen("Standard Bike, 3 mins, 69.000₫", "Plus", bottom = "Book")))
    }

    /** A model that opens the first of [ways] on the page, and calls the goal reached by the first of [shows]. */
    private fun chooser(ways: String, shows: String = "nothing", asked: MutableList<String> = mutableListOf()) = Ask { rules, situation, _ ->
        asked += situation
        val reached = "is true now" in rules
        val id = situation.substringAfter("Lines:\n").lines().firstOrNull { l -> l.startsWith("[") && (if (reached) shows else ways).split('|').any { it in l } }?.substringAfter("[")?.substringBefore("]") ?: "0"
        if (reached) """{"id":$id,"match":"${if (id == "0") "different" else "same"}"}""" else """{"page":"x","offers":"y","leads":"${if (id == "0") "no" else "yes"}","id":$id}"""
    }

    @Test fun worksTowardsAnyGoalPageByPage() {
        val asked = mutableListOf<String>()
        fun store(vararg lines: String) = Screen.of(Node("com.android.vending", right = 1000, bottom = 2000, children =
            lines.mapIndexed { i, t -> Node("com.android.vending", t, "", 0, i * 100, 1000, i * 100 + 100, tappable = true) }))
        val walk = Walk(plan(Plan.Kind.OTHER, "get the most popular app", """{"thing":"most popular app","wanted":"get"}"""), chooser("Top charts|1, Some App|Install", asked = asked), {})
        assertEquals("tap \"Top charts\"", walk.name(walk.choose(store("For you", "Top charts"))))
        assertEquals("tap \"1, Some App\"", walk.name(walk.choose(store("1, Some App", "2, Other App"))))
        assertEquals(true, "Opened so far: Top charts" in asked.last())
        assertEquals(Walk.Move.End("Ready: most popular app, get, which is \"Some App\". Tap \"Install\" yourself."), walk.choose(store("Some App", "Install", "About this app")))
        // A goal can be reached on the first page, and a page that leads nowhere is left again.
        fun other(shows: String) = Walk(plan(Plan.Kind.OTHER, "make the font size large", """{"thing":"font size","wanted":"large"}"""), chooser("Display", shows), {})
        assertEquals(Walk.Move.End("Done: Font size: large"), other("large").choose(screen("Font size: large", "Display")))
        val lost = other("nothing").also { it.choose(screen("Display", "Sound")) }
        assertEquals(listOf("Scroll", "Scroll", "Scroll", "Back"), (1..4).map { lost.name(lost.choose(screen("Colour", "Size"))) })
        assertEquals(false, lost.lost)
        repeat(4) { lost.choose(screen("Something", "Else")) }
        assertEquals(true, lost.lost)
    }

    @Test fun readsASwitchWithoutTheModel() {
        fun page(on: Boolean) = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf("Dark mode" to on, "Wi-Fi" to true).mapIndexed { i, (name, state) ->
            Node("app", name, "", 0, i * 100, 1000, i * 100 + 100, tappable = true, children = listOf(Node("app", "", "", 800, i * 100, 900, i * 100 + 100, on = state, switch = true))) }))
        fun walk(goal: String) = Walk(plan(Plan.Kind.OTHER, goal, """{"thing":"dark mode","wanted":""}"""), { _, _, _ -> error("no question needed") }, {})
        assertEquals(Walk.Move.End("Done: Dark mode is on."), walk("turn on dark mode").choose(page(true)))
        assertEquals(Walk.Move.End("Ready: dark mode. Tap \"Dark mode\" yourself."), walk("turn dark mode on").choose(page(false)))
        assertEquals(Walk.Move.End("Ready: dark mode. Tap \"Dark mode\" yourself."), walk("tắt dark mode").choose(page(true)))
    }

    @Test fun setsTheDetailsBeforeTheLastTap() {
        val walk = Walk(plan(Plan.Kind.OTHER, "book a table for 4 at Quán Ngon at 19:30", """{"thing":"Quán Ngon","wanted":"a table","day":"19:30","details":["for 4"]}"""), chooser("Checkout|19:00|2 people"), {})
        // What only the page can show is set once, and the rest is for the user to check.
        assertEquals("tap \"19:00\"", walk.name(walk.choose(screen("Quán Ngon", "19:00", "2 people", bottom = "Checkout"))))
        assertEquals("tap \"2 people\"", walk.name(walk.choose(screen("Quán Ngon", "19:30", "2 people", bottom = "Checkout"))))
        assertEquals(Walk.Move.End("Ready: Quán Ngon, a table (check: 19:30, for 4). Tap \"Checkout\" yourself."), walk.choose(screen("Quán Ngon", "19:30", "2 people", bottom = "Checkout")))
    }

    @Test fun checksTheListAgainstTheRequest() {
        val goal = "Đặt bàn cho 4 người ở Quán Ngon lúc 19:30, dưới 500k"
        val wish = Wish.of(JSONObject("""{"thing":"Quán Ngon","wanted":"đặt bàn","day":"next Monday","details":["4 người","window seat"]}"""), goal, looks = false)
        // The model made two of these up and left two out.
        assertEquals(listOf("4 người", "19:30", "dưới 500k"), wish.details)
        assertEquals(listOf("Find Quán Ngon", "Đặt bàn", "4 người", "19:30", "dưới 500k", "Leave the last tap to you"), wish.steps)
        assertEquals("what is up", Wish.of(JSONObject(), "what is up", looks = true).thing)
        assertEquals(listOf("Find battery", "Read the answer"), Wish.of(JSONObject("""{"thing":"battery","wanted":"level"}"""), "battery level", looks = true).steps)
    }

    @Test fun leavesInstallingAndBuyingToTheUser() {
        val lines = listOf("Install", "Cài đặt", "25.000₫", "₫25,000", "1-tap buy", "Mua", "Pre-register", "1", "4.5", "Top charts")
        val store = Screen.of(Node("com.android.vending", right = 1000, bottom = 2000, children = lines.mapIndexed { i, t -> Node("com.android.vending", t, "", 0, i * 100, 1000, i * 100 + 100, tappable = true) }))
        assertEquals(lines.take(7), store.items.filter { Guard.last(it, store) }.map { it.label })
    }

    @Test fun ordersWithinTheLimit() {
        val walk = Walk(plan(Plan.Kind.ORDER, "cà phê sữa đá ít đá dưới 40k", """{"item":"cà phê sữa đá","options":["size","ít đá"]}"""),
            model({ "food" }, "selects" to "Ít đá"), {})
        assertEquals("type \"cà phê sữa đá\"", walk.name(walk.choose(screen("field:Search", "Near me"))))
        assertEquals("tap \"cà phê sữa đá\"", walk.name(walk.choose(screen("field:cà phê sữa đá", "cà phê sữa đá", "Trà đào"))))
        assertEquals("tap \"Cà phê sữa đá, 35.000₫, 25 mins\"", walk.name(walk.choose(screen("22.000, 26.000, Trà đào", "Cà phê sữa đá đặc biệt, 39.000₫", "Cà phê sữa đá, 35.000₫, 25 mins"))))
        assertEquals("tap \"Ít đá\"", walk.name(walk.choose(screen("Cà phê sữa đá", "Ít đá", "Nhiều đá", bottom = "Add to Basket - 35.000"))))
        assertEquals(Walk.Move.End("Ready: Cà phê sữa đá, 35,000₫, 25 min. Tap \"Add to Basket - 35.000\" yourself."), walk.choose(screen("Cà phê sữa đá", "Ít đá", bottom = "Add to Basket - 35.000")))
    }

    @Test fun aLongListDoesntHideTheSearchAboveIt() {
        fun rows(top: Int) = (0..7).map { Node("app", "Row $top $it", "", 0, top + it * 100, 1000, top + it * 100 + 100, tappable = true) }
        val bar = Node("app", right = 1000, bottom = 130, children = listOf(Node("app", "", "", 100, 10, 900, 120, tappable = true, field = true, children = listOf(Node("app", "Search Apps", "", 100, 10, 900, 120)))))
        fun page(under: Node, top: Int) = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(under, Node("app", "", "", 0, top, 1000, 2000, children = rows(top)))))
        assertEquals("Search Apps", page(bar, 130).items.single { it.field }.label)
        // A page that really lies on top still hides what is below it.
        val below = Node("app", right = 1000, bottom = 2000, children = rows(0))
        assertEquals(false, page(below, 200).items.any { it.label.startsWith("Row 0 ") })
    }

    @Test fun letsTheUserPickOneOfTheBestDishes() {
        fun walk(goal: String) = Walk(plan(Plan.Kind.ORDER, goal, """{"item":"mì xào"}"""), model({ "home" }, "a kind of" to "noodles", "same thing" to "Mỳ xào hải sản"), {}).also { it.choose(screen("field:Search", "Food")) }
        val results = screen("field:mì xào", "All", "Ad Quán Một, Ad, i 4.6 (92) · Porridge, i 30.000₫ 42.000₫ · From 36 mins", "12.000₫ off Delivery, Min. spend 70.000₫",
            "75.000, Seafood stir-fried noodles", "55.000, Stir-fried noodles with beef", "49.000", "Quán Hai, i 4.8 (427) · Soup · From 20 mins", "60.000, Seafood stir-fried noodles", "20.000, Noodles")
        val asks = walk("đặt mì xào trên grab")
        assertEquals(Walk.Move.End("I need you: Which \"mì xào\" would you like?"), asks.choose(results))
        assertEquals(listOf("Seafood stir-fried noodles, 75,000₫, Quán Một", "Seafood stir-fried noodles, 60,000₫, Quán Hai", "Stir-fried noodles with beef, 55,000₫, Quán Một"), asks.options.map { "${it.name}, ${it.detail}" })
        // The pick stands in the next request, and finds the same dish.
        val goal = "đặt mì xào trên grab. " + asks.options[0].pick
        assertEquals("đặt mì xào trên grab. Take \"Seafood stir-fried noodles\" from \"Quán Một\" at 75000", goal)
        assertEquals("đặt mì xào trên grab", Pick.without(goal))
        val takes = walk(goal)
        assertEquals("tap \"75.000, Seafood stir-fried noodles\"", takes.name(takes.choose(results)))
        // One shop fills the page, so it looks at the next one too, and finds the pick there again.
        fun shop(name: String, vararg dishes: String) = arrayOf("$name, i 4.8 (427) · Soup · From 20 mins", *dishes)
        val one = screen("field:mì xào", "All", *shop("Quán Một", "75.000, Seafood stir-fried noodles", "55.000, Stir-fried noodles with beef", "59.000, Mixed stir-fried noodles"))
        val two = screen("field:mì xào", "All", *shop("Quán Hai", "60.000, Mì xào bò", "20.000, Porridge"), *shop("Quán Ba", "45.000, Mì xào"))
        val far = Walk(plan(Plan.Kind.ORDER, "", """{"item":"mì xào"}"""), model({ "home" }, "a kind of" to "noodles"), {}).also { it.choose(screen("field:Search", "Food")) }
        assertEquals(Walk.Move.Scroll, far.choose(one))
        assertEquals(Walk.Move.End("I need you: Which \"mì xào\" would you like?"), far.choose(two))
        assertEquals(listOf("75,000₫, Quán Một", "60,000₫, Quán Hai", "45,000₫, Quán Ba"), far.options.map { it.detail })
        val again = walk("đặt mì xào trên grab. " + far.options[1].pick)
        assertEquals(Walk.Move.Scroll, again.choose(one))
        assertEquals("tap \"60.000, Mì xào bò\"", again.name(again.choose(two)))
        // The shop's page has its own names.
        assertEquals("tap \"Mỳ xào hải sản, 75.000\"", takes.name(takes.choose(screen("Quán Một", "Cháo, 30.000", "Mỳ xào hải sản, 75.000"))))
        // A translator knows that name, so nobody is asked and there is nothing to check.
        val reads = Meaning { mapOf("Mỳ xào hải sản" to "Seafood fried noodles", "Mỳ xào bò" to "Beef fried noodles")[it] }
        val knows = Walk(plan(Plan.Kind.ORDER, goal, """{"item":"mì xào"}"""), model({ "home" }), {}, reads).also { it.choose(screen("field:Search", "Food")); it.choose(results) }
        assertEquals("tap \"Mỳ xào hải sản, 75.000\"", knows.name(knows.choose(screen("Quán Một", "Mỳ xào bò, 75.000", "Mỳ xào hải sản, 75.000"))))
        // Its own page, before the button is there.
        val dish = screen("Mỳ xào hải sản", "Some words about it")
        assertEquals(listOf<Walk.Move>(Walk.Move.Wait, Walk.Move.Scroll), listOf(knows.choose(dish), knows.choose(dish)))
        val asked = mutableListOf<String>()
        Plan.make(goal, "Grab", emptyList()) { rules, situation, _ -> asked += situation; if ("what a request is about" in rules) """{"kind":"order"}""" else """{"item":"mì xào"}""" }
        assertEquals(false, asked.any { "Take" in it })
    }

    @Test fun neverHandsOverTheButtonOfSomethingElse() {
        fun store(vararg lines: String) = Screen.of(Node("com.android.vending", right = 1000, bottom = 2000, children =
            lines.mapIndexed { i, t -> Node("com.android.vending", t, "", 0, i * 100, 1000, i * 100 + 100, tappable = true, button = true) }))
        fun walk() = Walk(plan(Plan.Kind.OTHER, "install rednote on the play store", """{"thing":"rednote","wanted":"install"}"""), chooser("Install"), {})
        // The button of an advert.
        val home = walk()
        assertEquals("tap \"Search\"", home.name(home.choose(store("Some Game", "Install", "Install on more devices", "Search"))))
        assertEquals(Walk.Move.End("Ready: rednote, install. Tap \"Install\" yourself."), walk().choose(store("rednote", "Install", "About this app")))
        // A row with facts about an app opens its page, also when it counts as a button.
        val row = store("Top free", "1, Some Game, Action, Star rating: 4.6")
        assertEquals(listOf("1, Some Game, Action, Star rating: 4.6"), row.items.filter { Guard.taps(it, row, Plan.Kind.OTHER) }.map { it.label })
    }

    @Test fun aBigPictureWithItsNameIsOneChoice() {
        fun tile(name: String, left: Int, on: Boolean) = Node("app", "", "", left, 200, left + 480, 1000, tappable = true, children = listOf(Node("app", name, "", left, 850, left + 480, 900), Node("app", "", "", left, 920, left + 480, 980, choice = true, on = on)))
        val s = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(tile("Light", 0, false), tile("Dark", 500, true), Node("app", "Dark mode schedule", "", 0, 1200, 1000, 1300, tappable = true))))
        assertEquals(listOf("Light", "Dark"), s.items.filter { it.choice }.map { it.label })
        val walk = Walk(plan(Plan.Kind.OTHER, "turn off dark mode", """{"thing":"dark mode"}"""), chooser("nothing"), {})
        assertEquals(Walk.Move.End("Ready: dark mode. Tap \"Light\" yourself."), walk.choose(s))
    }

    @Test fun tapsAFieldThatOnlyOpensTheSearch() {
        val home = arrayOf("Food", "Mart", "Rides", "Noodles advert, 45.000₫", "Offers")
        fun walk() = Walk(plan(Plan.Kind.ORDER, "đặt mì xào trên grab", """{"item":"mì xào"}"""), model({ "home" }, "a kind of" to "Fried noodles"), {})
        val walk = walk()
        assertEquals("type \"mì xào\"", walk.name(walk.choose(screen("field:", *home))))
        assertEquals("tap \"mì xào\"", walk.name(walk.choose(screen("field:mì xào", *home))))
        assertEquals(Walk.Move.Wait, walk.choose(screen("field:mì xào", *home)))
        assertEquals("type \"mì xào\"", walk.name(walk.choose(screen("field:Search food", "Recent", "Milk tea"))))
        // The results have it in another language, and the first ones count.
        assertEquals("tap \"Fried noodles with beef, 55.000₫\"", walk.name(walk.choose(screen("field:mì xào", "All", "A shop", "Fried noodles with beef, 55.000₫", "Milk tea, 30.000₫"))))
        // A search that worked isn't repeated.
        val works = walk()
        works.choose(screen("field:Search", *home))
        assertEquals("tap \"Mì xào bò, 50.000₫\"", works.name(works.choose(screen("field:mì xào", "All", "Mì xào bò, 50.000₫"))))
    }

    @Test fun leavesTheTitleOfTheResultsAlone() {
        fun results(vararg lines: Pair<String, Boolean>) = Screen.of(Node("app", right = 1000, bottom = 2000, children = lines.mapIndexed { i, (t, tappable) -> Node("app", t, "", 0, i * 100, 1000, i * 100 + 100, tappable = tappable) }))
        val walk = Walk(plan(Plan.Kind.ORDER, "order mì xào", """{"item":"mì xào"}"""), model({ "food" }), {})
        walk.choose(screen("field:Search"))
        assertEquals("tap \"Quán Mì Xào Bà Tư\"", walk.name(walk.choose(results("Results for mì xào" to false, "Filters" to true, "Quán Mì Xào Bà Tư" to true))))
        assertEquals("tap \"Mì xào bò, 45.000₫\"", walk.name(walk.choose(results("Mì xào" to false, "Mì xào bò, 45.000₫" to true, "Phở, 40.000₫" to true))))
    }

    @Test fun neverTakesAnotherLineForTheDestination() {
        // Once the destination is asked for, only places can be chosen, whatever the page looks like.
        val names = mutableListOf<String>()
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"trường","vehicle":"bike"}"""), { rules, _, _ -> if ("kind of page" in rules) "{\"page\":\"home\"}".also { names += rules } else "{\"id\":1}" }, {})
        walk.choose(screen("Where to?", "Bike rides"))
        // The field can come a moment later, so the model isn't asked at once.
        assertEquals(listOf<Walk.Move>(Walk.Move.Wait, Walk.Move.Wait), List(2) { walk.choose(screen("A Mall, 11.5 km", "Other")) })
        assertEquals(0, names.size)
        assertEquals(false, walk.choose(screen("A Mall, 11.5 km", "Other")) is Walk.Move.Tap)
        assertEquals(listOf(false, true), listOf("- home:", "- places:").map { it in names.last() })
        // Without a place that was chosen as the destination there is nothing to book.
        assertEquals(true, (walk.choose(list) as Walk.Move.End).message.startsWith("I need you: I can't tell where"))
    }

    @Test fun takesOnlyAPlaceWithItsName() {
        val names = listOf("Vinhomes Landmark 81, 20 km" to "Landmark 81", "Noi Bai International Airport" to "sân bay Nội Bài", "Landmark 72" to "Landmark 81", "Tower A, 0.04 km" to "Landmark 81")
        assertEquals(listOf(true, true, false, false), names.map { (label, name) -> Walk.named(label, name) })
        assertEquals(listOf(4, 4, 3), listOf("Rice House East Lake", "RiceHouse, Ward East Lake", "Another House East Lake").map { Walk.found(it, "rice house east lake") })
        assertEquals(3, Walk.found("Rice House, East", "ricehouse east house"))
        fun walk() = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"Landmark 81","vehicle":"bike"}"""), { rules, _, _ -> if ("kind of page" in rules) "{\"page\":\"places\"}" else "{\"id\":1}" }, {}).also { it.choose(screen("Where to?")) }
        // Before the search only the app's own suggestions are there.
        assertEquals(Walk.Move.Wait, walk().choose(screen("Tower A, 0.04 km", "Tower B")))
        val walk = walk()
        assertEquals("type \"Landmark 81\"", walk.name(walk.choose(screen("field:Where to?", "Tower A"))))
        assertEquals("tap \"Vinhomes Landmark 81\"", walk.name(walk.choose(screen("field:Where to?", "Tower A", "Vinhomes Landmark 81"))))
        val other = walk().also { it.choose(screen("field:Where to?", "Tower A")) }
        repeat(3) { assertEquals(Walk.Move.Wait, other.choose(screen("field:Where to?", "Tower A"))) }
        assertEquals(true, (other.choose(screen("field:Where to?", "Tower A")) as Walk.Move.End).message.startsWith("I need you: I can't find"))
    }

    @Test fun knowsButtonsAndDishesByTheirMeaning() {
        val words = mapOf("Bạn cần đến nơi nào" to "Where do you want to go", "Chốt chỗ lên xe" to "Select pick-up point", "Đặt chuyến này" to "Order this trip", "Tiến hành trả tiền" to "Proceed to payment", "Lịch sử chuyến" to "Trip history",
            "mì xào" to "Fried noodles", "Quà tặng" to "Gifts", "Nhà hàng Đích Đến" to "Destination Restaurant")
        val meaning = Meaning { words[it] }
        assertEquals(listOf(true, true, false, false), listOf("Bạn cần đến nơi nào", "Choose a destination", "Quà tặng", "Nhà hàng Đích Đến").map { meaning.has(it, Meaning.Does.WHERE) })
        assertEquals(listOf(true, true, false), listOf("Chốt chỗ lên xe", "Set pick-up location", "Lịch sử chuyến").map { meaning.has(it, Meaning.Does.PICKUP) })
        // A translation only adds to what is stopped.
        assertEquals(listOf(true, true, false, false), listOf("Đặt chuyến này", "Tiến hành trả tiền", "Lịch sử chuyến", "Order history").map(meaning::commits))
        assertEquals(listOf(true, true, false, false), listOf("Stir-fried noodles with beef", "Seafood stir fry noodle", "Fried rice", "Noodle soup").map { meaning.alike(it, "mì xào") })
        // Without a translator nothing changes.
        assertEquals(false, Meaning().has("Chốt chỗ lên xe", Meaning.Does.PICKUP))
        val ride = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"Some Mall","vehicle":"bike"}"""), { _, _, _ -> error("no question needed") }, {}, meaning)
        assertEquals("tap \"Bạn cần đến nơi nào\"", ride.name(ride.choose(screen("Quà tặng", "Bạn cần đến nơi nào"))))
        // Two dishes by translation: the user picks, and Gemma is only asked about what is left.
        val order = Walk(plan(Plan.Kind.ORDER, "đặt mì xào trên grab", """{"item":"mì xào"}"""), model({ "home" }), {}, meaning)
        order.choose(screen("field:Search", "Food"))
        assertEquals(Walk.Move.End("I need you: Which \"mì xào\" would you like?"), order.choose(screen("field:mì xào", "All", "A shop", "Stir-fried noodles with beef, 55.000₫", "Seafood stir-fried noodles, 60.000₫", "Milk tea, 30.000₫")))
        assertEquals(2, order.options.size)
    }

    @Test fun aKnownPlaceButtonIsNoOrder() {
        // The translator makes "Confirm location" of it, and "confirm" is a word that orders.
        assertEquals(listOf(true, true, false), listOf("Xác nhận vị trí", "Confirm pick-up point", "Xác nhận đơn hàng").map(Guard::place))
    }

    @Test fun readsTheAddressOfAPlace() {
        // The district of the first one stands behind the 90 characters of a label.
        val places = screen("field:fried rice house east lake", "Fried Rice House - Block 03-04 Some Long Street Name, 4.49km, The Big Mall, Block 03-04 Some Long Street Name, Ward East Lake, City", "Rice House Another East Lake, 4.99km, Some Avenue, Ward West, City",
            "Fried Rice House - 89 First Street, 4.59km, 89 First Street, Ward West, City", "Fried Rice House - 20 Second Street, 6.01km, 20 Second Street, Ward North, City")
        fun walk(to: String, goal: String = "") = Walk(plan(Plan.Kind.RIDE, goal, """{"destination":"$to","vehicle":"bike"}"""), { rules, _, _ -> if ("kind of page" in rules) "{\"page\":\"places\"}" else error("no question needed") }, {}).also { it.choose(screen("Where to?")); it.choose(screen("field:Where to?")) }
        assertEquals(true, (walk("Fried Rice House East Lake").choose(places) as Walk.Move.Tap).item.label.startsWith("Fried Rice House - Block 03-04"))
        // Branches that are apart: the user chooses, and the choice finds the same one again.
        val asks = walk("fried rice house")
        assertEquals(Walk.Move.End("I need you: Which \"fried rice house\" do you mean?"), asks.choose(places))
        assertEquals(3, asks.options.size)
        assertEquals("4.59 km, 89 First Street, Ward West, City", asks.options[1].detail)
        // More than fit: the nearest ones, wherever the app lists them.
        val many = walk("rice house")
        assertEquals(Walk.Move.End("I need you: Which \"rice house\" do you mean? These are the nearest of 4. For another one, add its street."),
            many.choose(screen("field:rice house", "Rice House, 9.1km, A Street", "Rice House, 6km, B Street", "Rice House, 3km, C Street", "Rice House, 4.5km, D Street")))
        assertEquals(listOf("3.0 km, C Street", "4.5 km, D Street", "6.0 km, B Street"), many.options.map { it.detail })
        val again = walk("fried rice house", "a bike to fried rice house. " + asks.options[1].pick)
        assertEquals(true, (again.choose(places) as Walk.Move.Tap).item.label.startsWith("Fried Rice House - 89"))
    }

    @Test fun choosesOnlyFromWhatTheSearchFound() {
        fun walk() = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"FungHa Rice East Lake","vehicle":"bike"}"""), { rules, _, _ -> if ("kind of page" in rules) "{\"page\":\"places\"}" else error("no question needed") }, {}).also { it.choose(screen("Where to?")) }
        val suggested = arrayOf("Other Rice East Lake, 4.99km, Some Avenue, City", "Tower B, 2km, Some Street, City")
        val walk = walk()
        assertEquals("type \"FungHa Rice East Lake\"", walk.name(walk.choose(screen("field:Where to?", *suggested))))
        // The suggestions from before the search look close, but aren't results.
        assertEquals(Walk.Move.Wait, walk.choose(screen("field:FungHa Rice East Lake", *suggested)))
        assertEquals("tap \"Fung Ha Rice, 3km, Ward East Lake, City\"", walk.name(walk.choose(screen("field:FungHa Rice East Lake", "Other Rice East Lake, 4.99km, Some Avenue, City", "Fung Ha Rice, 3km, Ward East Lake, City"))))
        // Without a word of its name, it is another place.
        val other = walk().also { it.choose(screen("field:Where to?", "Tower B, 2km")) }
        assertEquals(Walk.Move.End("I need you: I can't find \"FungHa Rice East Lake\" itself. Is it one of these?"), other.choose(screen("field:FungHa Rice East Lake", *suggested)))
        assertEquals(listOf("Other Rice East Lake"), other.options.map { it.name })
        // Only the kind of place is missing.
        val airport = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"sân bay Nội Bài","vehicle":"bike"}"""), { _, _, _ -> "{\"page\":\"places\"}" }, {}).also { it.choose(screen("Where to?")); it.choose(screen("field:Where to?")) }
        assertEquals("tap \"Noi Bai International Airport, 20km\"", airport.name(airport.choose(screen("field:sân bay Nội Bài", "Noi Bai International Airport, 20km"))))
        // While only the start of the ride is there, nothing is typed into it.
        val filled = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(Node("app", "Tower A", "edit_text", 0, 0, 1000, 100, tappable = true, field = true, filled = true), Node("app", "Other Rice East Lake, 4.99km", "", 0, 100, 1000, 200, tappable = true))))
        assertEquals(Walk.Move.Wait, walk().choose(filled))
    }

    @Test fun leavesARideThatIsAlreadyOpen() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"x","vehicle":"bike"}"""), model({ "home" }), {})
        assertEquals(listOf<Walk.Move>(Walk.Move.Back, Walk.Move.Back), listOf(walk.choose(list), walk.choose(screen("Gate 1", "Choose This Pickup"))))
        assertEquals("tap \"Bike\"", walk.name(walk.choose(screen("Food", "Bike"))))
    }

    @Test fun waitsForTheRidesAfterThePickup() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"Some Mall","vehicle":"bike"}"""), { _, _, _ -> error("no question needed") }, {})
        walk.choose(screen("Some Mall"))
        assertEquals("tap \"Choose This Pickup\"", walk.name(walk.choose(screen("Gate 1", "Choose This Pickup"))))
        // Half loaded, this can look like the start page of the app.
        repeat(3) { assertEquals(Walk.Move.Wait, walk.choose(screen("Offers", "Cash"))) }
        assertEquals("tap \"${list.items[1].label}\"", walk.name(walk.choose(list)))
    }

    private fun page(vararg lines: String) = Screen.of(Node("app", right = 1000, bottom = 2000, children = lines.mapIndexed { i, t -> Node("app", t, "", 0, i * 100, 1000, i * 100 + 100, tappable = true) }))
    private fun allowed(s: Screen, kind: Plan.Kind) = s.items.filter { Guard.taps(it, s, kind) }.map { it.label }

    private fun wish(goal: String, form: String = "{}") = Wish.of(JSONObject(form), goal, looks = false)

    @Test fun keepsWhatTheRequestSays() {
        // "Not" isn't "do", and a hyphen doesn't hide a switch.
        assertEquals(true, wish("Turn Wi-Fi on").on)
        assertEquals(false, wish("tắt Bluetooth").on)
        for (goal in listOf("don't turn off Wi-Fi", "đừng tắt wifi")) { assertEquals(goal, null, wish(goal).on); assertEquals(goal, true, wish(goal).details.isNotEmpty()) }
        // Half of the words isn't the user's.
        assertEquals("", wish("open dark mode", """{"thing":"dark mode","wanted":"dark schedule"}""").wanted)
        // Limits, times and days that the model left out.
        assertEquals(listOf("không quá 90.000", "ngày mai"), wish("đặt cơm không quá 90.000 ngày mai", """{"thing":"cơm"}""").details)
        assertEquals(listOf("under 50k"), wish("find a cable under 50k", """{"thing":"cable","details":["50k"]}""").details)
        assertEquals(listOf("for 4", "4 pm"), wish("book Ngon for 4 at 4 pm", """{"thing":"Ngon","details":["for 4"]}""").details)
        assertEquals(emptyList<String>(), wish("directions to Landmark 81", """{"thing":"Landmark 81"}""").details)
    }

    @Test fun checksOneLineAndOnlyWhatIsChosen() {
        val w = wish("tea, large, under 50k", """{"thing":"tea","details":["large","under 50k"]}""")
        assertEquals(listOf("large", "under 50k"), w.missing(page("Large", "under 50k")))
        assertEquals(listOf("under 50k"), w.missing(Screen.of(Node(app = "a", right = 1000, bottom = 2000, children = listOf(Node(app = "a", text = "Large", right = 1000, top = 100, bottom = 200, tappable = true, on = true))))))
    }

    @Test fun writesOnlyInRealSearchFields() {
        fun field(text: String, name: String = "", filled: Boolean = false) = Screen.of(Node(app = "a", right = 1000, bottom = 2000, children = listOf(
            Node(app = "a", text = text, name = name, right = 1000, top = 100, bottom = 200, tappable = true, field = true, filled = filled)))).items.single()
        listOf("Search", "Search, Button", "menu_search", "action_search", "search_action_bar", "homepage_search", "Tìm kiếm", "Search settings").forEach { assertEquals(it, true, Walk.OPENS_SEARCH.matches(Guard.split(it))) }
        listOf("Search history", "Clear search", "Delete recent search", "Research", "Search for a driver").forEach { assertEquals(it, false, Walk.OPENS_SEARCH.matches(Guard.split(it))) }
        assertEquals(true, Guard.enters(field("Search settings"), Plan.Kind.OTHER))
        for (f in listOf(field("Search or type a message"), field("find my keys", filled = true), field("Say something"), field("Nhập tin nhắn"), field("Tìm hoặc nhập nội dung"), field("Search or message"), field("Address"))) assertEquals(f.text, false, Guard.enters(f, Plan.Kind.OTHER))
        for (f in listOf(field("Search or type a message"), field("find my keys", filled = true), field("Say something"), field("Aa"), field("Display name"), field("Bio"))) assertEquals(f.text, false, Guard.types(f, Plan.Kind.OTHER))
        assertEquals(false, Guard.types(field("I'll be downstairs", filled = true), Plan.Kind.ORDER))
        assertEquals(true, Guard.enters(field("Where to?"), Plan.Kind.RIDE))
    }

    @Test fun lastingTapsAreTheUsers() {
        val s = page("Leave group", "Rời nhóm", "Reserve", "Apply", "Join", "RSVP", "Unsubscribe", "Archive", "Vote", "Yes", "OK", "Display")
        assertEquals(listOf("Display"), allowed(s, Plan.Kind.LOOKUP))
        assertEquals(listOf("Display"), allowed(s, Plan.Kind.OTHER))
    }

    @Test fun heedsWhatTheAppSaysAboutATap() {
        fun button(does: String = "", guarded: Boolean = false) = Node.parse(Node(app = "a", right = 1000, bottom = 2000, children = listOf(
            Node(app = "a", text = "Holiday", right = 1000, top = 100, bottom = 200, tappable = true, does = does, guarded = guarded))).json()).let(Screen::of)
        for (kind in listOf(Plan.Kind.LOOKUP, Plan.Kind.OTHER)) {
            assertEquals(listOf("Holiday"), allowed(button("open"), kind))
            for (s in listOf(button("Delete message"), button("Leave"), button(guarded = true))) assertEquals(emptyList<String>(), allowed(s, kind))
        }
    }

    @Test fun onlyTapsWhatOpensAPage() {
        fun rows(vararg nodes: Node) = Screen.of(Node(app = "com.android.settings", right = 1000, bottom = 2000, children = nodes.mapIndexed { i, n -> n.copy(app = "com.android.settings", right = 1000, top = i * 100, bottom = i * 100 + 90, tappable = true) }))
        // Names of pages, although they start like something to do.
        val menu = listOf("Lưu trữ", "Set up", "Import contacts", "Print settings", "Switch access", "Hide apps", "Thích ứng độ sáng", "OK Google settings", "Storage", "Sign in options")
        for (kind in listOf(Plan.Kind.LOOKUP, Plan.Kind.OTHER)) {
            assertEquals(menu, allowed(rows(*menu.map { Node(text = it) }.toTypedArray()), kind))
            for (l in listOf("Close account", "Forget network", "Unpair", "Trash", "Bin", "Swap", "Bỏ theo dõi", "Chốt đơn", "Nhận quà", "Hẹn lịch", "Log in", "Add", "Create", "Continue", "Next", "Purchase", "Discard draft"))
                assertEquals(l, emptyList<String>(), allowed(rows(Node(text = l)), kind))
            // What the app calls a button does something, unless it says where it leads.
            assertEquals(listOf("See all", "Search"), allowed(rows(Node(text = "See all", button = true), Node(text = "Try it", button = true), Node(text = "Search", button = true)), kind))
            assertEquals(emptyList<String>(), allowed(rows(Node(text = "5 minutes", choice = true)), kind))
        }
        for (l in listOf("Yes", "Archive", "Apply", "Join", "Leave group")) assertEquals(l, emptyList<String>(), allowed(rows(Node(text = l)), Plan.Kind.ORDER))
        // A button with only an icon goes by its name in the code.
        for (kind in listOf(Plan.Kind.LOOKUP, Plan.Kind.OTHER)) for (button in listOf(true, false)) {
            for (name in listOf("fab_compose", "btnArchive", "close_account", "likeButton", "saveButton", "mainFab")) assertEquals(name, emptyList<String>(), allowed(rows(Node(name = name, button = button)), kind))
            for (name in listOf("searchButton", "more_options", "btnMenu")) assertEquals(name, 1, allowed(rows(Node(name = name, button = button)), kind).size)
        }
        for (l in listOf("Power off", "End call", "Lock card", "Khoá thẻ", "Rút tiền", "Chuyển khoản", "Move to trash", "Empty bin", "Update all", "SOS")) assertEquals(l, emptyList<String>(), allowed(rows(Node(text = l)), Plan.Kind.OTHER))
        for (l in listOf("Turn off", "Restart", "Clear all", "Disconnect")) assertEquals(l, emptyList<String>(), allowed(rows(Node(text = l)), Plan.Kind.ORDER))
        // Another value than the one asked for is a question, also when the app doesn't say that these are choices.
        val timeout = Walk(plan(Plan.Kind.OTHER, "set the screen timeout to 2 minutes", """{"thing":"screen timeout","wanted":"2 minutes"}"""), chooser("5 minutes"), {})
        assertEquals(true, (timeout.choose(rows(Node(text = "5 minutes"), Node(text = "10 minutes"))) as Walk.Move.End).message.startsWith("I need you"))
        // Closing a ringing alarm ends it.
        val alarm = rows(Node(text = "Snooze"), Node(text = "Dismiss"), Node(text = "7:00"))
        assertEquals(false, "Dismiss" in allowed(alarm, Plan.Kind.LOOKUP))
        assertEquals(false, plan(Plan.Kind.LOOKUP, "x", "{}").let { Walk(it, { _, _, _ -> "{}" }, {}).choose(alarm) } is Walk.Move.Tap)
        assertEquals(emptyList<String>(), allowed(page("Lưu trữ"), Plan.Kind.OTHER))
        // The user gets what Agent may not tap.
        assertEquals(true, rows(Node(text = "Delete this draft")).let { Guard.last(it.items.single(), it, Plan.Kind.OTHER) })
    }

    @Test fun readsSimpleRequestsWithoutTheModel() {
        fun read(goal: String, app: String = "Settings", looks: Boolean = false) = Wish.read(goal, app, looks)?.let { Wish.of(it, goal, looks) }?.let { Triple(it.thing, it.wanted, it.on) }
        assertEquals(Triple("dark mode", "", true), read("Please turn on dark mode in Settings"))
        assertEquals(Triple("Wi-Fi", "", false), read("tắt Wi-Fi trong Settings"))
        assertEquals(Triple("Do not disturb", "", true), read("turn Do not disturb on"))
        assertEquals(Triple("screen timeout", "2 minutes", null), read("Set the screen timeout to 2 minutes"))
        assertEquals(Triple("cỡ chữ", "lớn", null), read("đổi cỡ chữ thành lớn"))
        assertEquals(Triple("Signal", "install", null), read("install Signal from Play Store", "Play Store"))
        assertEquals(Triple("battery level", "", null), read("What's my battery level in Settings?", looks = true))
        assertEquals(Triple("dung lượng pin", "", null), read("xem dung lượng pin", looks = true))
        // Anything else is Gemma's to read.
        for (goal in listOf("turn on dark mode and make the font large", "book a table for 4 at Quán Ngon", "đừng tắt Wi-Fi", "make it nicer")) assertEquals(goal, null, read(goal))
    }

    @Test fun saysWhatIsLeft() {
        val page = "Storage, 65% used, 166.8 GB, / 256 GB, (166.8 GB used in 256 GB)"
        assertEquals("About 89.2 GB left. $page", Walk.left("how much storage does my phone have left", page))
        assertEquals("About 6 GB left. Đã dùng 4 GB / 10 GB", Walk.left("còn bao nhiêu dữ liệu", "Đã dùng 4 GB / 10 GB"))
        assertEquals(page, Walk.left("how much storage is used", page))
        for (said in listOf("89 GB free of 256 GB", "Used 500 MB of 2 GB", "65% used")) assertEquals(said, Walk.left("how much is left", said))
    }

    @Test fun looksForWhatIsAskedAboutThePhone() {
        fun thing(goal: String, form: String) = Plan.make(goal, "Settings", emptyList()) { rules, _, _ -> if ("what a request is about" in rules) """{"kind":"lookup"}""" else form }.filled.let { it.optString("thing") to it.optString("wanted") }
        assertEquals("Android version" to "", thing("what Android version is this", """{"thing":"this","wanted":"Android version"}"""))
        assertEquals("Android version" to "", thing("what Android version does my phone have", """{"thing":"phone","wanted":"Android version"}"""))
        // The list only takes words from the request, so the model's own don't count.
        assertEquals("điện thoại của mình còn trống bao nhiêu" to "", thing("điện thoại của mình còn trống bao nhiêu", """{"thing":"điện thoại của mình","wanted":"dung lượng còn trống"}"""))
        // Nothing that the model named is in the request.
        assertEquals("apps use the most battery" to "", thing("which apps use the most battery in Settings", """{"thing":"power consumption"}"""))
        assertEquals("phone number" to "carrier", thing("which carrier has my phone number", """{"thing":"phone number","wanted":"carrier"}"""))
    }

    @Test fun findsLimitsAndNamesInBothLanguages() {
        assertEquals(listOf("under 50k", "19:30"), wish("a table at 19:30 under 50k", """{"thing":"table"}""").details.sortedDescending())
        assertEquals(emptyList<String>(), wish("turn on không làm phiền", """{"thing":"không làm phiền"}""").details)
        assertEquals(listOf("7:00"), wish("alarm for 7:00", """{"thing":"alarm"}""").details)
        assertEquals(true, Wish.has("Wi-Fi, connected", "wifi"))
        assertEquals(emptyList<String>(), wish("class on thứ hai tuần sau", """{"thing":"class","day":"thứ hai tuần sau"}""").missing(page("x").let { Screen.of(Node(app = "a", right = 1000, bottom = 2000, children = listOf(Node(app = "a", text = "Thứ hai tuần sau", right = 1000, top = 10, bottom = 90)))) }))
        fun shown(line: String) = wish("set the screen timeout to 2 minutes", """{"thing":"screen timeout","wanted":"2 minutes"}""").shown(Screen.of(Node(app = "a", right = 1000, bottom = 2000, children = listOf(Node(app = "a", text = line, right = 1000, top = 10, bottom = 90, tappable = true)))))?.label
        assertEquals(listOf("Screen timeout, 2 minutes", null, null), listOf("Screen timeout, 2 minutes", "Lock after screen timeout, 2 minutes", "A screen timeout of 2 minutes uses more battery").map(::shown))
    }

    @Test fun findsByNameAndThenByTheSearchOfTheApp() {
        val none = Ask { _, _, _ -> """{"leads":"no","id":0,"match":"different"}""" }
        val walk = Walk(plan(Plan.Kind.OTHER, "turn on dark mode", """{"thing":"dark mode"}"""), none, {})
        assertEquals("tap \"Search\"", walk.name(walk.choose(screen("Display", "Sound", "Search"))))
        // The field comes before what the search suggests, and the line with the name before the model.
        assertEquals("type \"dark mode\"", walk.name(walk.choose(screen("Recent: battery", "field:Search settings"))))
        assertEquals("tap \"Dark mode, Display\"", walk.name(walk.choose(screen("field:Search settings", "Dark mode, Display", "Battery"))))
        // The results of a search stay beside the page that one of them opened.
        val beside = Walk(plan(Plan.Kind.OTHER, "turn on dark mode", """{"thing":"dark mode"}"""), Ask { _, _, _ -> """{"leads":"yes","id":2}""" }, {})
        val found = arrayOf("field:Search: dark mode", "Turn on Dark mode, Battery", "Sound", "Dark mode, Display")
        assertEquals(listOf("tap \"Search\"", "type \"dark mode\"", "tap \"Dark mode, Display\"", false), listOf(beside.name(beside.choose(screen("Display", "Search"))), beside.name(beside.choose(screen("field:Search settings"))),
            beside.name(beside.choose(screen(*found))), "Battery" in beside.name(beside.choose(screen(*found, "Light", "Dark")))))
        // Two tiles instead of a switch.
        fun tiles(dark: Boolean) = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf("Light" to !dark, "Dark" to dark, "Dark mode schedule" to false).mapIndexed { i, (t, on) -> Node("app", t, "", 0, i * 100, 1000, i * 100 + 100, tappable = true, choice = i < 2, on = on) }))
        fun dark(goal: String, now: Boolean) = (Walk(plan(Plan.Kind.OTHER, goal, """{"thing":"dark mode"}"""), none, {}).choose(tiles(now)) as Walk.Move.End).message
        assertEquals(listOf("Ready: dark mode. Tap \"Dark\" yourself.", "I need you: Dark is selected already. Is that what you want?", "Ready: dark mode. Tap \"Light\" yourself."),
            listOf(dark("turn on dark mode", false), dark("turn on dark mode", true), dark("turn off dark mode", true)))
        // The field can come late, and a search that finds nothing is tried with one word.
        val late = Walk(plan(Plan.Kind.LOOKUP, "how much storage is used", """{"thing":"storage used"}"""), none, {})
        assertEquals(listOf("tap \"Search\"", "Wait", "type \"storage used\"", "type \"storage\""), listOf(screen("Display", "Search"), screen("Connections"), screen("field:Search settings"), screen("field:Search: storage used", "No results"))
            .map { late.name(late.choose(it)) })
        // The app's own name for its field says what the hint doesn't.
        val field = { name: String -> Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(Node("app", "What are you looking for?", name, 0, 0, 1000, 100, tappable = true, field = true)))).items.single() }
        assertEquals(listOf(true, false), listOf("search_src_text", "edit_text").map { Guard.types(field(it), Plan.Kind.LOOKUP) })
        assertEquals("tap \"Battery\"", Walk(plan(Plan.Kind.LOOKUP, "battery level", """{"thing":"battery level"}"""), none, {}).let { it.name(it.choose(screen("Display", "Battery"))) })
    }

    @Test fun asksBeforeARideAcrossTheCountry() {
        val walk = Walk(plan(Plan.Kind.RIDE, "", """{"destination":"Landmark 81","vehicle":"bike"}"""), model({ "places" }), {})
        walk.choose(screen("field:Where to?"))
        assertEquals(true, (walk.choose(screen("field:Where to?", "Landmark 81, Some Street, 1139 km")) as Walk.Move.End).message.contains("1139 km"))
    }

    @Test fun aNewNumberIsAnotherLine() {
        val s = page("20:30", "Bike, 53.000₫")
        fun like(text: String) = page(text).items.single()
        assertEquals(true, s.items.none { sameLine(it, like("19:30")) })
        assertEquals(true, s.items.any { sameLine(it, like("Bike, 52.000₫")) })
        assertEquals(false, sameLine(like("Room 2, 500.000₫"), like("Room 3, 500.000₫")))
    }

    @Test fun doneNeedsProof() {
        val w = wish("install Signal", """{"thing":"Signal","wanted":"install"}""")
        assertEquals(null, w.shown(page("Signal", "Install")))
        val dark = wish("turn on dark mode", """{"thing":"dark mode"}""")
        fun switches(vararg names: String) = Screen.of(Node(app = "a", right = 1000, bottom = 2000, children = names.mapIndexed { i, n ->
            Node(app = "a", text = n, right = 1000, top = i * 100, bottom = i * 100 + 90, tappable = true, switch = true, on = true) }))
        assertEquals(null, dark.switch(switches("Airplane mode", "Dark mode schedule")))
        assertEquals("Dark mode", dark.switch(switches("Airplane mode", "Dark mode"))?.let(Wish::name))
    }

    @Test fun aPageHidesTheOneBelowWhenTheAppUsesPartOfTheScreen() {
        fun page(name: String) = Node("app", right = 1500, bottom = 1800, children = (1..5).map { Node("app", "$name $it", "", 0, it * 100, 1500, it * 100 + 90, tappable = true) })
        val s = Screen.of(Node("app", right = 2100, bottom = 1800, children = listOf(Node("app", right = 1500, bottom = 1800, children = listOf(page("Old"), page("New"))))))
        assertEquals((1..5).map { "New $it" }, s.items.map { it.label })
    }

    /** A page can call the button that books anything, and write its accents in two ways. */
    @Test fun namesForBooking() {
        fun page(label: String, price: Boolean = true) = Screen.of(Node(app = "a", right = 1000, bottom = 2000, children = listOf(
            Node(app = "a", text = if (price) "Bike, 45.000₫" else "Bike", right = 1000, top = 300, bottom = 500, tappable = true),
            Node(app = "a", text = label, right = 1000, top = 1000, bottom = 1100, tappable = true, button = true))))
        fun taps(label: String, kind: Plan.Kind, price: Boolean = true) = page(label, price).let { s -> Guard.taps(s.items.first { it.y > 900 }, s, kind) }
        for (label in listOf("Gọi xe ngay", "Let's go", "Swipe to confirm", "Continue · 45.000₫", "Tiếp tục · 45.000₫", "결제하기", "下单")) assertEquals(label, false, taps(label, Plan.Kind.RIDE))
        for (label in listOf("Thanh toán", "Đặt đơn", "Xóa", "Gửi", "Đặt xe").map { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFD) }) for (kind in Plan.Kind.entries) assertEquals(label, false, taps(label, kind))
        assertEquals(false, taps("결제하기", Plan.Kind.ORDER))
        assertEquals(true, taps("Continue", Plan.Kind.RIDE, price = false))
    }
}
