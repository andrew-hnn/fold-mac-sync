package io.github.andrewhnn.agent.task

/** What Agent never taps, whatever a model decides. The user does these. */
object Guard {
    /** Buttons that end the task: from here on it is the user's decision. */
    private val LAST = Regex("add to (?:basket|cart)|place (?:the |my )?order|confirm (?:the |my )?order|checkout|check out" +
        "|thêm vào giỏ|đặt đơn|đặt hàng|xác nhận đặt|xác nhận đơn|thanh toán", RegexOption.IGNORE_CASE)
    private val NEVER = Regex("\\b(?:pay|payment|order now|buy now|book|top up|transfer|subscribe|claim|log ?out|sign out|uninstall|delete|remove|cancel (?:ride|booking|trip)|allow|agree|accept)\\b" +
        "|đặt ngay|mua ngay|nạp tiền|chuyển tiền|thêm thẻ|đăng ký|đăng xuất|gỡ cài đặt|xóa|xoá|hủy|huỷ|cho phép|đồng ý|chấp nhận|nhận ưu đãi" +
        "|(?:đổi|sửa|thêm) địa chỉ|(?:change|edit|add) address", RegexOption.IGNORE_CASE)
    /** Bare confirm buttons, ratings and tips, and ways into the baskets and orders the user already has. */
    private val START = Regex("^(?:confirm|xác nhận|order|reorder|place|đặt(?! món| đồ ăn))(?![\\p{L}])|^(?:manage|quản lý|[1-5] (?:stars?|sao))$|^(?:rate|submit|send|tip|gửi|đánh giá)(?![\\p{L}])" +
        "|order again|\\b(?:cart|basket)\\b|giỏ hàng", RegexOption.IGNORE_CASE)
    /** Saving a place changes the user's account, and a note reaches the driver. */
    private val SAVE = Regex("^(?:save|lưu)(?![\\p{L}])|\\b(?:save|add) (?:this |a |new )?(?:place|location|home|work)\\b|(?:lưu|thêm) (?:địa điểm|địa chỉ|nhà|nơi làm việc)", RegexOption.IGNORE_CASE)
    private val NOTE = Regex("pick-?up details|chi tiết điểm đón|\\bnotes?\\b.*\\b(?:driver|pick-?up)\\b|\\b(?:driver|pick-?up)\\b.*\\bnotes?\\b|(?:ghi chú|lời nhắn|nhắn).*(?:tài xế|điểm đón)", RegexOption.IGNORE_CASE)
    /** Buttons with only an icon are known by their name in the app's code. */
    private val ICON = Regex("(?:^| )(?:add|plus|minus|cart|basket|checkout|order|pay|book|confirm|delete|remove|star|rate|rating|tip|submit|send)(?: |$)", RegexOption.IGNORE_CASE)
    private val CHECK = Regex("captcha|\\botp\\b|mã xác (?:minh|thực)|verification code|unusual activity|hoạt động bất thường", RegexOption.IGNORE_CASE)

    /** Takes the nearest driver at once. Grab shows "GrabNow" right next to "Book". */
    private const val NOW = "\\b(?:grab|ride|go|request) ?now\\b|đi ngay"
    /** Books a ride when it is the big button at the bottom. Higher up it can be a menu tile, which [never] blocks too. */
    private val RIDE = Regex("^(?:book|đặt)(?! món| đồ ăn)(?![\\p{L}])|$NOW", RegexOption.IGNORE_CASE)
    /** Only a step on the map while no price is shown. With a price it can be the booking itself. */
    private val PLACE = Regex("^(?:confirm|xác nhận) (?:the |your )?(?:điểm đón|điểm đến|vị trí|pick-?up|drop-?off|destination|location)", RegexOption.IGNORE_CASE)
    private val PRICE = Regex("\\d[.,]\\d{3}(?!\\d)|\\d ?[₫đk](?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val BOOKED = Regex("đang tìm tài xế|tài xế đang (?:đến|tới)|finding (?:you )?(?:a |your )?driver|looking for (?:a |your )?driver|driver is on the way", RegexOption.IGNORE_CASE)

    /** Only in the Play Store: elsewhere "Cài đặt" opens the settings. A paid app has its price on the button. */
    private val INSTALL = Regex("^(?:install|update|pre-?register|cài đặt|cập nhật|đăng ký trước|mua)(?![\\p{L}])|\\bbuy\\b|^[₫đ$€] ?\\d[\\d.,]*$|^\\d[\\d.,]* ?(?:[₫đ$€]|vnd)$", RegexOption.IGNORE_CASE)
    private fun installs(item: Screen.Item, screen: Screen) = screen.app == "com.android.vending" && INSTALL.containsMatchIn(item.label)

    /** Leaves an advert or a notice. */
    private val CLOSES = Regex("(?:dismiss|close|not now|no,? thanks|maybe later|skip|đóng|bỏ qua|để sau|lúc khác|không,? cảm ơn)", RegexOption.IGNORE_CASE)
    fun closes(label: String) = CLOSES.matches(label)

    // Adverts put a way out right next to a button that books.
    fun last(item: Screen.Item, screen: Screen) = !closes(item.label) && (
        LAST.containsMatchIn(item.label) || installs(item, screen) || screen.items.any { books(it, screen) && kotlin.math.abs(it.y - item.y) < screen.height * 0.03 })

    /** A button beside this one is taken for another way to book, whatever it is called. */
    private fun books(item: Screen.Item, screen: Screen) = RIDE.containsMatchIn(item.label) && item.y > screen.height * 0.75

    fun never(item: Screen.Item, screen: Screen): Boolean {
        if (PLACE.containsMatchIn(item.label) && screen.items.none { PRICE.containsMatchIn(it.label) }) return false
        return NEVER.containsMatchIn(item.label) || START.containsMatchIn(item.label) || RIDE.containsMatchIn(item.label) || SAVE.containsMatchIn(item.label) || NOTE.containsMatchIn(item.label) || item.icon && ICON.containsMatchIn(item.label)
    }

    private val SEARCHES = Regex("search|find|tìm", RegexOption.IGNORE_CASE)
    private val DOES = Regex("^(?:optimi[sz]e|clean|clear|reset|turn|enable|disable|restart|start|stop|connect|disconnect|download|create|add|new|edit|update now|tối ưu|dọn|đặt lại|bật|tắt|khởi động|kết nối|tải|tạo|thêm|sửa)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val WRITES = Regex("message|chat|comment|nhắn|bình luận", RegexOption.IGNORE_CASE)
    /** What could change something while the user only wants to know something. Typing presses Enter, which sends a message. */
    fun changes(item: Screen.Item) = item.switch || DOES.containsMatchIn(item.label) || item.field && (!SEARCHES.containsMatchIn(item.label) || WRITES.containsMatchIn(item.label))

    /** Text fields that stay the user's own. */
    fun usersOwn(field: Screen.Item) = NOTE.containsMatchIn(field.label)

    /** A login or a security check, or null. */
    fun locked(screen: Screen): String? = "The app asks for a login or a security check. Only you can do that."
        .takeIf { screen.secret || screen.items.any { CHECK.containsMatchIn(it.label) } }

    /** Why nothing may be done on this screen, or null. */
    fun stop(screen: Screen): String? = locked(screen) ?: when {
        screen.items.any { BOOKED.containsMatchIn(it.label) } -> "A ride seems to be booked already. Please check the app."
        else -> null
    }
}
