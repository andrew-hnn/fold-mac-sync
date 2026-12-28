package io.github.andrewhnn.agent.recall

import io.github.andrewhnn.agent.task.Guard
import io.github.andrewhnn.agent.task.Screen
import java.text.Normalizer

/** What is never kept, whatever the user has switched on. An app can also protect its own windows, see [Protected]. */
object Private {
    /** Banks, wallets, password and code apps, by package or name. Short words are matched whole, so "pay" doesn't stop "Payday". */
    private val APPS = Regex("(?<![a-z])(?:bank|banking|ebank|mobilebanking|ngan hang|wallet|vi dien tu|pay|payment|momo|zalopay|vnpay|viettelpay|paypal|wise|revolut|crypto|binance|coinbase|metamask" +
        "|authenticator|2fa|otp|password|passwords|passkey|mat khau|bitwarden|1password|onepassword|lastpass|keepass\\w*|dashlane|enpass|protonpass|vault|secure folder|samsungpass|knox" +
        "|vneid|vssid|vietcombank|vcb|techcombank|vietinbank|bidv|agribank|mbbank|mb bank|tpbank|vpbank|acb|sacombank|vib|hdbank|cake|timo|ocb|msb|shb|scb|ncb|pvcom|hsbc|cimb|uob|shinhan|woori|tnex|tcbs|moca|gpay|cash ?app|viettel ?money|mobifone ?money" +
        "|proton ?pass|nordpass|roboform|keeper|authy|aegis)(?![a-z])")
    /** Bank packages often write their name in one word. */
    private val INSIDE = Regex("bank(?!rupt)|password|authenticator|wallet|(?<![a-z])[a-z]{2,}pay(?![a-z])")

    /** Where nothing is worth keeping: the home screen, the notification shade, keyboards and Agent itself. */
    private val SYSTEM = Regex("^(?:android|com\\.android\\.settings|com\\.android\\.systemui|com\\.sec\\.android\\.app\\.launcher|io\\.github\\.andrewhnn\\.agent|moe\\.shizuku\\..*)$|launcher|inputmethod|honeyboard|permissioncontroller|packageinstaller|biometrics")
    private val INCOGNITO = Regex("incognito|(?:tab|che do|cua so) an danh|secret mode|che do bi mat|inprivate|private (?:tab|browsing|window)")

    fun app(app: String, label: String): Boolean {
        val name = plain("$app $label")
        return APPS.containsMatchIn(name) || INSIDE.containsMatchIn(name) || SYSTEM.containsMatchIn(app)
    }

    /** The site of a bank and the like, by its address. */
    private fun site(words: String) = words.lowercase().split(' ').any { w -> ADDRESS.matchEntire(w)?.groupValues?.get(1)?.let { app("", it) } == true }
    private val ADDRESS = Regex("(?:https?://)?((?:[\\w-]+\\.)+[a-z]{2,})(?:[/:?#]\\S*)?")

    /** Remembers for each browser whether it is on the site of a bank, because the address goes away while the page is scrolled. */
    class Sites {
        private val on = HashMap<String, Boolean>()
        @Synchronized fun private(screen: Screen): Boolean {
            val typed = screen.items.filter { it.field }.map { it.shown }.filter { t -> t.lowercase().split(' ').any(ADDRESS::matches) }
            if (typed.isNotEmpty()) on[screen.app] = typed.any(::site)
            // Some show the address as plain text at the top.
            return on[screen.app] == true || screen.items.any { !it.field && it.y < screen.height / 6 && site(it.shown) }
        }
    }

    /** The text of a screenshot that shows a private browser window or the site of a bank. */
    fun picture(lines: List<String>) = lines.any { INCOGNITO.containsMatchIn(plain(it)) } || lines.take(6).any(::site)

    /** A page with a password, a login check or a private browser window. */
    fun page(screen: Screen): Boolean = Guard.locked(screen) != null || screen.items.any { INCOGNITO.containsMatchIn(plain(it.text)) }

