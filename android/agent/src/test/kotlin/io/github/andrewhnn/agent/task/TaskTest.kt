package io.github.andrewhnn.agent.task

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskTest {
    private fun node(top: Int, bottom: Int, text: String = "", tappable: Boolean = false, field: Boolean = false, left: Int = 0, right: Int = 1000, name: String = "", vararg inside: Node) =
        Node("com.app", text, name, left, top, right, bottom, tappable, field, children = inside.toList())

    @Test fun readsTheScreenAsAList() {
        val root = node(0, 2000, tappable = true, inside = arrayOf(
            node(0, 100, "Tìm món", field = true),
            node(100, 300, tappable = true, inside = arrayOf(
                node(100, 200, "Cà phê  sữa đá"), node(200, 300, "29.000đ"),
                node(200, 300, tappable = true, left = 900, name = "add_button"))),
            node(300, 400, "Quán gần bạn"),
            node(300, 400, "Next card", left = 1100, right = 1900)))
        val screen = Screen.of(Node.parse(JSONObject(root.json().toString())))
        assertEquals("[1] text field: Tìm món\n[2] Cà phê sữa đá, 29.000đ\n[3] add button\n[4] Quán gần bạn", screen.text())
        assertEquals("[1] text field: Tìm món\n[2] Cà phê sữa đá, 29.000đ\n[4] Quán gần bạn", screen.text(setOf("add button")))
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
        for (label in listOf("Pay now", "Order now", "Cho phép", "Đồng ý", "Xóa", "Đổi địa chỉ", "Confirm", "Xác nhận", "Đặt", "Đặt GrabCar", "Order", "Order Again", "Đặt lại", "Rate your order", "5 sao", "Gửi", "Cart", "Xem giỏ hàng", "Hủy chuyến")) assertEquals(label, false to true, guard(label))
        for (label in listOf("Đặt món", "Cộng Cà Phê, 4.8, đánh giá 100+", "Cà phê sữa đá", "Đồ uống", "PayDay Coffee", "Food", "Tìm món", "GrabBike Plus, 32.000đ", "Trường")) assertEquals(label, false to false, guard(label))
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

    @Test fun findsTheKindOfTask() {
        for ((goal, kind) in listOf("Đặt GrabBike thường đến trường trên Grab" to "RIDE", "Đặt xe máy rẻ nhất đến trường trên Grab" to "RIDE",
            "Order a coffee on Grab under 40k" to "ORDER", "Đặt cà phê sữa đá trên Grab" to "ORDER", "Đặt xe đi uống cà phê" to "ANY", "Mở Grab" to "ANY"))
            assertEquals(goal, kind, Plan.of(goal).kind.name)
        assertEquals("RIDE", Plan.of("Get me to school on Grab") { _, _ -> "```json\n{\"kind\": \"ride\"}\n```" }.kind.name)
        assertEquals("ANY", Plan.of("Get me to school on Grab") { _, _ -> "a ride" }.kind.name)
        assertEquals(false, Plan.of("Đặt cà phê").rules.contains("ride"))
        assertEquals(false, Plan.of("Gọi xe").rules.contains("basket"))
    }

    @Test fun checksThePriceLimit() {
        for ((goal, limit) in listOf("cà phê dưới 40k" to 40_000, "coffee under 40.000đ" to 40_000, "không quá 40 nghìn" to 40_000,
            "coffee under 30 minutes" to null, "giao dưới 30 phút" to null, "max 35000" to 35_000)) assertEquals(goal, limit, Plan.of(goal).limit)
        assertEquals(true, Plan.of("dưới 40k").tooExpensive("Add to Basket - 47.000") != null)
        for (label in listOf("Add to Basket - 40.000", "Book")) assertEquals(null, Plan.of("dưới 40k").tooExpensive(label))
        assertEquals(null, Plan.of("cà phê").tooExpensive("Add to Basket - 47.000"))
    }

    @Test fun readsTheChoice() {
        val c = Task.Choice.parse("```json\n{\"why\":\"home\",\"action\":\"tap\",\"id\":\"[3]\"}\n```")
        assertEquals("tap" to 3, c?.action to c?.id)
        assertEquals(null, Task.Choice.parse("I would tap 3"))
    }
}
