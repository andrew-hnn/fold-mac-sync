package io.github.andrewhnn.agent.task

import org.json.JSONObject
import java.text.Normalizer

/**
 * What a goal is about, found before the task starts. The model then gets only the rules for that kind of task: rules for other
 * kinds leak into its choices, and cost a small model room. What was found is also checked in plain code, see [tooExpensive].
 */
class Plan(val kind: Kind, val limit: Int? = null) {
    /** [ANY] is a goal that fits neither, or both. Its rules cover everything. */
    enum class Kind { ORDER, RIDE, ANY }

    val rules: String = listOfNotNull(
        "You never pay, and never change an address or payment method.",
        ORDER.takeIf { kind != Kind.RIDE },
        RIDE.takeIf { kind != Kind.ORDER },
        "The user takes over there: Agent stops that last tap.",
        PLACE.takeIf { kind != Kind.ORDER },
    ).joinToString("\n")

    /** Why the button [label] breaks the goal's price limit, or null. Only a button that shows its own price can be checked. */
    fun tooExpensive(label: String): String? {
        val price = PRICE.findAll(label).lastOrNull()?.value?.filter { it.isDigit() }?.toIntOrNull() ?: return null
        return if (limit != null && price > limit) "This costs $price, and the goal allows at most $limit. Choose something else, or ask the user." else null
    }

    companion object {
        /** Finds the kind with fixed patterns, or with [ask], a model, when they don't settle it. */
        fun of(goal: String, ask: ((rules: String, situation: String) -> String)? = null): Plan {
            val s = Normalizer.normalize(goal, Normalizer.Form.NFC).lowercase()
            val ride = RIDES.containsMatchIn(s)
            val kind = when {
                ride != ORDERS.containsMatchIn(s) -> if (ride) Kind.RIDE else Kind.ORDER
                else -> ask?.let { kind(it(DETECT, "Request: $goal")) } ?: Kind.ANY
            }
            return Plan(kind, limit(s))
        }

        private fun kind(answer: String): Kind? = runCatching {
            Kind.valueOf(JSONObject(answer.substring(answer.indexOf('{'), answer.lastIndexOf('}') + 1)).getString("kind").uppercase())
        }.getOrNull()

        /** "dưới 40k", "at most 40.000", "không quá 40 nghìn". A number without a sign of money can be minutes, so it doesn't count. */
        private fun limit(s: String): Int? {
            val m = LIMIT.find(s) ?: return null
            val number = m.groupValues[1].filter { it.isDigit() }.toIntOrNull() ?: return null
            return if (m.groupValues[2].isNotEmpty()) number * 1_000 else number.takeIf { it >= 1_000 }
        }

        private fun word(words: String) = Regex("(?<![\\p{L}\\p{N}])(?:$words)(?![\\p{L}\\p{N}])")
        private val RIDES = word("đặt xe|gọi xe|bắt xe|xe ôm|xe máy|chuyến xe|grabbike|grabcar|bike|ride|taxi|cab")
        private val ORDERS = word("đồ ăn|đồ uống|món|cà phê|cafe|coffee|trà|trà sữa|nước ép|cơm|phở|bún|bánh mì|pizza|food|drink|lunch|dinner|giao hàng")
        private val LIMIT = Regex("(?:dưới|không quá|tối đa|under|below|at most|no more than|less than|max)\\s*(\\d{1,3}(?:[.,]\\d{3})+|\\d+)\\s*(k(?![\\p{L}])|nghìn|ngàn)?")
        private val PRICE = Regex("\\d{1,3}(?:[.,]\\d{3})+")

        private const val DETECT = """Decide what a request to a phone assistant is about. Reply with one JSON object and nothing else: {"kind": <kind>}
Kinds:
- order: food, drinks or goods.
- ride: being driven somewhere.
- any: everything else, or both."""
        private const val ORDER = "For an order, open the right item, check it against the goal, and tap the button that adds it to the basket."
        private const val RIDE = "For a ride, set the destination, choose the kind of ride that matches the goal, and tap the button that books it. In your last sentence, name the destination, the kind of ride and the price."
        private const val PLACE = "When the goal names a place only the user knows, such as home, work or school, use what the user told you about themselves, or a place saved in the app under that name. Look at the saved places before you search. Without one, take a recent place only if it is the one that clearly fits, and say that you assumed it. If several fit or none does, ask which place they mean."
    }
}
