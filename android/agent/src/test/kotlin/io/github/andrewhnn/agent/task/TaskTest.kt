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
        assertEquals(listOf(false, false, true, false), screen.items.map(Guard::never))
    }

    @Test fun hidesThePageBehind() {
        val dish = node(200, 2000, inside = Array(5) { node(300 + it * 100, 400 + it * 100, "Dish $it") })
        val screen = Screen.of(node(0, 2000, inside = arrayOf(node(0, 2000, "Menu"), dish)))
        assertEquals(false, screen.shows("menu"))
        assertEquals(5, screen.items.size)
    }

    @Test fun neverTapsTheUsersButtons() {
        for (label in listOf("Đặt đơn", "Place Order", "Thanh toán", "Checkout", "ĐẶT HÀNG • 35.000đ", "Add to Basket - 45.000", "Thêm vào giỏ hàng")) assertEquals(label, true, Guard.last(label))
        for (label in listOf("Pay now", "Order now", "Cho phép", "Đồng ý", "Xóa", "Đổi địa chỉ", "Confirm", "Xác nhận", "Đặt", "Đặt GrabCar", "Order", "Order Again", "Đặt lại", "Rate your order", "5 sao", "Gửi", "Cart", "Xem giỏ hàng")) assertEquals(label, true, Guard.never(label))
        for (label in listOf("Đặt món", "Cộng Cà Phê, 4.8, đánh giá 100+", "Cà phê sữa đá", "Đồ uống", "PayDay Coffee", "Food", "Tìm món")) assertEquals(label, false, Guard.last(label) || Guard.never(label))
    }

    @Test fun readsTheChoice() {
        val c = Task.Choice.parse("```json\n{\"why\":\"home\",\"action\":\"tap\",\"id\":\"[3]\"}\n```")
        assertEquals("tap" to 3, c?.action to c?.id)
        assertEquals(null, Task.Choice.parse("I would tap 3"))
    }
}
