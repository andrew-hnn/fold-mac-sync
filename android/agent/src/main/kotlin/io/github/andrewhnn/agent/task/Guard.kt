package io.github.andrewhnn.agent.task

/** What Agent never taps, whatever a model decides. The user does these. */
object Guard {
    /** Buttons that end the task: from here on it is the user's decision. */
    private val LAST = Regex("add to (?:basket|cart)|place (?:the |my )?order|confirm (?:the |my )?order|checkout|check out" +
        "|thêm vào giỏ|đặt đơn|đặt hàng|xác nhận đặt|xác nhận đơn|thanh toán|đặt xe", RegexOption.IGNORE_CASE)
    private val NEVER = Regex("\\b(?:pay|payment|order now|buy now|book|top up|transfer|subscribe|claim|log ?out|sign out|delete|remove|allow|agree|accept)\\b" +
        "|đặt ngay|mua ngay|nạp tiền|chuyển tiền|thêm thẻ|đăng ký|đăng xuất|xóa|xoá|cho phép|đồng ý|chấp nhận|nhận ưu đãi" +
        "|(?:đổi|sửa|thêm) địa chỉ|(?:change|edit|add) address", RegexOption.IGNORE_CASE)
    private val CHECK = Regex("captcha|\\botp\\b|mã xác (?:minh|thực)|verification code|unusual activity|hoạt động bất thường", RegexOption.IGNORE_CASE)

    fun last(label: String) = LAST.containsMatchIn(label)
    fun never(label: String) = NEVER.containsMatchIn(label)
    /** A login or security check: only the user goes on from here. */
    fun security(screen: Screen) = screen.secret || screen.items.any { CHECK.containsMatchIn(it.label) }
}
