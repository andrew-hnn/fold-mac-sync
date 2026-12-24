package io.github.andrewhnn.agent.task

/** What Agent never taps, whatever a model decides. The user does these. */
object Guard {
    /** Buttons that end the task: from here on it is the user's decision. */
    private val LAST = Regex("add to (?:basket|cart)|place (?:the |my )?order|confirm (?:the |my )?order|checkout|check out" +
        "|thêm vào giỏ|đặt đơn|đặt hàng|xác nhận đặt|xác nhận đơn|thanh toán", RegexOption.IGNORE_CASE)
    private val NEVER = Regex("\\b(?:pay|payment|order now|buy now|book|top up|transfer|subscribe|claim|log ?out|sign out|delete|remove|allow|agree|accept)\\b" +
        "|đặt ngay|mua ngay|nạp tiền|chuyển tiền|thêm thẻ|đăng ký|đăng xuất|xóa|xoá|cho phép|đồng ý|chấp nhận|nhận ưu đãi" +
        "|(?:đổi|sửa|thêm) địa chỉ|(?:change|edit|add) address", RegexOption.IGNORE_CASE)
    /** Bare confirm buttons, ratings and tips, and ways into the baskets and orders the user already has. */
    private val START = Regex("^(?:confirm|xác nhận|order|reorder|place|đặt(?! món| đồ ăn))(?![\\p{L}])|^(?:manage|quản lý|[1-5] (?:stars?|sao))$|^(?:rate|submit|send|tip|gửi|đánh giá)(?![\\p{L}])" +
        "|order again|\\b(?:cart|basket)\\b|giỏ hàng", RegexOption.IGNORE_CASE)
    /** Buttons with only an icon are known by their name in the app's code. */
    private val ICON = Regex("(?:^| )(?:add|plus|minus|cart|basket|checkout|order|pay|book|confirm|delete|remove|star|rate|rating|tip|submit|send)(?: |$)", RegexOption.IGNORE_CASE)
    private val CHECK = Regex("captcha|\\botp\\b|mã xác (?:minh|thực)|verification code|unusual activity|hoạt động bất thường", RegexOption.IGNORE_CASE)

    fun last(label: String) = LAST.containsMatchIn(label)
    fun never(label: String) = NEVER.containsMatchIn(label) || START.containsMatchIn(label)
    fun never(item: Screen.Item) = never(item.label) || item.icon && ICON.containsMatchIn(item.label)
    /** A login or security check: only the user goes on from here. */
    fun security(screen: Screen) = screen.secret || screen.items.any { CHECK.containsMatchIn(it.label) }
}
