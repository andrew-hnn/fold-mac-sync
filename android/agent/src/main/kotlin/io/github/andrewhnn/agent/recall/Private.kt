package io.github.andrewhnn.agent.recall

import io.github.andrewhnn.agent.task.Guard
import io.github.andrewhnn.agent.task.Screen

/** What is never kept, whatever the user has switched on. An app can also protect its own windows, see [Protected]. */
object Private {
    /** Banks, wallets, password and code apps, by package or name. Short words are matched whole, so "pay" doesn't stop "Payday". */
    private val APPS = Regex("(?<![a-z])(?:bank|banking|ebank|mobilebanking|ngan hang|wallet|vi dien tu|pay|payment|momo|zalopay|vnpay|viettelpay|paypal|wise|revolut|crypto|binance|coinbase|metamask" +
        "|authenticator|2fa|otp|password|passwords|passkey|mat khau|bitwarden|1password|onepassword|lastpass|keepass\\w*|dashlane|enpass|protonpass|vault|secure folder|samsungpass|knox" +
        "|vneid|vssid|vietcombank|vcb|techcombank|vietinbank|bidv|agribank|mbbank|mb bank|tpbank|vpbank|acb|sacombank|vib|hdbank|cake|timo)(?![a-z])")
    /** Bank packages often write their name in one word. */
    private val INSIDE = Regex("bank(?!rupt)|password|authenticator|wallet")

    /** Where nothing is worth keeping: the home screen, the notification shade, keyboards and Agent itself. */
    private val SYSTEM = Regex("^(?:android|com\\.android\\.settings|com\\.android\\.systemui|com\\.sec\\.android\\.app\\.launcher|io\\.github\\.andrewhnn\\.agent|moe\\.shizuku\\..*)$|launcher|inputmethod|honeyboard|permissioncontroller|packageinstaller|biometrics")
    private val INCOGNITO = Regex("incognito|(?:tab|che do|cua so) an danh|secret mode|che do bi mat|inprivate|private (?:tab|browsing|window)")

    fun app(app: String, label: String): Boolean {
        val name = plain("$app $label")
        return APPS.containsMatchIn(name) || INSIDE.containsMatchIn(name) || SYSTEM.containsMatchIn(app)
    }

    /** A page with a password, a login check or a private browser window. */
    fun page(screen: Screen): Boolean = Guard.locked(screen) != null || screen.items.any { INCOGNITO.containsMatchIn(plain(it.text)) }

    /** The [lines] without card numbers, one-time codes and passwords. */
    fun clean(lines: List<String>): List<String> = lines.filter { line -> !secret(line) }

    /** Whether [text] has a line that is never kept. */
    fun has(text: String): Boolean = text.lines().any(::secret)

    /** A text field for something that is never suggested, by what it is called: passwords, codes to log in, cards and accounts. */
    fun field(words: String): Boolean = plain(words).let { SECRET.containsMatchIn(it) || MONEY.containsMatchIn(it) || LOGIN.containsMatchIn(it) || WHO.containsMatchIn(it) || BARE.matches(it) }
    private val MONEY = Regex("(?<![a-z])(?:card ?(?:number|no|holder)|(?:name )?on (?:the |your )?card|(?:credit|debit) card|mm yy(?:yy)?|ccv|sort code|routing (?:number|no)|swift|bic|expiry|expiration|valid thru|so the|chu the|ngay het han|(?:bank )?account (?:number|no)|so tai khoan|iban|pin|username|user name|ten dang nhap)(?![a-z])")
    /** Codes to log in, which hints name in many ways. Only for fields: a line such as "Confirmation code: ABC123" can be about a booking. */
    private val LOGIN = Regex("(?<![a-z])(?:(?:sms|text message|authenticat(?:or|ion)|confirmation|access|activation|log ?in|sign ?in|backup|(?:two|2) (?:factor|step)) code|code (?:that )?(?:we|was|is|has been)(?: just)? (?:sent|texted)|code sent|code from your (?:phone|app|authenticator)" +
        "|\\d (?:digit|so)|ma (?:gom|gui|dang nhap|kich hoat)|passwort|kennwort|mot de passe|contrasena|senha)(?![a-z])")
    /** Papers that prove who someone is. */
    private val WHO = Regex("(?<![a-z])(?:cccd|cmnd|can cuoc|chung minh|ho chieu|passport|social security|ssn|national id|id (?:card|number)|tax (?:id|code)|ma so thue)(?![a-z])")
    private val BARE = Regex("(?:(?:enter|nhap) )?(?:the |your )?(?:\\d digit |\\d so )?(?:code|ma)")

    private fun secret(line: String) = SECRET.containsMatchIn(plain(line)) || CARD.findAll(line).any { m -> luhn(m.value.filter(Char::isDigit)) }
    private val SECRET = Regex("(?<![a-z])(?:otp|cvv|cvc|one time (?:code|password|pin)|verification code|security code|login code|ma xac (?:minh|thuc|nhan)|mat khau|password|passcode|ma pin|pin code|recovery (?:code|phrase|key)|seed phrase)(?![a-z])" +
        "|(?<![a-z])(?:is your|la ma) .{0,30}code|\\bg \\d{6}\\b")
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
    private const val SECURE = 0x2000L
    /** Whose window it is. Secure Folder and a work profile have their own number. */
    private val USER = Regex("^Window\\{\\S+ u(\\d+) ")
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
            if (USER.find(w)?.groupValues?.get(1)?.let { it !in OWN } == true) return@any true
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
