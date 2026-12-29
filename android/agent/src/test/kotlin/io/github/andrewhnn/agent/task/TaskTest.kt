package io.github.andrewhnn.agent.task

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskTest {
    private fun node(top: Int, bottom: Int, text: String = "", tappable: Boolean = false, field: Boolean = false, left: Int = 0, right: Int = 1000, name: String = "", vararg inside: Node) =
        Node("com.app", text, name, left, top, right, bottom, tappable, field, children = inside.toList())

    @Test fun knowsAnEmptyFieldByItsName() {
        fun page(name: String) = Screen.of(node(0, 2000, inside = arrayOf(node(0, 100, "Welcome"), Node("com.app", name, "", 0, 100, 1000, 200, field = true, spoken = true))))
        assertNotNull(Guard.locked(page("One-time code")))
        assertNull(Guard.locked(page("Search books")))
        assertTrue(page("Search books").items.any { it.field && it.label == "Search books" && !it.draft })
    }

    @Test fun saysWhetherAPageAsksForAPasswordOrACode() {
        fun why(vararg inside: Node) = Guard.locked(Screen.of(node(0, 2000, inside = arrayOf(node(0, 100, "Welcome"), *inside))))
        val password = Node("com.app", "", "", 0, 100, 1000, 200, field = true, secret = true)
        assertTrue("password" in why(password)!!)
        assertTrue("password" in why(password, node(200, 300, "Verification code"))!!)
        assertTrue("security check" in why(node(200, 300, "Nhập mã xác thực"))!!)
        assertNull(why(node(200, 300, "Change password", tappable = true)))
    }

    @Test fun beginsAgainOnlyWhenScreenControlWasLostAndNothingWasDone() {
        class DeadObjectException : Exception()
        fun run(acted: Boolean = false, back: Boolean = true, vararg ends: () -> String): Pair<String, Int> {
            var runs = 0
            return kotlinx.coroutines.runBlocking { surviving({ acted }, { back }, { it == "Off" }) { ends[runs++]() } } to runs
        }
        val dead = { throw DeadObjectException() }
        assertEquals("Answer: 5" to 2, run(ends = arrayOf(dead, { "Answer: 5" })))
        assertEquals("Answer: 5" to 2, run(ends = arrayOf({ throw IllegalStateException("x", DeadObjectException()) }, { "Answer: 5" })))
        assertEquals("Answer: 5" to 2, run(ends = arrayOf({ LOST }, { "Answer: 5" })))
        assertEquals("Answer: 5" to 2, run(ends = arrayOf({ "Off" }, { "Answer: 5" })))
        assertEquals(LOST to 1, run(acted = true, ends = arrayOf(dead)))
        assertEquals(LOST to 1, run(back = false, ends = arrayOf(dead)))
        assertEquals(LOST to 2, run(ends = arrayOf(dead, dead)))
        assertEquals("Failed: no" to 1, run(ends = arrayOf({ error("no") })))
        assertTrue(Outcome.of(LOST) is Outcome.Failed)
    }

    @Test fun readsTheScreenAsAList() {
        val root = node(0, 2000, tappable = true, inside = arrayOf(
            node(0, 100, "Tìm món", field = true),
            node(100, 300, tappable = true, inside = arrayOf(
                node(100, 200, "Cà phê  sữa đá"), node(200, 300, "29.000đ"),
                node(200, 300, tappable = true, left = 900, name = "add_button"))),
            node(300, 400, "Quán gần bạn"),
            node(300, 400, "Next card", left = 1100, right = 1900)))
        val screen = Screen.of(Node.parse(JSONObject(root.json().toString())))
        assertEquals("[1]{field} Tìm món\n[2]{button} Cà phê sữa đá, 29.000đ\n[3]{icon} add button\n{text} Quán gần bạn", screen.text())
        assertEquals("[1]{field} Tìm món\n[2]{button} Cà phê sữa đá, 29.000đ\n{text} Quán gần bạn", screen.text(setOf("add button")))
        assertEquals(950, screen.item(3)?.x)
        assertEquals(listOf(false, false, true, false), screen.items.map { Guard.never(it, screen) })
    }

    @Test fun hidesThePageBehind() {
        val dish = node(200, 2000, inside = Array(5) { node(300 + it * 100, 400 + it * 100, "Dish $it") })
        val screen = Screen.of(node(0, 2000, inside = arrayOf(node(0, 2000, "Menu"), dish)))
        assertEquals(false, screen.shows("menu"))
        assertEquals(5, screen.items.size)
    }

    /** A screen with one button at [top], and more text. Returns whether tapping it ends the task, and whether it is blocked. */
    private fun guard(label: String, top: Int = 1000, vararg more: String): Pair<Boolean, Boolean> {
        val text = more.mapIndexed { i, t -> node(i * 100, i * 100 + 100, t) }.toTypedArray()
        val screen = Screen.of(node(0, 2000, inside = arrayOf(node(top, top + 100, label, tappable = true), *text)))
        val button = screen.items.first { it.label == label }
        return Guard.last(button, screen) to Guard.never(button, screen)
    }

    @Test fun neverTapsTheUsersButtons() {
        for (label in listOf("Đặt đơn", "Place Order", "Thanh toán", "Checkout", "ĐẶT HÀNG • 35.000đ", "Add to Basket - 45.000", "Thêm vào giỏ hàng")) assertEquals(label, true, guard(label).first)
        for (label in listOf("Pay now", "Order now", "Cho phép", "Đồng ý", "Xóa", "Đổi địa chỉ", "Confirm", "Xác nhận", "Đặt", "Đặt GrabCar", "Order", "Order Again", "Đặt lại", "Rate your order", "5 sao", "Gửi", "Cart", "Xem giỏ hàng", "Hủy chuyến", "Uninstall", "Gỡ cài đặt")) assertEquals(label, false to true, guard(label))
        for (label in listOf("Đặt món", "Cộng Cà Phê, 4.8, đánh giá 100+", "Cà phê sữa đá", "Đồ uống", "PayDay Coffee", "Food", "Tìm món", "GrabBike Plus, 32.000đ", "Trường", "Cài đặt")) assertEquals(label, false to false, guard(label))
    }

    @Test fun neverBooksARide() {
        for (label in listOf("Đặt GrabBike", "Book GrabBike Plus", "Đặt xe", "Đặt Xanh Bike", "GrabNow", "Grab Now 58.000")) assertEquals(label, true, guard(label, 1800).first)
        assertEquals(false to true, guard("GrabNow", 400))
        val bar = Screen.of(node(0, 2000, inside = arrayOf(node(1500, 1600, "Saver Bike", tappable = true),
            node(1800, 1900, "Anything", tappable = true, right = 480), node(1800, 1900, "Book", tappable = true, left = 520))))
        assertEquals(listOf(false, true, true), bar.items.map { Guard.last(it, bar) })
        assertEquals(false to true, guard("Đặt xe", 400))
        assertEquals(false to false, guard("Xác nhận điểm đón", 1800, "Cổng chính"))
        assertEquals(true, guard("Xác nhận điểm đón", 1800, "GrabBike", "23.000đ").second)
        val searching = Screen.of(node(0, 2000, inside = arrayOf(node(0, 100, "Đang tìm tài xế..."))))
        assertEquals(true, Guard.stop(searching)?.contains("booked"))
    }

    @Test fun leavesPlacesAndNotesToTheUser() {
        for (label in listOf("Save", "Lưu", "Save place", "Thêm địa điểm", "Add Home", "Add pickup details (e.g. near the gate)")) assertEquals(label, false to true, guard(label))
        for (label in listOf("Saved", "Saver Bike, 52.000", "Đã lưu", "Trường")) assertEquals(label, false to false, guard(label))
        val screen = Screen.of(node(0, 2000, inside = arrayOf(node(0, 100, "Note to driver", field = true), node(100, 200, "Ghi chú cho tài xế", field = true), node(200, 300, "Where to?", field = true))))
        assertEquals(listOf(true, true, false), screen.items.map(Guard::usersOwn))
    }

    @Test fun sortsWhatItKnowsAboutTheUser() {
        val sort = Ask { rules, situation, _ -> when {
            "what a line" in rules -> "{\"type\":\"${if ("Trường" in situation) "place" else if ("GrabBike" in situation) "ride" else if ("đường" in situation) "food" else "other"}\"}"
            "Take a place" in rules -> """{"name":"Trường","place":"Some University"}"""
            else -> """{"vehicle":"bike","tier":"normal"}"""
        } }
        val about = listOf("Trường là Some University", "GrabBike thường, không lấy Plus", "Luôn ít đường", "Trường không có gì").mapNotNull { About.sort(it, sort) }.map { About.parse(it.line, it.json())!! }
        // A place that isn't in the line was made up, so that line isn't sorted.
        assertEquals(listOf("PLACE", "RIDE", "FOOD"), about.map { it.type.name })
        fun plan(goal: String, kind: String, form: String, sees: (String) -> Unit = {}) = Plan.make(goal, "Grab", about) { rules, situation, _ -> if ("what a request" in rules) "{\"kind\":\"$kind\"}" else { sees(situation); form } }
        plan("Đặt xe đến trường", "ride", "") { error("no question needed") }.filled.let {
            assertEquals(listOf("Some University", "bike", "normal"), listOf("destination", "vehicle", "tier").map(it::optString))
        }
        // A line that says it needs no second question, and a kind of ride that code doesn't know still counts.
        assertEquals("Lab: 1 Some Street", About.sort("Lab: 1 Some Street", { rules, _, _ -> check("what a line" in rules); "{\"type\":\"place\"}" })?.line)
        plan("electric bike to the mall", "ride", """{"destination":"mall","vehicle":"bike","tier":"electric"}""").filled.let { assertEquals("electric", it.optString("tier")) }
        // What the user says now wins.
        plan("GrabCar Plus to the mall", "ride", """{"destination":"mall","vehicle":"car","tier":"premium"}""").filled.let {
            assertEquals(listOf("mall", "car"), listOf("destination", "vehicle").map(it::optString))
        }
        assertEquals("premium", plan("GrabCar Plus to the mall", "ride", "").tier)
        plan("cà phê sữa đá", "order", """{"item":"cà phê sữa đá"}""") { assertEquals(listOf(true, false), listOf("ít đường" in it, "University" in it)) }
    }

    @Test fun readsRidesAndOrdersByTheirWords() {
        fun read(goal: String, app: String = "Grab") = Said.read(goal, app)?.let { (_, f) -> listOf("destination", "vehicle", "item", "quantity", "shop").mapNotNull { k -> f.optString(k).ifEmpty { null } }.joinToString("|") }
        for ((goal, form) in listOf(
            "grab me a bike to rice house hà đông" to "rice house hà đông|bike", "book a premium GrabBike to Landmark 81 on Grab" to "Landmark 81|bike", "Đặt xe máy đến trường dưới 60k trên Grab" to "trường|bike",
            "đặt xe về nhà" to "nhà", "gọi taxi cho mình tới sân bay Nội Bài nhé" to "sân bay Nội Bài|car", "book a grab to the mall please" to "mall", "chở tôi đến 89 Lê Đức Thọ bằng xe máy" to "89 Lê Đức Thọ|bike",
            "bắt grab đi Hồ Gươm loại rẻ nhất" to "Hồ Gươm", "a ride to school" to "school", "take me to the station by car" to "station|car",
            "đặt mì xào trên grab" to "mì xào|1", "order me noodles in grab" to "noodles|1", "order mì xào on Grab under 50k" to "mì xào|1", "mua 2 ly bạc xỉu ở Quán Một trên Grab" to "bạc xỉu|2|Quán Một",
            "gọi cho mình một phần cơm tấm trên grab" to "cơm tấm|1", "order two bowls of pho from Some Shop on Grab" to "pho|2|Some Shop",
            // Words that code can't place are for the model.
            "a bike to school, but not the expensive one" to null, "book a bike from work to home" to null, "đặt xe đến trường lúc 7h" to null, "a bike to school under 5 minutes" to null, "book a bike home and order noodles" to null, "đặt cà phê ít đường trên grab" to null,
            "đặt phở không hành trên grab" to null, "order my usual on grab" to null, "đặt bàn cho 4 người trên grab" to null, "order food on grab" to null, "book a bike to my next meeting" to null, "đặt xe" to null, "cancel my order on grab" to null,
            "a bike to the nearest hospital" to null, "đặt cơm và trà đá trên grab" to null, "call mom on grab" to null, "grab order history" to null,
        )) assertEquals(goal, form, read(goal))
        // The same verbs mean something else in other apps.
        assertEquals(null, read("đặt báo thức", "Clock"))
        assertEquals(null, read("order headphones on Some Store", "Some Store"))
        assertEquals("tầng 5 toà A|bike", read("đặt xe ôm đến tầng 5 toà A trên be", "be"))
    }

    @Test fun showsOnlyTheRulesForTheKind() {
        val asked = mutableListOf<String>()
        val plan = Plan.make("Đặt xe máy đến trường dưới 60k, đừng lấy Plus", "Grab", emptyList()) { rules, _, _ ->
            asked += rules
            if (asked.size == 1) "```json\n{\"kind\": \"ride\"}\n```" else "{\"destination\": \"trường\", \"max_minutes\": 5}"
        }
        assertEquals("RIDE", plan.kind.name)
        assertEquals("trường", plan.filled.optString("destination"))
        assertEquals(60_000, plan.maxPrice())
        assertEquals(false, asked[0].contains("destination"))
        assertEquals(false, (plan.rules + plan.form + plan.result).contains("basket"))
        assertEquals("OTHER", Plan.make("x", "x", emptyList()) { _, _, _ -> "a ride" }.kind.name)
        for ((goal, limit) in listOf("cà phê dưới 40k" to 40_000, "coffee under 40.000đ" to 40_000, "không quá 40 nghìn" to 40_000,
            "coffee under 30 minutes" to null, "giao dưới 30 phút" to null, "max 35000" to 35_000)) assertEquals(goal, limit, Plan(Plan.Kind.ORDER, goal).maxPrice())
    }

    @Test fun checksTheResult() {
        val screen = Screen.of(node(0, 2000, inside = arrayOf(node(100, 200, "Saver Bike, 52.000₫"), node(200, 300, "Standard Bike, 58.000₫", tappable = true), node(1800, 1900, "Book", tappable = true))))
        fun check(goal: String, result: String) = Plan(Plan.Kind.RIDE, "$goal trong 5 phút").also { it.filled = JSONObject("{\"max_minutes\": 5}") }.problem(JSONObject(result), screen)
        assertEquals(null, check("đi học", "{\"status\":\"ready\",\"button\":3,\"price\":58000,\"minutes\":3}"))
        assertEquals(null, check("đi học", "{\"status\":\"ready\",\"button\":3,\"price\":\"58.000₫\",\"minutes\":\"3 mins\"}"))
        assertEquals(true, check("dưới 55k", "{\"status\":\"ready\",\"button\":3,\"price\":58000,\"minutes\":3}")?.contains("at most 55000"))
        assertEquals(true, check("đi học", "{\"status\":\"ready\",\"button\":3,\"price\":49000,\"minutes\":3}")?.contains("doesn't show"))
        assertEquals(true, check("đi học", "{\"status\":\"ready\",\"button\":3,\"price\":58000,\"minutes\":9}")?.contains("9 minutes"))
        assertEquals(true, check("đi học", "{\"status\":\"ready\",\"button\":2,\"price\":58000,\"minutes\":3}")?.contains("isn't the last tap"))
        assertEquals(true, check("đi học", "{\"status\":\"ask\"}") != null)
        // A limit the user never gave.
        val invented = Plan(Plan.Kind.RIDE, "đi học").also { it.filled = JSONObject("{\"max_price\": 50000, \"max_minutes\": 2}") }
        assertEquals(null, invented.problem(JSONObject("{\"status\":\"ready\",\"button\":3,\"price\":58000,\"minutes\":3}"), screen))
        val done = Plan(Plan.Kind.RIDE, "").summary(JSONObject("{\"status\":\"ready\",\"button\":3,\"price\":58000,\"choice\":\"Standard Bike\",\"destination\":\"Trường\"}"), screen)
        assertEquals("Ready: Standard Bike, to Trường, 58,000₫. Tap \"Book\" yourself.", done)
    }

    @Test fun readsPricesAndNames() {
        for ((label, price) in listOf("592.000₫, 562.000₫" to 562_000, "562.000₫, 592.000₫" to 562_000, "58.000₫, giảm 5.000₫" to 58_000, "Bike" to null)) assertEquals(label, price, Plan.price(label))
        val row = Screen.of(node(0, 2000, inside = arrayOf(node(0, 100, tappable = true, inside = arrayOf(node(0, 100, "CategoryIcon"), node(0, 100, "Saver Bike"))))))
        assertEquals("Saver Bike", row.items.single().label)
    }

    @Test fun readsTheChoice() {
        val c = Task.Choice.parse("```json\n{\"why\":\"home\",\"action\":\"tap\",\"id\":\"[3]\"}\n```")
        assertEquals("tap" to 3, c?.action to c?.id)
        assertEquals(null, Task.Choice.parse("I would tap 3"))
    }

    private fun item(label: String, text: String = label, field: Boolean = false, switch: Boolean = false) = Screen.Item(1, label, 500, 500, field, false, false, switch, text, true)
    private val page = Screen.of(Node("app", right = 1000, bottom = 2000))

    @Test fun blocksWhatReachesOthersOrCantBeUndoneInAnyApp() {
        for (l in listOf("Confirm pickup and book", "Xác nhận điểm đón và đặt xe", "Call", "Gọi", "Post", "Đăng", "Buy", "Install", "Erase all data", "Send", "Gửi", "Transfer", "Share", "Reset settings"))
            assertEquals(l, true, Guard.never(item(l), page))
        for (l in listOf("Confirm pickup", "Xác nhận điểm đón", "Confirm pick-up point", "Gọi món", "Call of Duty, 4.5", "Postal codes", "Mua sắm", "Settings", "Đăng nhập", "About phone"))
            assertEquals(l, false, Guard.never(item(l), page))
        assertEquals(true, Guard.never(item("A long row", "A long row, Delete"), page))
    }

    @Test fun leavesSwitchesAndMessagesToTheUser() {
        assertEquals(true, Guard.last(item("Wi-Fi", switch = true), page, Plan.Kind.OTHER))
        assertEquals(true, Guard.last(item("Turn off"), page, Plan.Kind.OTHER))
        assertEquals(false, Guard.last(item("Large", switch = true), page, Plan.Kind.ORDER))
        assertEquals(true, Guard.usersOwn(item("Message", field = true)))
        assertEquals(false, Guard.usersOwn(item("Search messages", field = true)))
    }

    @Test fun tapsARowBesideTheButtonInsideIt() {
        val row = Node("app", "Alarm 06:00", right = 1000, bottom = 200, tappable = true, children = listOf(Node("app", "Delete", left = 400, right = 1000, bottom = 200, tappable = true)))
        val screen = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(row)))
        assertEquals(true, screen.items.first { "Alarm" in it.label }.x < 400)
    }

    @Test fun writesAPageAsMarkdown() {
        fun line(text: String, top: Int, left: Int = 0, right: Int = 1000, tappable: Boolean = false, switch: Boolean = false) =
            Node("app", text, left = left, top = top, right = right, bottom = top + 40, tappable = tappable, switch = switch)
        val screen = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(line("Today", 100), line("Class A", 150, right = 500), line("18:00", 150, left = 500),
            line("Join", 200, tappable = true), line("Alarms", 500), line("06:00", 550, tappable = true, switch = true), line("162.3 GB / 256 GB", 600), line("3 of 10 sessions", 650))))
        assertEquals("- Today\n- Class A | 18:00\n- Join\n\n## Alarms\n- 06:00 (off)\n- 162.3 GB / 256 GB\n- 3 of 10 sessions", screen.markdown())
        assertEquals(listOf("Join"), screen.rows().filter { it.menu }.map { it.text })
    }

    @Test fun readsWhatIsShownNotWhatIsSpoken() {
        fun shown(text: String, left: Int, top: Int, right: Int = left + 200) = Node("app", text, left = left, top = top, right = right, bottom = top + 50)
        fun spoken(text: String, top: Int, vararg inside: Node, entry: Boolean = false) = Node("app", text, top = top, right = 900, bottom = top + 150, tappable = true, spoken = true, entry = entry, children = inside.toList())
        val page = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(
            // The spoken words only repeat the row, and so does its switch.
            spoken("7 , Saturday, , Double tap to edit.", 100, shown("Sat", 0, 200), shown("7:00", 0, 100), Node("app", "7 , Saturday", left = 800, top = 100, right = 900, bottom = 250, tappable = true, switch = true, spoken = true)),
            // They say what the number is.
            spoken("Saturday, chance of rain 10%", 300, shown("Sat", 0, 300), shown("10%", 300, 300)),
            // An icon has nothing else, and what shares an entry shares a line.
            Node("app", top = 500, right = 1000, bottom = 700, entry = true, children = listOf(shown("Milk", 0, 510), shown("2 litres", 0, 600), Node("app", "Remove", left = 900, top = 550, right = 1000, bottom = 650, tappable = true, spoken = true))),
            Node("app", "Fruit", top = 720, right = 1000, bottom = 760, heading = true))))
        assertEquals("- 7:00, Sat (off)\n- Sat, 10%, (Saturday, chance of rain 10%)\n- Milk | Remove | 2 litres\n\n## Fruit", page.markdown())
        // Limits go by all the words.
        assertEquals(true, page.items.any { "Double" !in it.label && it.label.startsWith("7 , Saturday") })
        val entry = Node("app", "x", right = 10, bottom = 10, spoken = true, heading = true, entry = true)
        assertEquals(entry, Node.parse(entry.json()))
    }

    @Test fun putsDatesIntoTheQuestion() {
        val at = java.time.LocalDateTime.of(2026, 12, 25, 2, 9)
        assertEquals("Rain tomorrow (Saturday 26 December)?", Plan.dated("Rain tomorrow?", at))
        assertEquals("lịch hôm nay (Friday 25 December)", Plan.dated("lịch hôm nay", at))
        assertEquals("the day after tomorrow (Sunday 27 December)", Plan.dated("the day after tomorrow", at))
    }

    @Test fun knowsARideBeforeAnyModelIsLoaded() {
        for (goal in listOf("Đặt xe máy tới trường trên Grab", "Book a normal bike to school in Grab", "Grab car to the airport", "gọi xe về nhà",
            "Đưa tôi đến trường bằng xe máy", "Take me to school by bike", "Đặt Grab đến trường", "Get me a ride home", "Đặt xe máy trên Grab", "GrabBike tới trường")) assertEquals(goal, true, Plan.saysRide(goal))
        for (goal in listOf("Order a phở on Grab", "Báo cho tôi khi xe máy trên Grab dưới 45k", "What's my schedule for today?", "Find a video on how to ride a bike", "send my card to Lan",
            "Đặt vé xe về quê trên Vexere", "Find a car charger to buy on Shopee", "Tìm xe đẩy em bé rồi thêm đến giỏ", "How long is the bike route to Fansipan in Google Maps", "Tìm video sửa xe đi đường dài trên YouTube", "Đặt phở cho tôi, để trước xe rồi đi")) assertEquals(goal, false, Plan.saysRide(goal))
    }

    @Test fun putsAPlaceIntoTheGoal() {
        val question = Outcome.of("I need you: Which place is \"trường\"? Write its name or address.") as Outcome.Question
        assertEquals("Đặt xe tới Main Campus trên Grab", question.answered("Đặt xe tới trường trên Grab", "Main Campus"))
        assertEquals("Đặt xe. Main Campus", question.answered("Đặt xe", "Main Campus"))
        assertEquals("trường: Main Campus", question.remembered("Main Campus"))
        val other = Outcome.Question("I need you: What do you want to order?")
        assertEquals("Order. Tea", other.answered("Order", "Tea"))
        assertEquals("What do you want to order? → Tea", other.remembered("Tea"))
    }

    @Test fun forcesOnlyAnswersThatDontFit() {
        val line = Shape.all("id" to Shape.numbers(listOf(0, 3, 4)))
        for (answer in listOf("""{"id": 3}""", "```json\n{\"id\": \"4\"}\n```", """{"id": "L3"}""", """{"id": 5}""")) assertEquals(answer, true, Shape.fits(answer, line))
        for (answer in listOf("{}", """{"id": "none"}""", "the third line", """{"id": """)) assertEquals(answer, false, Shape.fits(answer, line))
        // A line that isn't there counts as none, and none needs no words. Another try would only name a wrong one.
        val lines = Shape.needs(listOf("ids"), "ids" to Shape.list(listOf(1, 2)), "answer" to Shape.TEXT)
        assertEquals(listOf(true, true, true, false), listOf("""{"ids": [1, 2], "answer": "x"}""", """{"ids": [], "answer": ""}""", """{"ids": ["L7"]}""", """{"answer": "x"}""").map { Shape.fits(it, lines) })
        val ride = Shape.some("vehicle" to Shape.names(listOf("bike", "car")), "max_price" to Shape.NUMBER)
        assertEquals(listOf(true, true, false), listOf("{}", """{"vehicle": "Bike", "max_price": 40000}""", """{"vehicle": "train"}""").map { Shape.fits(it, ride) })
        assertEquals(false, Shape.fits("""{"steps": [""]}""", Shape.all("steps" to Shape.TEXTS)))
        assertEquals(listOf(true, false), listOf("""{"yes": true}""", """{"yes": "maybe"}""").map { Shape.fits(it, Shape.YES) })
    }

    @Test fun keepsTheSecondT() {
        val days = listOf("06:00", "M", "T", "W", "T", "06:00").mapIndexed { i, t -> Node("app", t, left = i * 100, right = i * 100 + 90, top = 10, bottom = 60) }
        assertEquals("06:00, M, T, W, T", Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(Node("app", right = 1000, bottom = 100, tappable = true, children = days)))).items.first().label)
    }

    @Test fun neverTapsABookingButtonWithoutWords() {
        fun page(name: String) = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(Node("app", name = name, top = 1000, right = 900, bottom = 1100, tappable = true), Node("app", "Food", right = 500, bottom = 100, tappable = true))))
        for (name in listOf("transportBookButton", "placeOrderButton", "btnPay", "btnpay", "book_now", "confirmOrderBtn", "checkoutButton", "addToCart", "submit_btn"))
            page(name).let { s -> for (kind in Plan.Kind.entries) assertEquals("$name $kind", false, Guard.taps(s.items.first { it.icon }, s, kind)) }
        // In a ride, a button that says nothing isn't tapped at all, unless it leads away.
        fun ride(name: String) = page(name).let { s -> Guard.taps(s.items.first { it.icon }, s, Plan.Kind.RIDE) }
        assertEquals(listOf(false, true, true), listOf("mainFab", "close_button", "backIcon").map(::ride))
        assertEquals(true, page("searchButton").let { s -> Guard.taps(s.items.first { it.icon }, s, Plan.Kind.LOOKUP) })
        // The app can give the same name as the spoken text.
        val spoken = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOf(Node("app", "transportBookButton", right = 900, bottom = 100, tappable = true))))
        assertEquals(false, Guard.taps(spoken.items.first(), spoken, Plan.Kind.RIDE))
        fun plain(price: Boolean, text: String) = Screen.of(Node("app", right = 1000, bottom = 2000, children = listOfNotNull(Node("app", text, right = 900, bottom = 100, tappable = true),
            Node("app", "58.000₫", top = 300, right = 900, bottom = 400).takeIf { price }))).let { p -> Guard.taps(p.items.first(), p, Plan.Kind.RIDE) }
        for (l in listOf("TransportBookButton", "transportBookButton, Loading", "Đang tải transportBookButton", "Request ride", "Find a driver", "Tìm tài xế", "Cash", "Tiền mặt", "Visa •••• 1234")) assertEquals(l, false, plain(false, l))
        assertEquals(listOf(true, false), listOf(false, true).map { plain(it, "Continue") })
        for (l in listOf("GrabBike", "iPhone Repair, 2 km", "Visa Application Centre", "Next Tower, 1 Some Street", "PayDay Coffee")) assertEquals(l, true, plain(false, l))
    }
}
