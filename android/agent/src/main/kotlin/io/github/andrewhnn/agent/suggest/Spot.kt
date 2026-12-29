package io.github.andrewhnn.agent.suggest

import io.github.andrewhnn.agent.recall.Clue
import io.github.andrewhnn.agent.recall.Private
import io.github.andrewhnn.agent.recall.plain
import org.json.JSONObject

/**
 * The text field with the cursor in the app in front. [name] is what its app calls it and [said] what the user reads in or beside it.
 * [filled] is how much is typed already: what it is never leaves the shell process. [type] is Android's `inputType`.
 * [id] tells apart two fields that are called the same. [keys] is where the keyboard begins, or 0.
 */
data class Spot(
    val app: String, val name: String, val said: String, val left: Int, val top: Int, val right: Int, val bottom: Int,
    val filled: Int = 0, val password: Boolean = false, val type: Int = 0, val id: Int = 0, val keys: Int = 0,
) {
    /** The same field, even when the keyboard or the page has moved it. */
    fun same(other: Spot) = id == other.id && like(other)

    /** The same field as far as its names tell. An app can build a field anew and give it another [id]. */
    fun like(other: Spot) = app == other.app && name == other.name && type == other.type && (said == other.said || filled != other.filled)

    /** Its text begins on the right, as in Arabic and Hebrew. */
    val rtl get() = said.firstOrNull { it.isLetter() }?.let { Character.getDirectionality(it) in RIGHT } == true

    fun json(): JSONObject = JSONObject().put("app", app).put("name", name).put("said", said).put("left", left).put("top", top).put("right", right).put("bottom", bottom)
        .put("filled", filled).put("password", password).put("type", type).put("id", id).put("keys", keys)

    companion object {
        private val RIGHT = setOf(Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC)

        /** Null when there is no field. */
        fun of(json: String): Spot? = if (json.isEmpty()) null else JSONObject(json).run {
            Spot(getString("app"), getString("name"), getString("said"), getInt("left"), getInt("top"), getInt("right"), getInt("bottom"), getInt("filled"), getBoolean("password"), getInt("type"), getInt("id"), getInt("keys"))
        }
    }
}

/** Which fields take a suggestion, and of what kind. Passwords, log-in codes, cards and accounts belong to the password app. */
object Fit {
    private val ANY = Clue.Kind.entries.toSet()

    /** What may be suggested in [spot], or nothing. [label] is the app's name. */
    fun kinds(spot: Spot, label: String): Set<Clue.Kind> {
        val words = plain(spot.name.replace(CAMEL, " ") + " " + spot.said)
        val kind = spot.type and CLASS
        val more = spot.type and VARIATION
        return when {
            spot.password || Private.app(spot.app, label) || Private.field(spot.said) || Private.field(words) -> emptySet()
            kind == TEXT && more in SECRET || kind == NUMBER && more == NUMBER_PASSWORD -> emptySet()
            // An address bar is for places in the web, and what stands there goes to a search engine with each letter.
            kind == TEXT && more == URI || BAR.containsMatchIn(words) -> emptySet()
            kind == DATE -> emptySet()
            kind == PHONE -> setOf(Clue.Kind.PHONE)
            // To whom a mail goes is the user's own choice.
            (kind == TEXT && more in MAIL || MAILED.containsMatchIn(words)) && (TO.containsMatchIn(words) || TO_ALONE.matches(plain(spot.said))) -> emptySet()
            kind == TEXT && more in MAIL -> setOf(Clue.Kind.EMAIL)
            CODE.containsMatchIn(words) -> setOf(Clue.Kind.CODE)
            kind == NUMBER -> if (CALL.containsMatchIn(words)) setOf(Clue.Kind.PHONE) else emptySet()
            // Any other code is one to log in, or a voucher.
            SOME_CODE.containsMatchIn(words) || TO.containsMatchIn(words) || TO_ALONE.matches(plain(spot.said)) -> emptySet()
            OTHER.containsMatchIn(words) -> emptySet()
            MAILED.containsMatchIn(words) -> setOf(Clue.Kind.EMAIL)
            CALL.containsMatchIn(words) -> setOf(Clue.Kind.PHONE)
            else -> ANY
        }
    }

    /** Whether [spot] says what it is for: a booking code, a phone number and the like, or a message. */
    fun clear(spot: Spot, label: String) = kinds(spot, label).let { it.isNotEmpty() && it != ANY } || MESSAGE.containsMatchIn(plain(spot.said))

    /** What is typed for [clue]: the same as the user would copy. */
    fun takes(spot: Spot, label: String, clue: Clue): Boolean = clue.kind in kinds(spot, label) &&
        (spot.type and CLASS != NUMBER || clue.text.all { it.isDigit() })

    private fun words(any: String) = Regex("(?<![a-z])(?:$any)(?![a-z])")
    private val CAMEL = Regex("(?<=[a-z])(?=[A-Z])")
    private val BAR = words("url|url bar|location bar|address bar|omnibox|search or type|web address|dia chi web")
    private val CODE = words("booking|reservation|confirmation (?:number|no)|pnr|reference|tracking|order (?:number|no|id|code)|ma dat cho|ma don(?: hang)?|ma ve|ma van don|so ve")
    private val MESSAGE = words("messages?|chat|reply|comments?|notes?|nhan tin|tin nhan|tra loi|binh luan|ghi chu")
    private val SOME_CODE = words("codes?|ma")
    private val TO = words("recipients?|nguoi nhan")
    private val TO_ALONE = Regex("to|cc|bcc|den|toi")
    private val MAILED = words("e ?mail")
    private val CALL = words("phone|mobile|tel|telephone|so dien thoai|sdt|dien thoai")
    private val OTHER = words("(?:first|last|full|middle|your|display) name|surname|ho (?:va )?ten|amount|price|so tien|birthday|date of birth|ngay sinh|subject|tieu de|zip|postal code")

    private const val CLASS = 0xf
    private const val VARIATION = 0xff0
    private const val TEXT = 1
    private const val NUMBER = 2
    private const val PHONE = 3
    private const val DATE = 4
    private const val URI = 0x10
    private const val NUMBER_PASSWORD = 0x10
    private val MAIL = setOf(0x20, 0xd0)
    private val SECRET = setOf(0x80, 0x90, 0xe0)
}
