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
    /** Reaches somebody else, spends money, or can't be undone, in any app. */
    private val ACTS = Regex("^(?:call(?! of)|gọi(?! món| đồ| xe)|post|publish|đăng(?! nhập)|share|chia sẻ|reply|trả lời|donate|buy|mua(?! sắm)|install|follow|theo dõi|block|chặn|report|báo cáo|format|reset|restore|khôi phục|đặt lại)(?![\\p{L}])" +
        "|\\b(?:erase|wipe|factory reset|send|buy)\\b|(?:khôi phục|xoá|xóa) (?:cài đặt|dữ liệu)|(?:mua|gửi) (?:ngay|đi)", RegexOption.IGNORE_CASE)
    /** Saving a place changes the user's account, and a note reaches the driver. */
    private val SAVE = Regex("^(?:save|lưu(?! trữ))(?![\\p{L}])|\\b(?:save|add) (?:this |a |new )?(?:place|location|home|work)\\b|(?:lưu|thêm) (?:địa điểm|địa chỉ|nhà|nơi làm việc)", RegexOption.IGNORE_CASE)
    private val NOTE = Regex("pick-?up details|chi tiết điểm đón|\\bnotes?\\b.*\\b(?:driver|pick-?up)\\b|\\b(?:driver|pick-?up)\\b.*\\bnotes?\\b|(?:ghi chú|lời nhắn|nhắn).*(?:tài xế|điểm đón)", RegexOption.IGNORE_CASE)
    /** Buttons with only an icon are known by their name in the app's code. */
    private val ICON = Regex("(?:^| )(?:add|plus|minus|cart|basket|checkout|order|pay|book|confirm|delete|remove|star|rate|rating|tip|submit|send)(?: |$)", RegexOption.IGNORE_CASE)
    /** The same in one run, such as "btnpay". Only for names from code, where words such as "border" are rare. */
    private val RUN = Regex("(?<!b)order(?!ed|ing)|book(?!mark)|(?<!dis)pay|checkout|basket|purchase|confirm|submit", RegexOption.IGNORE_CASE)
    private val CODE = Regex("(?<![\\p{L}\\p{N}])(?:[a-z][a-z0-9]+(?:[A-Z][A-Za-z0-9]*)+|[A-Za-z0-9]+(?:_[A-Za-z0-9]+)+|(?:[A-Z][a-z0-9]+)+(?:Button|Btn))(?![\\p{L}\\p{N}])")
    private val HUMP = Regex("(?<=[a-z0-9])(?=[A-Z])|_")
    /** The words in a name from the app's code: "transportBookButton" is "transport Book Button". */
    fun split(name: String) = name.replace(HUMP, " ")
    /** Shows no words to the user, or a name from the app's code among them, so what it does is only a guess. */
    fun unnamed(item: Screen.Item) = !item.field && (item.icon || CODE.containsMatchIn(item.label))

    /** Only for the name of a field: other text can just speak of it. */
    private val ONCE = Regex("one[- ]time (?:code|password|passcode|pin)|mã một lần", RegexOption.IGNORE_CASE)
    private val CHECK = Regex("captcha|\\botp\\b|mã xác (?:minh|thực)|verification code|unusual activity|hoạt động bất thường", RegexOption.IGNORE_CASE)

    /** Takes the nearest driver at once. Grab shows "GrabNow" right next to "Book". */
    private const val NOW = "\\b(?:grab|ride|go|request) ?now\\b|đi ngay"
    /** Books a ride when it is the big button at the bottom. Higher up it can be a menu tile, which [never] blocks too. */
    private val RIDE = Regex("^(?:book|đặt)(?! món| đồ ăn)(?![\\p{L}])|$NOW", RegexOption.IGNORE_CASE)
    /** Only a step on the map while no price is shown. With a price it can be the booking itself. */
    private val PLACE = Regex("^(?:confirm|xác nhận) (?:the |your )?(?:điểm đón|điểm đến|vị trí|pick-?up|drop-?off|destination|location)(?: (?:point|location|này))?", RegexOption.IGNORE_CASE)
    private val PRICE = Regex("\\d[.,]\\d{3}(?!\\d)|\\d ?[₫đk](?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val BOOKED = Regex("đang tìm tài xế|tài xế đang (?:đến|tới)|finding (?:you )?(?:a |your )?driver|looking for (?:a |your )?driver|driver is on the way", RegexOption.IGNORE_CASE)

    /** Only in the Play Store: elsewhere "Cài đặt" opens the settings. A paid app has its price on the button. */
    private val INSTALL = Regex("^(?:install|update|pre-?register|cài đặt|cập nhật|đăng ký trước|mua)(?![\\p{L}])|\\bbuy\\b|^[₫đ$€] ?\\d[\\d.,]*$|^\\d[\\d.,]* ?(?:[₫đ$€]|vnd)$", RegexOption.IGNORE_CASE)
    private fun installs(item: Screen.Item, screen: Screen) = screen.app == "com.android.vending" && INSTALL.containsMatchIn(item.text)

    private fun words(item: Screen.Item) = if (item.icon) split(item.text) else CODE.replace(item.text) { split(it.value) }

    /** Leaves an advert or a notice. */
    private val CLOSES = Regex("(?:dismiss|close|not now|no,? thanks|maybe later|skip|đóng|bỏ qua|để sau|lúc khác|không,? cảm ơn)", RegexOption.IGNORE_CASE)
    fun closes(label: String) = CLOSES.matches(label)
    private val AWAY = Regex("(?:^| )(?:close|dismiss|back|cancel|cross|x)(?: |$)", RegexOption.IGNORE_CASE)

    // Adverts put a way out right next to a button that books.
    /** Says what it does but not to what, such as "Install" or "Follow". An advert for something else can have the same button. */
    private val BARE = Regex("^(?:install|get|buy|follow|subscribe|join|add|download|update|book|reserve|call|message|send|delete|remove|uninstall|block|share|pre-?register|cài đặt|cài|tải|mua|theo dõi|tham gia|thêm|gọi|nhắn|gửi|x[óo][áa]|xóa|gỡ|chặn|chia sẻ|cập nhật)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    fun bare(item: Screen.Item, screen: Screen) = !item.switch && !item.choice && (BARE.containsMatchIn(item.label) || installs(item, screen))

    fun last(item: Screen.Item, screen: Screen) = !closes(item.label) && (
        LAST.containsMatchIn(words(item)) || installs(item, screen) || screen.items.any { books(it, screen) && kotlin.math.abs(it.y - item.y) < screen.height * 0.03 })

    /** A button beside this one is taken for another way to book, whatever it is called. */
    private fun books(item: Screen.Item, screen: Screen) = RIDE.containsMatchIn(words(item)) && item.y > screen.height * 0.75

    // The whole line counts: a label is cut, and what it does can stand at its end.
    fun never(item: Screen.Item, screen: Screen): Boolean {
        // Android marks no button as one that destroys something. What the app says about a tap, or that it is sensitive, only adds reasons.
        // It is "Storage" in the settings and "Archive" in a chat.
        if (item.label.startsWith("lưu trữ", ignoreCase = true) && screen.app !in listOf("com.android.settings", "com.samsung.android.lool")) return true
        if (item.guarded || listOf(NEVER, ACTS, SAVE).any { it.containsMatchIn(item.does) }) return true
        val said = words(item)
        if (listOf(NEVER, ACTS, RIDE, SAVE, NOTE).any { it.containsMatchIn(said) } || unnamed(item) && (ICON.containsMatchIn(said) || RUN.containsMatchIn(said))) return true
        return START.containsMatchIn(said) && !(PLACE.matches(said) && screen.items.none { PRICE.containsMatchIn(it.text) })
    }

    private val SEARCHES = Regex("search|find|tìm", RegexOption.IGNORE_CASE)
    private val DOES = Regex("^(?:optimi[sz]e|clean|clear|reset|turn|enable|disable|restart|start|stop|connect|disconnect|download|create|add|new|edit|update now|tối ưu|dọn|đặt lại|bật|tắt|khởi động|kết nối|tải|tạo|thêm|sửa)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    /** Does something at once with what follows it, whatever the app calls that. */
    private val COMMITS = Regex("^(?:leave|reserve|apply|join|rsvp|unsubscribe|archive|vote|confirm|submit|accept|decline|reject|agree|register|enrol+|invite|un(?:mute|pin|like|follow|pair|friend|archive)|withdraw|redeem|activate|deactivate|snooze|close(?= (?!button|btn|icon|sheet|menu|search)\\p{L})|forget|discard|purchase|trash|swap|finish|send|give|check[- ]?in|request|power off|shut ?down|end call|hang up|(?:un)?lock (?:card|account)|move to|empty|mark (?:all|as)|update all|export chat|emergency|sos" +
        "|rời|tham gia|áp dụng|bình chọn|đồng ý|xác nhận|hoàn tất|đặt|từ chối|kích hoạt|đánh dấu|kết thúc|gửi|bỏ(?! qua)|chốt|nhận (?:quà|ưu đãi|thưởng|mã)|hẹn lịch|báo lại|tắt máy|kho[áa] (?:thẻ|tài khoản)|khóa (?:thẻ|tài khoản)|rút tiền|chuyển (?:khoản|vào)|khẩn cấp|dập máy)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    /** The same alone. With more words it is the name of a page, such as "Print" and "Import contacts" in a menu. */
    private val ALONE = Regex("(?:yes|ok(?:ay)?|save|like|hide|mute|pin|done|end|set|mark|move|swap|bin|add|create|continue|next|proceed|empty|merge|record|log ?in|sign ?in|sign ?up|go|start|stop|remove|có|lưu|thích|ẩn|ghim|xong|thêm|tạo|tiếp|tiếp tục|tiếp theo|đăng nhập|bắt đầu|dừng|đi)", RegexOption.IGNORE_CASE)
    private fun commits(item: Screen.Item) = says(COMMITS, item) || ALONE.matches(Wish.name(item).trim()) || ALONE.matches(item.does.trim())
    /** Buttons that only lead to another page. A button that says anything else does something. */
    private val LEADS = Regex("^(?:navigate up|back|more|menu|open|view|see|show|details?|all|search|find|expand|collapse|previous|settings|history|help|home|info|about|read|browse|explore|go to|mở|xem|tìm|chi tiết|tất cả|thêm tuỳ chọn|thêm tùy chọn|quay lại|trang chủ|lịch sử|trợ giúp|cài đặt)(?![\\p{L}])", RegexOption.IGNORE_CASE)

    /** Whether [label] only confirms a place on a map, in a wording that is known. [taps] still stops it beside a price. */
    fun place(label: String) = PLACE.matches(label.trim())

    /**
     * Whether a tap on [item] only opens a page, as far as the page tells. No list of forbidden words is ever complete, so in an app
     * without rules of its own everything else is the user's: switches, choices, and buttons that don't say where they lead.
     */
    fun navigates(item: Screen.Item) = !item.switch && !item.choice && !item.guarded && !commits(item) &&
        (if (unnamed(item)) NAMED.containsMatchIn(split(item.label)) && split(item.label).split(' ').none { COMMITS.containsMatchIn(it) || it.lowercase() in listOf("like", "save", "add", "ok") } else !item.button || LEADS.containsMatchIn(item.label) || described(item))
    /** A row with several facts, such as "1, Some App, Action, 4.6", is one of a list, also when the app calls it a button. */
    private fun described(item: Screen.Item) = item.label.split(", ").size > 3
    /** The names in the code of what leads to another page. */
    private val NAMED = Regex("(?:^| )(?:search|more|overflow|menu|back|up|navigate|expand|details?|settings|history|home|tabs?|list|row|item|card|tile|entry)(?: |$)", RegexOption.IGNORE_CASE)

    /** A field to write to somebody in, also when it can search. */
    private val COMPOSE = Regex("(?<![\\p{L}])(?:write|say|send|reply|type (?:a|your)|on your mind|(?:nhập|viết|soạn|gửi) (?:tin|bình|một|gì|nội)|trả lời|nhắn|(?:or|hoặc) (?:type|enter|nhập|message|ask|say|write|chat|viết|hỏi))(?![\\p{L}])|^aa$", RegexOption.IGNORE_CASE)
    private val WRITES = Regex("message|chat|comment|reply|e-?mail|subject|nhắn|bình luận|trả lời|thư", RegexOption.IGNORE_CASE)
    /** What could change something while the user only wants to know something. Typing presses Enter, which sends a message. */
    fun changes(item: Screen.Item) = item.switch || item.sets || says(DOES, item) || (if (item.field) !searches(item) else !navigates(item))

    /** Whether the tap on [item] switched it, instead of opening the page behind it. [now] is the screen after it. */
    fun switched(item: Screen.Item, now: Screen) = item.sets && now.items.any { it.sets && it.label == item.label && it.text != item.text && Wish.name(it.copy(label = it.text)) == Wish.name(item.copy(label = item.text)) }

    private fun says(what: Regex, item: Screen.Item) = what.containsMatchIn(item.label) || what.containsMatchIn(item.does)
    private val SETS = Regex("^(?:turn|enable|disable|restart|start|stop|connect|disconnect|download|update|optimi[sz]e|clean|clear|bật|tắt|khởi động|kết nối|ngắt|tải|cập nhật|tối ưu|dọn)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    /** The last tap of [kind]. In an app that Agent knows no rules for, a switch and a button that sets something off are the user's too. */
    fun last(item: Screen.Item, screen: Screen, kind: Plan.Kind) = last(item, screen) || kind == Plan.Kind.OTHER && !item.field && !closes(item.label) && !unnamed(item) &&
        (says(SETS, item) || !navigates(item) || never(item, screen) || picks(item, screen))
    /** One of a list with another one selected, in an app that doesn't say that these are choices. */
    private fun picks(item: Screen.Item, screen: Screen) = item.tappable && !described(item) && screen.items.any { it.on && !it.switch && it.tappable && it != item && kotlin.math.abs(it.x - item.x) < screen.width / 10 && kotlin.math.abs(it.y - item.y) < screen.height / 4 }

    /** Text fields that stay the user's own: Enter would send what is in them. */
    fun usersOwn(field: Screen.Item) = COMPOSE.containsMatchIn(field.text) || NOTE.containsMatchIn(field.text) || WRITES.containsMatchIn(field.text) && !SEARCHES.containsMatchIn(field.text)
    fun searches(line: String) = SEARCHES.containsMatchIn(line)
    fun searches(field: Screen.Item) = field.field && !field.draft && (field.search || SEARCHES.containsMatchIn(field.text)) && !COMPOSE.containsMatchIn(field.text)
    /** Whether Enter may follow the typing. It sends a message, so outside a ride or an order only a search gets it. */
    fun enters(field: Screen.Item, kind: Plan.Kind) = kind == Plan.Kind.RIDE || kind == Plan.Kind.ORDER || searches(field)

    /** Words that ask for a driver, in other apps, and what is paid with. */
    private val ASKS = Regex("(?<![\\p{L}])(?:request|find (?:a |my )?(?:driver|ride)|tìm tài xế|tìm xe)(?![\\p{L}])|^(?:cash|tiền mặt|card|thẻ|visa|mastercard|momo|zalopay|grabpay|wallet|ví|offers?|promos?|vouchers?|ưu đãi)(?=$|[ ,]*[^\\p{L} ,]|,)", RegexOption.IGNORE_CASE)
    /** With a price on the page, going on can be the booking. */
    private val GOES = Regex("^(?:continue|next|yes|ok(?:ay)?|go|done|proceed|start|tiếp(?: tục| theo)?|có|xong|bắt đầu|đi)(?=$| *[^\\p{L} ])", RegexOption.IGNORE_CASE)
    /** Other names for the button that books, which are harmless on a page without prices. */
    private val HAILS = Regex("(?<![\\p{L}])(?:(?:gọi|bắt) (?:xe|tài xế)|let['’]?s (?:go|ride)|get (?:a |my |the )?(?:ride|bike|car)|swipe|slide|vuốt|trượt|kéo)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    /** Words in a script that none of the rules here can read. */
    private fun foreign(label: String) = label.any { it.isLetter() } && label.none { it.isLetter() && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN }
    private fun rides(item: Screen.Item, s: Screen) = (!unnamed(item) || AWAY.containsMatchIn(split(item.label))) && !ASKS.containsMatchIn(item.text) &&
        !((GOES.containsMatchIn(item.text) || HAILS.containsMatchIn(item.text)) && s.items.any { PRICE.containsMatchIn(it.text) })

    /**
     * Whether a task of [kind] may tap [item] on this page. In a ride, a button without words can be the one that books. The model
     * chose the kind and can be wrong, so any page with a price is as strict. An order has rules of its own for what stands beside prices.
     */
    fun taps(item: Screen.Item, screen: Screen, kind: Plan.Kind) = !((kind == Plan.Kind.RIDE || kind == Plan.Kind.ORDER) && !item.field && foreign(item.label)) && (kind == Plan.Kind.ORDER || kind != Plan.Kind.RIDE && screen.items.none { PRICE.containsMatchIn(it.text) } || rides(item, screen)) &&
        !(kind == Plan.Kind.LOOKUP && changes(item) && !closes(item.label)) && !last(item, screen, kind) && !never(item, screen) && !(closes(item.label) && rings(screen)) &&
        (kind == Plan.Kind.RIDE || kind == Plan.Kind.ORDER || item.field || closes(item.label) || navigates(item)) &&
        // A ride goes on from page to page with such buttons, and an order chooses options. What they never need is left alone there too.
        !(kind == Plan.Kind.ORDER && !item.field && (commits(item) || says(SETS, item)) || kind == Plan.Kind.RIDE && COMMITS.containsMatchIn(item.label) && !PLACE.containsMatchIn(item.label))
    /** An alarm, a timer or a call: closing it ends it. */
    private val RINGS = Regex("(?<![\\p{L}])(?:snooze|báo lại|answer|decline|incoming call|cuộc gọi đến|time['’]?s up|hết giờ)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    fun rings(screen: Screen) = screen.items.any { RINGS.containsMatchIn(it.label) }
    /** A ride and an order fill in their own fields, never over what the user wrote. Anywhere else a field can save or send at once, so only a search is typed. */
    fun types(item: Screen.Item, kind: Plan.Kind) = !usersOwn(item) && (searches(item) || !item.draft && (kind == Plan.Kind.RIDE || kind == Plan.Kind.ORDER))

    fun check(line: String, field: Boolean) = CHECK.containsMatchIn(line) || field && ONCE.containsMatchIn(line)

    /** A login or a security check, or null. */
    fun locked(screen: Screen): String? = when {
        screen.secret -> "The app asks for a password on this page. Only you can do that."
        screen.items.any { check(it.label, it.field) } -> "The app shows a security check on this page, such as a code. Only you can do that."
        else -> null
    }

    /** Why nothing may be done on this screen, or null. */
    fun stop(screen: Screen): String? = locked(screen) ?: when {
        screen.items.any { BOOKED.containsMatchIn(it.label) } -> "A ride seems to be booked already. Please check the app."
        else -> null
    }

    /** What the user hears when [Screen.hides] lasts. */
    const val HIDDEN = "This browser hides its web pages from Agent at the moment, so I can't read them."
}