    /** The [lines] without card numbers, one-time codes and passwords. */
    fun clean(lines: List<String>): List<String> {
        val out = BooleanArray(lines.size)
        fun drop(i: Int, what: Regex) { if (i in lines.indices && what.matches(lines[i].trim())) out[i] = true }
        for ((i, line) in lines.withIndex()) {
            val named = SECRET.containsMatchIn(plain(line))
            if (named || login(line)) out[i] = true
            // What it is called and what it is can stand on two lines.
            if (named) { drop(i + 1, WORD); drop(i + 2, DIGITS) }
            if (named || CODE.containsMatchIn(lower(line)) && !ORDINARY.containsMatchIn(lower(line))) { drop(i - 1, DIGITS); drop(i + 1, DIGITS) }
            if (card(line)) { out[i] = true; for (near in i - 5..i + 5) drop(near, ON_CARD) }
        }
        return lines.filterIndexed { i, _ -> !out[i] }
    }

    /** Whether [text] has a line that is never kept. */
    fun has(text: String): Boolean = text.lines().let { clean(it).size < it.size }

    /** A text field for something that is never suggested, by what it is called: passwords, codes to log in, cards and accounts. */
    fun field(words: String): Boolean = plain(words).let { SECRET.containsMatchIn(it) || MONEY.containsMatchIn(it) || SIGNS.containsMatchIn(it) || WHO.containsMatchIn(it) || BARE.matches(it) }
    private val MONEY = Regex("(?<![a-z])(?:card ?(?:number|no|holder)|(?:name )?on (?:the |your )?card|(?:credit|debit) card|mm yy(?:yy)?|ccv|sort code|routing (?:number|no)|swift|bic|expiry|expiration|valid thru|so the|chu the|ngay het han|(?:bank )?account (?:number|no)|so tai khoan|iban|pin|username|user name|ten dang nhap)(?![a-z])")
    /** Codes to log in, which hints name in many ways. Only for fields: a line such as "Confirmation code: ABC123" can be about a booking. */
    private val SIGNS = Regex("(?<![a-z])(?:(?:sms|text message|authenticat(?:or|ion)|confirmation|access|activation|log ?in|sign ?in|backup|(?:two|2) (?:factor|step)) code|code (?:that )?(?:we|was|is|has been)(?: just)? (?:sent|texted)|code sent|code from your (?:phone|app|authenticator)" +
        "|\\d (?:digit|so)|ma (?:gom|gui|dang nhap|kich hoat)|passwort|kennwort|mot de passe|contrasena|senha)(?![a-z])")
    /** Papers that prove who someone is. */
    private val WHO = Regex("(?<![a-z])(?:cccd|cmnd|can cuoc|chung minh|ho chieu|passport|social security|ssn|national id|id (?:card|number)|tax (?:id|code)|ma so thue)(?![a-z])")
    private val BARE = Regex("(?:(?:enter|nhap) )?(?:the |your )?(?:\\d digit |\\d so )?(?:code|ma)")

    private fun lower(line: String) = Normalizer.normalize(line.lowercase(), Normalizer.Form.NFC)
    private fun card(line: String) = CARD.findAll(line).any { m -> luhn(m.value.filter(Char::isDigit)) }
    /** A code of digits that isn't said to be for an order, a trip and the like. */
    private fun login(line: String) = lower(line).let { (LOGIN.containsMatchIn(it) || IS_CODE.containsMatchIn(plain(it))) && !ORDINARY.containsMatchIn(it) }
    private val WORD = Regex("\\S{4,}|\\d{3}[ -]?\\d{0,3}")
    private val DIGITS = Regex("\\d{4,8}|\\d{3}[ -]\\d{3}")
    private val ON_CARD = Regex("\\d{3,4}|\\d{2} ?/ ?\\d{2,4}")
    // With the accents, because "mà" and "má" are everyday words. Text messages often leave them out.
    private val CODE = Regex("(?<!\\p{L})(?:code|pin|mã|ma)(?!\\p{L})")
    private const val NUMBER = "(?<![\\p{L}\\d.,/:])(?:\\d{4,8}|\\d{3}[ -]\\d{3})(?![\\p{L}\\d]|[.,/:-]\\d)"
    private val LOGIN = Regex("${CODE.pattern}.{0,40}$NUMBER|$NUMBER.{0,40}${CODE.pattern}")
    private val IS_CODE = Regex("(?<![a-z])(?:is your|la ma) .{0,30}code")
    private val ORDINARY = Regex("(?<!\\p{L})(?:booking|reservation|order|tracking|shipment|ticket|reference|ref|invoice|zip|postal|postcode|area|country|promo|voucher|discount|coupon" +
        "|đặt chỗ|đặt phòng|đơn|vé|vận đơn|hoá đơn|hóa đơn|khách hàng|giảm giá|khuyến mãi|số thuế|bưu điện|bưu chính|dat cho|dat phong|don hang|van don|ve|giam gia|khuyen mai)(?!\\p{L})")
    private val SECRET = Regex("(?<![a-z])(?:otp|cvv|cvc|one time (?:code|password|pin)|verification code|security code|login code|ma xac (?:minh|thuc|nhan)|mat khau|password|passcode|ma pin|pin code|recovery (?:code|phrase|key)|seed phrase)(?![a-z])" +
        "|\\bg \\d{6}\\b")
    private val CARD = Regex("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?!\\d)")

    /** The check digit that every card number has. */
    private fun luhn(digits: String) = digits.toSet().size > 1 && digits.reversed().mapIndexed { i, c -> (c - '0').let { if (i % 2 == 0) it else if (it > 4) it * 2 - 9 else it * 2 } }.sum() % 10 == 0
}

/**
 * Apps mark windows that must not be captured, such as a bank's or a private browser tab, and Android then leaves them out of screenshots.
 * The text can still be read by the shell, so Agent looks for that mark itself.
 */
object Protected {
    private val WINDOW = Regex("^ {2}Window #\\d+ ", RegexOption.MULTILINE)
    private val FLAGS = Regex("\\bfl=([^\\n}]*)")
    private val TYPE = Regex("\\bty=(\\S+)")
    private val DISPLAY = Regex("\\bmDisplayId=(\\d+)")
    /** The Android user that the app runs for: 0, and 95 for the second copy of a chat app. The Secure Folder is another one. */
    private val USER = Regex("^Window\\{\\w+ u(\\d+) ")
    private const val SECURE = 0x2000L
    /** The user, and Samsung's second copy of a chat app. */
    private val OWN = setOf("0", "95")
    private val HEX = Regex("(?:#|0x)?[0-9a-fA-F]{1,8}")
    private val NAMES = Regex("[A-Z][A-Z0-9_]*(?:[ |]+[A-Z][A-Z0-9_]*)*")

    /** [dump] is what `dumpsys window windows` says. True as well when it can't be told: then nothing is kept. */
    fun on(dump: String): Boolean {
        val apps = dump.split(WINDOW).drop(1).filter { w ->
            "isVisible=true" in w && DISPLAY.find(w)?.groupValues?.get(1) == "0" && TYPE.find(w)?.groupValues?.get(1)?.let { "APPLICATION" in it || it.toIntOrNull() in 1..99 } == true
        }
        return apps.isEmpty() || apps.any { w ->
            if (USER.find(w)?.groupValues?.get(1) !in OWN) return@any true
            val flags = FLAGS.find(w)?.groupValues?.get(1)?.trim() ?: return@any true
            when {
                // The Fold prints a bare hexadecimal number, others put # in front or write the names.
                HEX.matches(flags) -> flags.removePrefix("#").removePrefix("0x").toLong(16) and SECURE != 0L
                NAMES.matches(flags) -> "SECURE" in flags.split(' ', '|')
                else -> true
            }
        }
    }
}
