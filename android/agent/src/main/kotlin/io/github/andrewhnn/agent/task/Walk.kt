package io.github.andrewhnn.agent.task

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/**
 * Walks a small model through a task. Code knows what comes next and what is still missing. The model only says where it is
 * and which line fits one question, each time without memory of earlier screens. An order and a ride have the steps that any
 * app for them has. Every other goal goes one page at a time, towards what has to be true at the end, see [Wish]. Nothing here names an app. [ask] is the model: rules, situation and the shape of the answer in, JSON out.
 */
class Walk(private val plan: Plan, private val ask: Ask, private val say: (String) -> Unit, private val meaning: Meaning = Meaning(),
    /** The way that worked before, which comes before any question about where to go. */
    val trail: Trail = Trail(), private val settleMs: Long = SETTLE_MS) {
    sealed interface Move {
        data class Tap(val item: Screen.Item) : Move
        data class Type(val item: Screen.Item, val text: String) : Move
        data object Scroll : Move
        data object Up : Move
        data object Back : Move
        data object Wait : Move
        data class End(val message: String) : Move
    }

    /** Lines that did nothing on this screen, or were tapped twice in this task. Offering them again only leads to circles. */
    private val dead = mutableSetOf<String>()
    private val taps = mutableMapOf<String, Int>()
    private var scrolls = 0
    private var backs = 0
    private var ups = 0
    /** The last scroll moved nothing, so another one won't either. */
    private var atEnd = false
    private var note = ""

    /** The way to the goal wasn't found, so someone else could still find it. */
    var lost = false
        private set

    /** What was done, to repeat it on another screen. */
    val acts = mutableListOf<Act>()
    /** What there was to choose from. */
    var options: List<Option> = emptyList()
        private set

    /** The browser hid a page on the way. */
    private var hid = false

    suspend fun run(app: String, phone: Hands): String = steps(app, phone).let {
        // Not a question of where to look, and Gemini couldn't read it either.
        if (lost && hid) Guard.HIDDEN.also { lost = false } else it
    }

    private suspend fun steps(app: String, phone: Hands): String {
        var before = ""
        var last: Move? = null
        var same = 0
        var step = 0
        var turns = 0
        var misses = 0
        var next: Screen? = null
        // Scrolling through a long page is one step.
        while (step < (if (looking) 30 else MAX_STEPS) && turns++ < MAX_TURNS) {
            // A miss is tried again, and is no step.
            if (misses == 0 && (!looking || last != Move.Scroll && last != Move.Up)) step++
            // The screen that the last wait ended on needn't be read again.
            val screen = next?.takeIf { it.app == app } ?: phone.look(app, say) ?: return phone.unread()
            if (screen.app != app) {
                // A link can lead out of the app. On the hidden display nobody else can have opened something.
                val link = (last as? Move.Tap)?.item?.label
                if (!looking || !phone.hidden || link == null || away++ == 2) {
                    if (phone.hidden && link != null) trail.out()
                    return "Stopped, because another app came to the front."
                }
                taps[link] = 2
                if (depth > 0) depth--
                trail.back()
                last = Move.Back
                phone.key(KEY_BACK)
                delay(settleMs)
                continue
            }
            Guard.stop(screen)?.let { return it }
            // The user can undo it at once, as long as they know.
            (last as? Move.Tap)?.item?.takeIf { Guard.switched(it, screen) }?.let { return "I need you: my tap switched \"${Wish.name(it)}\" ${if (it.text.endsWith("(on)")) "off" else "on"}. I expected a page to open. Please check it." }
            if (screen.loading) return "The page didn't load."
            // For anything but a question, the browser's own buttons can be enough.
            if (screen.hides && plan.kind == Plan.Kind.LOOKUP) {
                if (phone.hides(app)) return Guard.HIDDEN
                next = null
                continue
            }
            hid = hid || screen.hides
            val now = screen.outline()
            if (now == before && (misses > 0 || last == Move.Wait)) {
                // Nothing was done here, so nothing could change.
            } else if (now == before) {
                (last as? Move.Tap)?.let { dead += it.item.label; trail.dead(it.item.label) }
                atEnd = last == Move.Scroll
                if (++same == 3) return stuck("nothing changes any more")
            } else { same = 0; atEnd = false; dead.clear() }
            before = now
            val t0 = System.currentTimeMillis()
            val undo = memory()
            val move = choose(screen)
            // Stop can have been tapped while the model was thinking.
            currentCoroutineContext().ensureActive()
            say("Step $step: ${name(move)}, chosen in ${System.currentTimeMillis() - t0} ms")
            // The line has moved or gone since, so nothing was tapped, and the next look decides again.
            val field = (move as? Move.Type)?.let { phone.find(it.item, app) { i, _ -> Guard.types(i, plan.kind) } }
            if (move is Move.Tap && !phone.touch(move.item, app) { i, s -> Guard.taps(i, s, plan.kind) } || move is Move.Type && field == null ||
                (move == Move.Scroll || move == Move.Up || move == Move.Back) && !phone.still(app)) {
                say("That line isn't there any more")
                undo()
                if (++misses == 3) return stuck("the page keeps changing")
                last = null
                next = null
                delay(CHECK_MS)
                continue
            }
            misses = 0
            when (move) {
                is Move.Tap -> acts += Act.Tap(move.item.label)
                is Move.Type -> acts += Act.Type(move.item.label, move.text)
                Move.Scroll -> acts += Act.Down
                Move.Up -> acts += Act.Up
                Move.Back -> acts += Act.Back
                Move.Wait, is Move.End -> {}
            }
            when (move) {
                is Move.Tap -> {}
                is Move.Type -> field?.let { if (!phone.type(it.x, it.y, move.text, Guard.enters(it, plan.kind))) phone.tap(it.x, it.y) }
                Move.Scroll -> phone.scroll(screen, 0.7, 0.3)
                Move.Up -> phone.scroll(screen, 0.3, 0.7)
                Move.Back -> phone.key(KEY_BACK)
                Move.Wait -> {}
                is Move.End -> return move.message
            }
            last = move
            // Selecting a ride often shows nothing that can be read.
            next = phone.settle(now, settleMs, same = switched, known = ::knows)
        }
        return stuck("this takes too many steps")
    }

    /** What to do on [screen]. Changes only what this walk remembers, so saved screens can be tried without an app. */
    fun choose(screen: Screen): Move {
        val move = close(screen) ?: again(screen) ?: when (plan.kind) {
            Plan.Kind.RIDE -> ride(screen)
            Plan.Kind.ORDER -> order(screen)
            Plan.Kind.LOOKUP -> search(screen) ?: lookup(screen)
            Plan.Kind.OTHER -> search(screen) ?: other(screen)
        }
        if (move == Move.Scroll && atEnd && !(plan.kind == Plan.Kind.RIDE && list.isNotEmpty())) return lost(screen)
        // Each question leaves these out already. This is the one place that every tap goes through.
        val barred = when (move) {
            is Move.Tap -> move.item.takeIf { !Guard.taps(it, screen, plan.kind) || (plan.kind == Plan.Kind.RIDE && Meaning.Does.PICKUP !in means(it) || plan.kind == Plan.Kind.ORDER && Plan.price(it.label) == null) && !Guard.place(it.label) && meaning.commits(it.label) }
            is Move.Type -> move.item.takeIf { !Guard.types(it, plan.kind) }
            else -> null
        }
        if (barred != null) {
            dead += barred.label
            say("Left alone: ${barred.line()}")
            // Nothing was typed after all.
            if (move is Move.Type) typed = false
            trail.back()
            return lost(screen)
        }
        if (move is Move.Type && plan.kind != Plan.Kind.RIDE) entered = move.text to lines(screen)
        tapped = (move as? Move.Tap)?.item?.label.orEmpty()
        if (move is Move.Tap) taps.merge(move.item.label, 1, Int::plus)
        return move
    }

    /** Puts back what [choose] remembers as done, for when its tap didn't happen. */
    private fun memory(): () -> Unit {
        val counts = taps.toMap()
        val left = wanted.toList()
        val ride = listOf(inside, saved, recent, typed, switched, started, entering)
        val (guesses, opened) = guessed to opening
        val before = closed
        val goal = placed
        val path = given.toList()
        val (seen, misses) = asked.toSet() to missed
        val open = searching
        val asks = queries.toList()
        val beside = results
        val (links, deep) = tried.toSet() to depth
        val (offers, all) = list.toMap() to listed
        val (offer, shown) = chosen to options
        val (item, tries) = found to reads
        val (place, far, said) = Triple(from, farAway, note)
        val scrolled = scrolls
        val texts = Triple(entered, retype, retried)
        val (seenRows, waited) = compared.toSet() to pauses
        val way = trail.memory()
        return {
            way()
            entered = texts.first; retype = texts.second; retried = texts.third
            compared.clear(); compared += seenRows; pauses = waited
            list.clear(); list += offers; listed = all
            chosen = offer; options = shown
            found = item; reads = tries
            from = place; farAway = far; note = said
            scrolls = scrolled
            taps.clear(); taps += counts
            wanted.clear(); wanted += left
            inside = ride[0]; saved = ride[1]; recent = ride[2]; typed = ride[3]; switched = ride[4]; started = ride[5]; entering = ride[6]; placed = goal
            guessed = guesses; opening = opened; closed = before
            given.clear(); given += path
            asked.clear(); asked += seen; missed = misses; searching = open; queries.clear(); queries += asks; results = beside
            tried.clear(); tried += links; depth = deep
        }
    }

    /** What was typed last, and the other lines that stood there then. */
    private var entered: Pair<String, List<String>>? = null
    /** What to type once the page behind a field that only looks like one has opened. */
    private var retype: String? = null
    private var retried = false
    private var pauses = 0
    private fun lines(s: Screen) = s.items.filter { !it.field }.map { it.label }

    /**
     * Some fields only open the page with the real one. They take the text, but nothing else on the page changes. Then the field is
     * tapped, and the text goes into the field that comes. Once is enough: a search can also find nothing.
     */
    private fun again(s: Screen): Move? {
        val (text, before) = entered ?: return null
        val now = lines(s)
        // Adverts change by themselves.
        val same = before.isNotEmpty() && now.count { it in before } * 5 >= maxOf(now.size, before.size) * 4
        if (retype == null) {
            val field = if (retried || !same) null else s.items.firstOrNull { it.field && text in it.label && Guard.taps(it, s, plan.kind) }
            if (field == null) { entered = null; return null }
            retried = true
            retype = text
            return Move.Tap(field)
        }
        val field = if (same) null else s.items.filter { it.field && Guard.types(it, plan.kind) }.let { all -> all.firstOrNull(Guard::searches) ?: all.firstOrNull() }
        if (field == null && pauses++ < 2) return Move.Wait
        retype = null
        entered = null
        return field?.let { Move.Type(it, text) }
    }

    private var tapped = ""
    /** The next tap on [s] is clear without the model, so nobody needs to wait for the rest of the page. The line tapped last can still stand there. */
    fun knows(s: Screen): Boolean = plan.kind == Plan.Kind.RIDE && Guard.stop(s) == null && clear(s)?.let { it.label != tapped } == true

    /** Adverts that name their way out need no model. A sheet without one closes with Back. */
    private fun close(s: Screen): Move? =
        s.items.firstOrNull { Guard.closes(it.label) && fresh(it) && !Guard.rings(s) }?.let { Move.Tap(it) }
            ?: Move.Back.takeIf { s.items.size <= 6 && s.items.any { it.icon && "bottom sheet" in it.label } }

    fun name(move: Move) = when (move) {
        is Move.Tap -> "tap \"${move.item.label}\""
        is Move.Type -> "type \"${move.text}\""
        is Move.End -> "end"
        else -> move.toString()
    }

    // A ride

    private val vehicle = if (want("vehicle").contains("car")) "car" else "motorbike"
    private val tier = plan.tier
    private var saved = false
    private var recent = false
    private var guessed = 0
    /** Why the place saved under the user's own word wasn't taken. */
    private var farAway = ""
    private var typed = false
    private var from = "request"

    /** The line for the next step of a ride that code can tell by its words. On a list of rides there is none: all of it has to be there first. */
    private fun clear(s: Screen): Screen.Item? {
        if (offers(s).isNotEmpty() || s.items.any { Guard.last(it, s) }) return null
        if (s.items.none { it.field }) s.items.firstOrNull { WHERE.containsMatchIn(it.label) && fresh(it) }?.let { return it }
        if (s.items.none { it.field }) s.items.firstOrNull { Meaning.Does.WHERE in means(it) && fresh(it) && Guard.taps(it, s, plan.kind) }?.let { return it }
        s.items.firstOrNull { PICKUP.containsMatchIn(it.label) && fresh(it) && !Guard.never(it, s) }?.let { return it }
        s.items.firstOrNull { Meaning.Does.PICKUP in means(it) && fresh(it) && Guard.taps(it, s, plan.kind) }?.let { return it }
        named(s)?.let { return it }
        // Once is enough: further on the same word can be a filter.
        return if (inside) null else s.items.firstOrNull { !it.field && plain(it.label) in SERVICES.getValue(vehicle) && fresh(it) }
    }
    private var inside = false
    /** What a line of a ride does, by the wordings that are known, or by its meaning in English. */
    private fun means(i: Screen.Item): Set<Meaning.Does> = if (i.field) emptySet() else setOfNotNull(
        Meaning.Does.WHERE.takeIf { WHERE.containsMatchIn(i.label) || meaning.has(i.label, it) }, Meaning.Does.PICKUP.takeIf { PICKUP.containsMatchIn(i.label) || meaning.has(i.label, it) })
    /** The pickup point is confirmed. */
    private var started = false
    /** The page to enter the destination is open. */
    private var entering = false
    /** The place that was tapped as the destination, in the app's words. */
    private var placed = ""
    /** Taps [place] as the destination. Nothing else on the way counts as one. */
    private fun go(place: Screen.Item): Move { placed = first(place); return Move.Tap(place) }
    private var waits = 0
    private var hintless = 0
    private var stale = 0
    /** The destination by its own name. */
    private fun named(s: Screen) = plain(want("destination")).takeIf { it.isNotEmpty() }?.let { to -> s.items.firstOrNull { !it.field && plain(it.label.substringBefore(',')) == to && fresh(it) } }

    private fun ride(s: Screen): Move {
        plan.at = 1
        // The app is still where someone left it, on the way to a place that nobody asked for now.
        if (!inside && !entering && placed.isEmpty() && (offers(s).count { kind(it) != null } >= 2 || s.items.any { Meaning.Does.PICKUP in means(it) }) && stale++ < 4) return Move.Back
        // An advert can have a button that books too, but no list of rides with prices.
        if (s.items.any { Guard.last(it, s) } && offers(s).isNotEmpty()) return rides(s)
        // The button to book can come later than the list.
        if (offers(s).count { kind(it) != null } >= 2) return Move.Wait
        val clear = clear(s)
        if (clear != null && clear != named(s)) { inside = true; if (Meaning.Does.PICKUP in means(clear)) started = true; if (Meaning.Does.WHERE in means(clear)) entering = true; return Move.Tap(clear) }
        // Only the list of rides comes after the pickup point. While it loads, the page can look like any other.
        if (started) return if (waits++ < 10) Move.Wait else stuckAt("the page after the pickup point")
        // A ride only goes forward, so earlier pages are no answer any more: suggested places can look like the start of the app.
        val searching = entering && s.items.any { it.field && (TO.containsMatchIn(it.label) || places(s).isNotEmpty() || typed && plain(it.label) == plain(want("destination"))) }
        // Its hint can come a moment after the page, and Gemma takes longer than that.
        if (clear == null && entering && !searching && placed.isEmpty() && hintless++ < 2) return Move.Wait.also { say("No field for the destination yet, only: ${s.items.filter { it.field }.map { it.label.take(40) }}") }
        // From the field on, only places and the pickup point count, and those are another ride's.
        if (clear == null && !searching && !entering && placed.isEmpty()) followed(s, listOf("home", "start"))?.let { return it }
        val page = if (clear != null || searching) "places" else page(s, if (entering || placed.isNotEmpty()) RIDE_PAGES.lines().filterNot { it.startsWith("- home") || it.startsWith("- start") }.joinToString("\n") else RIDE_PAGES)
        // This page still loads.
        if (placed.isNotEmpty() && page == "other") return if (waits++ < 10) Move.Wait else stuckAt("the page after the destination")
        return when (page) {
            "popup" -> tap(s, CLOSE) ?: Move.Back
            // A ride for later isn't what was asked.
            "home" -> (pick(s.items.filterNot { LATER.containsMatchIn(it.label) }, "Which line opens the service for $vehicle rides?", s))?.let { step(it, page) }
            "start" -> pick(s, "Which line is where the user enters the place to go to?")?.let { step(it, page) }
            "places" -> place(s)
            "pickup" -> { plan.at = 2; pick(s, "Which line keeps the pickup point shown here and goes on?")?.let { step(it, page) } }
            else -> null
        } ?: lost(s)
    }

    /** Opens [line], which the way into a ride or an order goes through: [role] is the page it was on. */
    private fun step(line: Screen.Item, role: String): Move {
        // The pickup point can be an address, and it is wherever the user is now.
        if (role != "pickup") trail.took(line.label, role)
        when (role) { "start" -> entering = true; "pickup" -> { plan.at = 2; started = true } }
        return Move.Tap(line)
    }

    /** The next step of the way that worked before, when it belongs to a page of [roles]. Null when the model has to look. */
    private fun followed(s: Screen, roles: List<String>): Move? {
        val lines = s.items.filter { !it.field && fresh(it) && Guard.taps(it, s, plan.kind) && !LATER.containsMatchIn(it.label) }
        // After waiting in vain, the step after the missing one counts too.
        val (line, role) = trail.next(lines) ?: trail.ahead(0, atEnd)?.let { return it } ?: trail.next(lines) ?: return null
        if (role !in roles) return null
        say("The same way as before")
        return step(line, role)
    }

    private fun place(s: Screen): Move? {
        val to = want("destination").ifEmpty { return Move.End("I need you: Where do you want to go?") }
        // The user chose it from the list of an earlier run.
        if (picked != null) s.items.firstOrNull { !it.field && fresh(it) && head(it) == plain(picked.name) && address(it) == picked.shop }?.let { return go(it) }
        // Branches of a chain all have exactly this name, so the first one is no answer.
        val branches = s.items.filter { !it.field && fresh(it) && plain(it.label.substringBefore(',')) == plain(to) }.mapNotNull { km(it.text) }
        val apart = plain(to) !in PERSONAL && branches.isNotEmpty() && branches.max() - branches.min() > ONE_PLACE_KM
        named(s)?.takeIf { !apart }?.let {
            if (plain(to) !in PERSONAL) far(listOf(it))?.let { ask -> return ask }
            // A saved place in another city is probably an old one. Then a recent place can still fit.
            val far = Regex("(\\d+)(?:[.,]\\d+)? ?km").find(it.label)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { km -> km > FAR_KM && plain(to) in PERSONAL }
            if (far == null) { from = if (saved) "saved" else "request"; return go(it) }
            farAway = "your saved \"$to\" is $far km away"
            saved = true
        }
        if (plain(to) !in PERSONAL) {
            // With two fields, the other one is where the ride starts.
            val fields = s.items.filter { it.field && fresh(it) && Guard.types(it, plan.kind) }
            val field = fields.firstOrNull { TO.containsMatchIn(it.label) } ?: fields.lastOrNull { it.label.isBlank() } ?: fields.lastOrNull()
            if (!typed && field != null) { typed = true; waits = 0; suggested = places(s); return Move.Type(field, to) }
            // What is shown before a search is the app's own idea of where to go.
            if (!typed) return if (waits++ < 3) Move.Wait else null
            // The app's own suggestions stand there until the results come.
            if (suggested.isNotEmpty() && places(s) == suggested && waits++ < 5) return Move.Wait
            // The address counts too, and [Screen.Item.label] can end before the district.
            val fits = s.items.filter { !it.field && fresh(it) && named(it.text, to) }
            if (fits.isEmpty()) return if (waits++ < 3) Move.Wait else Move.End("I need you: I can't find \"$to\" in this app. What is the place called there, or what is its address?")
            far(fits)?.let { return it }
            return closest(s, fits, to)
        }
        // Only the user knows which place this is, so a search would find someone else's school.
        if (!saved) { saved = true; tap(s, "Which line opens the user's saved places?")?.let { return it } }
        if (!recent) { recent = true; tap(s, "Which line opens the places the user went to recently?")?.let { return it } }
        // One guess only. The page may still be there because the app is slow.
        if (guessed > 0 && guessed++ == 1) return Move.Wait
        val near = s.items.filter { !it.field && !HERE.containsMatchIn(it.label) && fresh(it) && (km(it.label) ?: 1.0) in NEAR_KM..FAR_KM.toDouble() }
        // The word for a school is in its name. Any other place, or one of two schools, only the user knows.
        val guess = (if (guessed == 0 && plain(to) in SCHOOL) near.filter { A_SCHOOL.containsMatchIn(it.label) }.distinctBy { it.label }.singleOrNull() else null) ?: return Move.End("I need you: Which place is \"$to\"? ${near.filter { A_SCHOOL.containsMatchIn(it.label) }.map { it.label.substringBefore(',').substringBefore(" - ").trim() }.distinct().take(3).let { if (it.size < 2) "" else "I see ${it.joinToString(" and ") { n -> "\"$n\"" }}. " }}Write its name or address.${if (farAway.isEmpty()) "" else " I ask because $farAway."}")
        guessed = 1
        from = "recent"
        note = "took a recent place for \"$to\"" + if (farAway.isEmpty()) "" else ", because $farAway"
        return go(guess)
    }

    /** The places that the app suggested before the search. */
    private var suggested = emptySet<String>()
    private fun places(s: Screen) = s.items.filter { !it.field && km(it.text) != null }.map { it.text }.toSet()

    /** The one of [fits] with the most words of [to], first in all it says and then in its name. The user chooses between branches that are apart. */
    private fun closest(s: Screen, fits: List<Screen.Item>, to: String): Move {
        val asked = Wish.words(to).distinct()
        fun has(text: String) = found(text, to)
        val near = fits.filter { (km(it.text) ?: 0.0) <= TOO_FAR_KM }
        val most = near.maxOf { has(it.text) }
        val best = near.filter { has(it.text) == most }.let { all -> val named = all.maxOf { has(first(it)) }; all.filter { has(first(it)) == named } }
        say("Places: ${fits.joinToString("; ") { "${first(it)} (${has(it.text)} of ${asked.size}, ${km(it.text)} km)" }}")
        // The kind of place can be missing or in another language. A word of its name can't: then it is another place.
        val there = Wish.words(best.joinToString(" ") { it.text + " " + meaning.read(first(it)) }).let { words -> (words + words.zipWithNext { a, b -> a + b }).toSet() }
        if (most < asked.size && asked.any { it !in there && it !in KINDS && asked.zipWithNext().none { (a, b) -> (a == it || b == it) && a + b in there } }) {
            offer(best)
            return Move.End("I need you: I can't find \"$to\" itself. Is it one of these?")
        }
        if (most < asked.size) note = "check that this is \"$to\""
        best.singleOrNull()?.let { return go(it) }
        val away = best.mapNotNull { km(it.text) }
        // All of them are called that, and they aren't doors of one building.
        if (most == asked.size && away.isNotEmpty() && away.max() - away.min() > ONE_PLACE_KM) {
            val left = offer(best)
            return Move.End("I need you: Which \"$to\" do you mean?${if (left > 0) " These are the nearest of ${options.size + left}. For another one, add its street." else ""}")
        }
        val line = pick(best.map { it.copy(label = it.text) }, "Which line is the place \"$to\"? Take the one whose name and address match best.", s)
        return best.firstOrNull { it.id == line?.id }?.let(::go) ?: Move.End("I need you: Which one is \"$to\"? There is ${best.take(4).joinToString("; ") { first(it) }}.")
    }

    /** Lets the user choose between the nearest of [places]. Returns how many others there are. */
    private fun offer(places: List<Screen.Item>): Int {
        val all = places.distinctBy { head(it) to address(it) }.sortedBy { km(it.text) ?: Double.MAX_VALUE }
        options = all.take(CHOICES).map { Option(first(it), listOfNotNull(km(it.text)?.let { d -> "$d km" }, address(it).ifEmpty { null }).joinToString(", "), pick = Pick(first(it), address(it), null).toString()) }
        return all.size - options.size
    }

    /** What stands under the name of a place, without how far it is. */
    private fun address(i: Screen.Item) = i.text.substringAfter(first(i)).replace(AWAY, "").trim { !it.isLetterOrDigit() }.replace('"', '\'').take(80).trim()

    /** A place with the right name can be in another part of the country. */
    private fun far(places: List<Screen.Item>) = places.minOfOrNull { km(it.label) ?: 0.0 }?.takeIf { it > TOO_FAR_KM }?.let { Move.End("I need you: The nearest \"${want("destination")}\" is ${it.toInt()} km away. Is that where you want to go?") }

    private fun km(label: String) = Regex("(\\d+(?:[.,]\\d+)?) ?(k?m)(?![\\p{L}])", RegexOption.IGNORE_CASE).find(label)?.let { m ->
        m.groupValues[1].replace(',', '.').toDoubleOrNull()?.let { if (m.groupValues[2].equals("m", ignoreCase = true)) it / 1_000 else it }
    }

    /** One way to ride. [inside] is the ride it is a choice of: apps hide such choices until that ride is opened. */
    private data class Offer(val name: String, val price: Int?, val minutes: Int?, val inside: String? = null) {
        override fun toString() = listOfNotNull(name, price?.let { "%,d₫".format(java.util.Locale.ROOT, it) }, minutes?.let { "$it min" }, inside?.let { "a choice inside $it" }).joinToString(", ")
    }

    private val list = linkedMapOf<String, Offer>()
    private var listed = false
    /** What the screen showed before a ride was opened. What is new after that was hidden. */
    private var closed: Set<String>? = null
    private var opening = 0
    private var chosen: Offer? = null
    private var switched = false

    /** The list of rides, with the button that books one: reads all of it first when rides have to be compared, then chooses from one clean list. */
    private fun rides(s: Screen): Move {
        if (placed.isEmpty()) return Move.End("I need you: I can't tell where this ride goes. Please check the destination in the app.")
        plan.at = if (chosen == null) 3 else 5
        val goal = chosen ?: run {
            if (!listed) {
                val rows = offers(s)
                val fit = rows.filter { kind(it) == vehicle }.ifEmpty { pickAll(rows.filter { kind(it) == null }, "Which lines are $vehicle rides?") }
                fit.forEach { list.putIfAbsent(head(it), Offer(first(it), Plan.price(it.label), minutes(it.label))) }
                // The usual ride needs no comparing. Otherwise the list goes on when it ends in a ride that counts, or none was found yet.
                if (!(tier in listOf("", "normal") && list.values.count { STANDARD.containsMatchIn(it.name) } == 1) && (fit.isEmpty() || rows.last() == fit.last()) && scrolls++ < 3 && !atEnd) return Move.Scroll
                listed = true
            }
            closed?.let { before ->
                val parent = usual() ?: return@let
                s.items.filter { !it.field && !Guard.last(it, s) && Plan.price(it.label) == null && line(it) !in before && it.label.any(Char::isLetter) && kind(it) != other(vehicle) }
                    .forEach { list.putIfAbsent(head(it), Offer(first(it), null, null, parent.name)) }
            }
            say("Rides: ${list.values}")
            choice() ?: run {
                val parent = usual()?.let { row(s, it.name) ?: if (opening < 2 && ups++ < 4) return Move.Up else null }
                // The first tap may only select the ride, and the second one opens it.
                if (parent != null && opening++ < 2) { closed = closed ?: s.items.map(::line).toSet(); return Move.Tap(parent) }
                return Move.End("I need you: " + if (list.isEmpty()) "I can't find a $vehicle ride here. Which one do you want?" else "Which ride do you want? There is ${list.values.joinToString("; ")}.")
            }
        }.also { chosen = it }
        options = list.values.map { Option(it.name, listOfNotNull(it.price?.let { p -> "%,d₫".format(java.util.Locale.ROOT, p) }, it.minutes?.let { m -> "$m min" }).joinToString(", "), it == goal) }
        val row = row(s, goal.inside ?: goal.name) ?: return if (ups++ < 4) Move.Up else stuckAt("the list of rides")
        if (!switched) {
            switched = true
            val target = if (goal.inside == null) row else s.items.firstOrNull { head(it) == plain(goal.name) } ?: return stuckAt("the choices of ${goal.inside}")
            // Tapping a ride that is selected already can open its details.
            if (!target.on) return Move.Tap(target)
        }
        // Some apps show which ride is selected. Then it has to be this one, or the last tap would book another.
        if (goal.inside == null && !row.on && s.items.any { it.on && it != row && Plan.price(it.label) != null }) return if (fresh(row)) Move.Tap(row) else stuckAt("the list of rides")
        return hand(s, JSONObject().put("destination", placed).put("place_from", from)
            .put("choice", listOfNotNull(goal.inside, goal.name).joinToString(" "))
            .put("price", Plan.price(row.label)).put("minutes", minutes(row.label) ?: 0))
    }

    /** The ride for the tier in the form. The usual words are matched in code, and Gemma reads the clean list for any others. */
    private fun choice(): Offer? = when (tier) {
        "", "normal" -> usual()
        "cheapest" -> list.values.filter { it.price != null }.minByOrNull { it.price!! }
        else -> list.values.firstOrNull { tier == "premium" && BETTER.containsMatchIn(it.name) } ?: if (tier == "premium") null // It can still be hidden in the usual ride. If not, the user chooses: a model would take a cheaper one.
            else ask("""Choose a ride from a list.
- The right ride is the kind that the user wants.
- 0 is for a kind that the list lacks, or that several rides could be.
Shape: {"id": <the number of the ride, or 0>}""",
            "The user wants: $tier\n\n${list.values.mapIndexed { i, o -> "[${i + 1}] $o" }.joinToString("\n")}", Shape.all("id" to Shape.numbers(0..list.size))).let { answer ->
                say("Asked: which ride. Answer: ${answer.take(120)}")
                Plan.json(answer)?.optString("id")?.toIntOrNull()?.let { list.values.toList().getOrNull(it - 1) }
            }
    }

    private fun usual(): Offer? = list.values.filter { it.inside == null }.let { all ->
        all.singleOrNull() ?: all.filter { STANDARD.containsMatchIn(it.name) }.singleOrNull() ?: all.filter { !BETTER.containsMatchIn(it.name) && !SAVER.containsMatchIn(it.name) }.singleOrNull()
    }
    private fun row(s: Screen, name: String) = s.items.firstOrNull { head(it) == plain(name) && Plan.price(it.label) != null }
    private fun line(i: Screen.Item) = i.label.replace(Regex("\\d+"), "#")

    private fun other(vehicle: String) = if (vehicle == "car") "motorbike" else "car"
    private fun offers(s: Screen) = s.items.filter { !it.field && !Guard.last(it, s) && Plan.price(it.label) != null }
    /** The vehicle named in a line, or null. The model leaves some of these out of a list. */
    private fun kind(i: Screen.Item) = if (BIKE.containsMatchIn(i.label)) "motorbike" else if (CAR.containsMatchIn(i.label)) "car" else null

    // An order

    /** Only what the user said, now or in About you: a small model fills in options by itself. */
    private val wanted = list("options").filter { said -> (plan.told + plan.goal).any { plain(it).contains(plain(said)) } }.toMutableList()
    private var found: Screen.Item? = null
    private var reads = 0
    private var opened = 0
    /** Results that were compared with the item already. */
    private val compared = mutableSetOf<String>()

    private fun order(s: Screen): Move {
        plan.at = if (typed) 2 else 1
        val item = want("item").ifEmpty { return Move.End("I need you: What do you want to order?") }
        if (s.items.any { Guard.last(it, s) }) return ordering(s)
        if (typed) {
            val most = plan.maxPrice()
            val rows = s.items.filter { i -> !i.field && !shop(i) && !OFFER.containsMatchIn(i.text) && Plan.price(i.label).let { it != null && (most == null || it <= most) } }
            // The first dish with the name isn't always the one the user has in mind, so the best few are theirs to pick from.
            if (picked == null && found == null) best(s, rows, item)?.let { return it }
            // Its shop can stand further down.
            if (found == null && picked != null && picked.shop.isNotEmpty() && s.items.any(::shop) && rows.none { shopOf(it, s) == picked.shop }) {
                if (scrolls++ < 3) return Move.Scroll
                return Move.End("I need you: I can't find \"${picked.name}\" from ${picked.shop} any more. What else would you like?")
            }
            // The same search finds the picked dish again. The shop's own page can have it in another language, but at the same price.
            val fit = rows.filter { picked?.price == null || Plan.price(it.label) == picked.price }.ifEmpty { rows }
            (picked?.let { p -> fit.filter { shopOf(it, s) == p.shop }.ifEmpty { fit }.let { named(it, p.name) } } ?: named(fit, item))?.let { found = it; return Move.Tap(it) }
            // On the shop's own page the picked dish has its name in the other language. The price is the same, and a translation has the same words.
            if (picked?.price != null) fit.filter { Plan.price(it.label) == picked.price && meaning.same(first(it), picked.name) && fresh(it) }.distinctBy(::head).singleOrNull()?.let { found = it; return Move.Tap(it) }
            // A suggestion or a shop with the item's name leads to the results. The title above them has the name too, but opens nothing.
            val marked = s.items.any { it.target && !it.field }
            s.items.firstOrNull { !it.field && (it.target || !marked) && (Plan.price(it.label) == null || shop(it)) && plain(it.label).contains(plain(item)) && fresh(it) && !Guard.never(it, s) }?.let { return Move.Tap(it) }
            // The dish's own page is open. Its button can come later or stand further down, so there is nothing to ask.
            if (s.items.any { !it.field && found != null && head(it) == found?.let(::head) } && opened < 4) return if (opened++ == 0) Move.Wait else Move.Scroll
            // The app may call it something else, in another language for example. The best results come first, so each part is asked about before going on.
            val other = pick(fit.filter { compared.add(it.label) }, "Which line is the same thing as \"$item\", perhaps in another language?", s) ?: return if (scrolls++ < 3) Move.Scroll else Move.End("I need you: I can't find \"$item\"${most?.let { " for at most $it" }.orEmpty()}. What else would you like?")
            found = other
            note = "check that this is \"$item\""
            return Move.Tap(other)
        }
        s.items.filter { it.field && !Guard.usersOwn(it) }.let { all -> all.firstOrNull(Guard::searches) ?: all.firstOrNull() }?.let { typed = true; return Move.Type(it, listOf(item, want("shop")).filter { w -> w.isNotEmpty() }.joinToString(" ")) }
        followed(s, listOf("home", "food"))?.let { return it }
        return when (page(s, ORDER_PAGES)) {
            "popup" -> tap(s, CLOSE) ?: Move.Back
            "home" -> pick(s, "Which line opens ordering food and drinks?")?.let { step(it, "home") }
            "food" -> s.items.firstOrNull { (SEARCH.containsMatchIn(it.label) || meaning.has(it.label, Meaning.Does.SEARCH)) && fresh(it) }.let { it ?: pick(s, "Which line starts a search for food?") }?.let { step(it, "food") }
            else -> null
        } ?: lost(s)
    }

    /** What the user picked from the list of an earlier run. */
    private val picked = Pick.of(plan.goal)

    /** Asks the user which of the results it is, or null when there is only one. What has the name comes before what is only called alike. */
    private fun best(s: Screen, rows: List<Screen.Item>, item: String): Move? {
        val all = rows.filter { !AGAIN.containsMatchIn(it.label) && fresh(it) && first(it).any(Char::isLetter) }
        // The second look, for other shops.
        if (offered.isNotEmpty()) {
            val more = all.filter { shopOf(it, s).isNotEmpty() && (Wish.has(it.label, item) || meaning.alike(first(it), item)) }
            say("Next page: shops ${s.items.filter(::shop).map(::first)}, dishes ${all.map { first(it).take(40) }}, ${more.size} fit")
            offer(more, s)
            return if (offered.distinctBy { it.first }.size == 1 && looks++ < 2) Move.Scroll else whichOne(item)
        }
        // Called exactly that, and only once.
        if (all.count { head(it) == plain(item) } == 1) return null
        val (same, others) = all.partition { Wish.has(it.label, item) }
        // A translation finds the same dish in the other language, so there is less to ask.
        val translated = if (same.size >= CHOICES) emptyList() else others.filter { meaning.alike(first(it), item) }
        if (translated.isNotEmpty()) say("By translation: ${translated.map(::first)}")
        val alike = translated + if (same.size + translated.size >= CHOICES) emptyList() else pickAll((others - translated).filter { compared.add(it.label) }, "Which lines are a kind of \"$item\", perhaps in another language?")
        val few = (same + alike).distinctBy { head(it) to shopOf(it, s) }
        // Asked already, so the search below doesn't have to ask again.
        if (few.size == 1 && alike.isNotEmpty()) { found = few[0]; note = "check that this is \"$item\""; return Move.Tap(few[0]) }
        if (few.size < 2) return null
        offer(few, s)
        // Results stand by shop, so one shop can fill the page. Unless the user named it, the next page has others.
        if (want("shop").isEmpty() && few.map { shopOf(it, s) }.distinct().singleOrNull()?.isNotEmpty() == true) return Move.Scroll
        return whichOne(item)
    }

    /** The dishes that fit so far, each with its shop. */
    private var looks = 0
    private val offered = mutableListOf<Pair<String, Option>>()

    private fun offer(dishes: List<Screen.Item>, s: Screen) {
        for (i in dishes) {
            val price = Plan.price(i.label)
            val shop = shopOf(i, s)
            val option = Option(first(i), listOfNotNull(price?.let { "%,d₫".format(java.util.Locale.ROOT, it) }, shop.takeIf { it.isNotEmpty() }).joinToString(", "), pick = Pick(first(i), shop, price).toString())
            if (offered.none { it.first == shop && plain(it.second.name) == plain(option.name) }) offered += shop to option
        }
    }

    /** The first dish of every shop comes before the second of any. */
    private fun whichOne(item: String): Move {
        options = offered.groupBy({ it.first }, { it.second }).values.flatMap { it.withIndex() }.sortedBy { it.index }.map { it.value }.take(CHOICES)
        return Move.End("I need you: Which \"$item\" would you like?")
    }

    /** Whether [i] is a shop in a list of results: it says how far or how long, and has a rating or no price of its own. What it says of delivery isn't the price of a dish. */
    private fun shop(i: Screen.Item) = !i.field && (km(i.text) != null || minutes(i.text) != null) && (Plan.price(i.label) == null || RATING.containsMatchIn(i.text))
    /** The name of the shop that [dish] stands under, or empty. */
    private fun shopOf(dish: Screen.Item, s: Screen) = s.items.takeWhile { it != dish }.lastOrNull(::shop)?.let { first(it).removePrefix("Ad ") }.orEmpty()

    /** The row with the item's own name, or else the shortest name that holds it: "đặc biệt" and sets make names longer. */
    private fun named(rows: List<Screen.Item>, item: String) = rows.filter { plain(it.label).contains(plain(item)) && !AGAIN.containsMatchIn(it.label) && Plan.price(it.label) != null && fresh(it) }
        .minByOrNull { if (head(it) == plain(item)) 0 else head(it).length }

    /** The page of one item, with the button that adds it to the basket. */
    private fun ordering(s: Screen): Move {
        plan.at = 3
        val name = found?.let(::head) ?: plain(want("item"))
        if (s.items.none { plain(it.label).contains(name) || plain(it.label).contains(plain(want("item"))) }) return Move.End("I need you: This isn't the page of \"${want("item")}\". Please check it.")
        while (wanted.isNotEmpty()) {
            val option = wanted.first()
            s.items.firstOrNull { !it.field && !Guard.last(it, s) && plain(it.label).contains(plain(option)) && plain(want("item")) !in plain(it.label) }?.let { wanted.removeAt(0); if (!it.on) return Move.Tap(it) else null } ?: Unit
            if (wanted.firstOrNull() != option) continue
            // The page can be longer than the screen.
            if (reads++ < 4 && !atEnd) return Move.Scroll
            wanted.removeAt(0)
            // A habit from About you, such as less sugar, doesn't fit every item.
            if (!plain(plan.goal).contains(plain(option))) continue
            pick(s.items.filter { !it.field && !it.on && !Guard.last(it, s) }, "Which line selects \"$option\"?", s)?.let { return Move.Tap(it) }
            note += (if (note.isEmpty()) "" else ", ") + "check \"$option\""
        }
        plan.filled.optString("quantity").toIntOrNull()?.takeIf { it > 1 }?.let { note += (if (note.isEmpty()) "" else ", ") + "set the quantity to $it" }
        val button = button(s)
        return hand(s, JSONObject().put("choice", found?.let(::first) ?: want("item")).put("shop", want("shop"))
            .put("price", Plan.price(button.label) ?: found?.let { Plan.price(it.label) } ?: 0)
            .put("minutes", found?.let { minutes(it.label) } ?: 0))
    }

    // Anything else

    private val looking = plan.kind == Plan.Kind.LOOKUP
    private val wish = plan.wish
    /** Details that were tried once. What the page still doesn't show at the end is for the user to check. */
    private val given = mutableListOf<String>()

    /**
     * Any other goal, one page at a time: whether it is reached already, from the first page on, or else the next tap towards it. The
     * last tap stays the user's, once the page shows the details or has nothing to set them with.
     */
    private fun other(s: Screen): Move {
        // Only the page itself proves that nothing is left to do. A model calls too much done.
        if (wish.on != null) wish.switch(s)?.let { return end(it, s) }
        wish.choice(s)?.let { return end(it, s) }
        wish.shown(s)?.let { plan.at = plan.steps.size; return Move.End("Done: ${it.label}") }
        if (tried.isNotEmpty() && wish.on == null && opens(plan.goal) && (wish.wanted.isEmpty() || OPENS.matches(wish.wanted)) && s.items.any { !it.target && Wish.same(it.label, wish.thing) }) return Move.End("Done: ${wish.thing} is open.")
        val gone = left(s)
        val lines = s.items.filter { it.label !in gone && (Guard.taps(it, s, plan.kind) && (!it.field || Guard.types(it, plan.kind)) || Guard.last(it, s, plan.kind) && (!Guard.bare(it, s) || whose(it, s) != null)) }
        val sure = if (tried.size == FAR) null else direct(lines, s)
        // The last button is only for the model to find: it can belong to something else.
        val way = lines.filter { !Guard.last(it, s, plan.kind) }
        val known = if (sure != null || tried.size == FAR) null else trail.next(way) ?: ahead()?.let { return it } ?: trail.next(way)
        val line = sure ?: known?.first ?: if (tried.size == FAR) null else leads(lines, wish.what) ?: searchable(s)
        if (line == null) return if (atEnd || tried.size == FAR || scrolls++ == 3) leave() else Move.Scroll
        if (!Guard.last(line, s, plan.kind) && !wish.another(line)) return onward(line, s)
        plan.at = plan.steps.size - 1
        for (detail in wish.missing(s).filter { it !in given }) {
            given += detail
            leads(s.items.filter { it.label !in tried && it.label != line.label && Guard.taps(it, s, plan.kind) && (!it.field || Guard.types(it, plan.kind)) }, detail)?.let { return use(it, detail) }
        }
        return end(line, s)
    }

    /** [line] is the last tap, or a switch that is as it should be already. */
    private fun end(line: Screen.Item, s: Screen): Move {
        plan.at = plan.steps.size
        val check = wish.missing(s, written = !line.sets).let { if (it.isEmpty()) "" else " (check: ${it.joinToString(", ")})" }
        if (line.sets && wish.on == Wish.on(line)) {
            val now = "${Wish.name(line)} is ${if (Wish.on(line)) "on" else "off"}"
            // In another language the model can have found the right one, and only the user can tell.
            // Whose switch it is, only a heading or plain text says.
            return Move.End(if (check.isEmpty() && Wish.same(Wish.name(line), wish.thing)) "Done: $now." else "I need you: $now already$check. Is that what you want?")
        }
        if (line.choice && line.on && wish.on != null) return Move.End("I need you: ${Wish.name(line)} is selected already$check. Is that what you want?")
        // A choice that says something else than what was asked for.
        if (wish.another(line)) return Move.End("I need you: I don't see \"${wish.wanted}\" here. Is \"${line.label}\" what you want?")
        // The user reads this without the page, so it says what the button belongs to.
        val name = if (Guard.bare(line, s)) whose(line, s)?.takeIf { !Wish.same(it, wish.thing) && !Wish.has(line.label, it) } else null
        return Move.End("Ready: ${wish.what}${name?.let { ", which is \"$it\"" }.orEmpty()}$check. Tap \"${line.label}\" yourself.")
    }

    /**
     * The name of what a button such as "Install" belongs to, or null when that isn't what is wanted: the name stands on the button, in
     * the same entry of a list, or above it. The page of a row that was opened has the name from that row.
     */
    private fun whose(line: Screen.Item, s: Screen): String? {
        if (Wish.has(line.label, wish.thing)) return wish.thing
        val near = s.items.filter { it != line && !it.field && if (line.entry != 0) it.entry == line.entry else it.y <= line.y }
        val opened = tried.lastOrNull()?.split(", ").orEmpty().takeIf { it.size > 1 }.orEmpty().filter { p -> p.any(Char::isLetter) }
        return near.firstOrNull { i -> Wish.has(i.label, wish.thing) || opened.any { Wish.same(it, Wish.name(i)) } }?.let(Wish::name)
    }

    /** The search field of an app is a way to anything in it, when no line leads there. */
    private fun searchable(s: Screen) = if (queries.isEmpty() || results.isNotEmpty()) null else s.items.firstOrNull { Guard.searches(it) && it.label !in tried && Guard.types(it, plan.kind) && fresh(it) }
        ?: s.items.firstOrNull { !it.field && OPENS_SEARCH.matches(Guard.split(it.label)) && it.label !in tried && Guard.taps(it, s, plan.kind) && fresh(it) }

    /** Waits or scrolls while the next line of the way that worked before can still turn up. */
    private fun ahead(): Move? = trail.ahead(scrolls, atEnd)?.also { if (it == Move.Scroll) scrolls++ }

    /** The search of the app was opened, so its field comes next, before anything that it suggests. */
    private var searching = false
    private var awaited = false
    /** What to search for: the name, and then its longest word, because many searches want every word to match. */
    private val queries = listOf(wish.thing, wish.thing.split(' ').maxByOrNull { it.length }.orEmpty()).filter { it.length > 3 || it == wish.thing }.distinct().toMutableList()
    private val searches = queries.size
    /** What a search found, once one of them was opened. A wide screen still shows the others beside the page, and they lead somewhere else. */
    private var results = emptySet<String>()
    private fun left(s: Screen) = (if (results.isNotEmpty() && s.items.any(Guard::searches)) tried + results else tried) + s.items.map { it.label }.filter(trail::refused)

    /** The one line with the name of what is wanted needs no model. The first line can be the title of the page itself. */
    private fun direct(lines: List<Screen.Item>, s: Screen): Screen.Item? {
        val open = lines.filter { !it.field && fresh(it) && it != s.items.first() }
        return open.filter { Wish.same(Wish.name(it), wish.thing) }.ifEmpty { open.filter { Wish.has(Wish.name(it), wish.thing) && Wish.words(Wish.name(it)).size <= Wish.words(wish.thing).size + 2 } }
            // "Battery" leads to the battery level, while "Size" can be the size of anything.
            .ifEmpty { open.filter { val name = Wish.name(it); name.length > 2 && Wish.words(name).let { w -> w.isNotEmpty() && Wish.words(wish.thing).take(w.size) == w } } }.singleOrNull()
    }

    private fun search(s: Screen): Move? {
        if (!searching) return null
        val field = s.items.firstOrNull { Guard.searches(it) && Guard.types(it, plan.kind) }
        // The field can come a moment after the rest of the page.
        if (field == null && !awaited) { awaited = true; return Move.Wait }
        searching = false
        return field?.let { onward(it, s) }
    }

    /** Opens [line], which leads to what is wanted. */
    private fun onward(line: Screen.Item, s: Screen): Move {
        plan.at = if (s.items.any { named(it.label, wish.thing) }) 2.coerceAtMost(plan.steps.size - 1) else 1
        val search = Guard.searches(line)
        if (search) repeat(trail.query(line.label) - (searches - queries.size)) { if (queries.size > 1) queries.removeAt(0) }
        trail.took(line.label, downs = scrolls, query = if (search) searches - queries.size else -1)
        tried += line.label
        if (results.isEmpty() && !Guard.searches(line) && queries.size < searches && s.items.any(Guard::searches)) results = s.items.map { it.label }.toSet()
        depth++
        scrolls = 0
        awaited = false
        searching = !line.field && OPENS_SEARCH.matches(Guard.split(line.label))
        return if (search) Move.Type(line, queries.removeFirstOrNull() ?: wish.thing) else use(line, wish.what)
    }

    /** Taps [line], or types the few words that [purpose] needs into it. */
    private fun use(line: Screen.Item, purpose: String): Move {
        if (!line.field) return Move.Tap(line)
        val text = Plan.json(ask("Fill in a text field in a phone app with the few words that the step needs.\nShape: {\"text\": <what to type>}",
            "Request: ${plan.goal}\nStep: $purpose\nField: ${line.label}", Shape.all("text" to Shape.TEXT)))?.optString("text").orEmpty().trim()
        return if (text.isEmpty()) Move.Tap(line) else Move.Type(line, text)
    }

    // The answer to a question

    private val pages = mutableListOf<List<String>>()
    /** Screens that were asked for the answer already. */
    private val asked = mutableSetOf<List<String>>()
    private var missed = 0
    private var away = 0
    private val question = "The user asked: ${Plan.dated(plan.goal)}"

    /** What was opened on the way to the answer, right or wrong, and how many pages deep this is. */
    private val tried = linkedSetOf<String>()
    private var depth = 0

    /**
     * Opens what leads to the answer. Only what is really on the page can be chosen, one page at a time, because a plan made before
     * seeing the app is a guess. A page that leads nowhere is left again, and after a few of them the user is asked.
     */
    private fun way(s: Screen): Move {
        val gone = left(s)
        val lines = s.items.filter { it.label !in gone && Guard.taps(it, s, plan.kind) && (!it.field || Guard.types(it, plan.kind)) }
        val line = if (tried.size == FAR) null else direct(lines, s) ?: leads(lines, wish.what) ?: searchable(s)
        if (line != null) return onward(line, s)
        // Nothing leads further from here, so the answer can only be further down.
        if (atEnd || tried.size == FAR && scrolls >= 3) return leave()
        return if (scrolls++ < 3 && !WHOLE.containsMatchIn(plan.goal)) Move.Scroll else read(s)
    }

    private val request get() = "Request: ${Plan.dated(plan.goal)}\nNow: ${Plan.now()}" + if (tried.isEmpty()) "" else "\nOpened so far: ${tried.joinToString(", then ")}"

    /** The line that leads to [what], or null when these are about other things. */
    private fun leads(items: List<Screen.Item>, what: String): Screen.Item? {
        val lines = items.filter(::fresh)
        val marked = lines.any { it.target }
        val (text, seen) = fitting(lines) { it.target || !marked }
        val offered = seen.filter { it.target || !marked }
        if (offered.isEmpty()) return null
        val answer = ask("""Task: choose the line to open next. ${Screen.LEGEND}
- wants (text): what the request asks for, as an app would call the page that shows it.
- id (number): the line that most likely opens that page, or a page on the way there. A menu, a list or a search field that can hold it counts.
- opens (text): what is behind that line, judged by its name.
- leads (yes or no): yes when what is wanted belongs there. no when that is about another thing.
Form: {"wants": <text>, "id": <number>, "opens": <text>, "leads": "yes" or "no"}""", "$request\n\nLines:\n$text\n\nQuestion: which line leads to $what?",
            Shape.needs(listOf("id", "leads"), "wants" to Shape.TEXT, "id" to Shape.numbers(listOf(0) + offered.map { it.id }), "opens" to Shape.TEXT, "leads" to Shape.names(listOf("yes", "no"))))
        return led(answer, offered)
    }

    private fun led(answer: String, offered: List<Screen.Item>): Screen.Item? {
        say("Asked: what leads there. Answer: ${answer.take(300)}")
        val reply = Plan.json(answer)?.takeIf { it.optString("leads").equals("yes", ignoreCase = true) } ?: return null
        val id = NUMBER_ANY.find(reply.optString("id"))?.value?.toIntOrNull()
        return offered.firstOrNull { it.id == id }
    }

    /** What the lines say, and which ones, or null when the page is about something else. */
    private fun states(text: String, proofs: List<Int>): JSONObject? {
        val answer = ask("""Task: find the lines of a page that answer a request. Each line starts with its number, such as L3, and "##" marks the heading of the lines below it.
- wants (text): the fact that the request asks for, with its thing and its day.
- ids (numbers): the lines that come closest to that fact. The page can use other words or another language for it. A line that says there is nothing is a fact too.
- states (text): the fact that those lines give, with its thing and its day, as the lines and their heading name them.
- match (same or different): same when both are one fact about one thing on one day. different when the lines give another fact, or the fact of another thing or day.
Form: {"wants": <text>, "ids": [<numbers>], "states": <text>, "match": "same" or "different"}""", "$request\n\nLines:\n$text\n\nQuestion: which lines answer the request?",
            Shape.needs(listOf("ids", "match"), "wants" to Shape.TEXT, "ids" to Shape.list(proofs.map { it + 1 }), "states" to Shape.TEXT, "match" to Shape.names(listOf("same", "different"))))
        return stated(answer)
    }

    private fun stated(answer: String): JSONObject? {
        say("Asked: what states it. Answer: ${answer.take(400)}")
        return Plan.json(answer)?.takeIf { it.optString("match").equals("same", ignoreCase = true) }
    }

    /** This page and what is below it don't have the answer. */
    private fun leave(): Move {
        if (depth == 0 || tried.size == FAR || missed++ == 1) return Move.End(NOWHERE).also { lost = true }
        depth--
        trail.back()
        scrolls = 0
        results = emptySet()
        return Move.Back
    }

    /** Looks for the answer on every new screen. */
    private val state = Wish.state(plan.goal)
    private val VIETNAMESE = Regex("(?iu)bật|tắt")
    private fun lookup(s: Screen): Move {
        // The switch with the name in the question says it all.
        state?.let { wish.switch(s, it) }?.let { return finish(if (VIETNAMESE.containsMatchIn(plan.goal)) "${Wish.name(it)} đang ${if (Wish.on(it)) "bật" else "tắt"}." else "${Wish.name(it)} is ${if (Wish.on(it)) "on" else "off"}.") }
        if (pages.isNotEmpty()) return read(s)
        // The pages on the way to the answer didn't have it the last time, so there is nothing to ask before the last one.
        if (tried.size < FAR) {
            val gone = left(s)
            val way = s.items.filter { it.label !in gone && fresh(it) && Guard.taps(it, s, plan.kind) && (!it.field || Guard.types(it, plan.kind)) }
            (trail.next(way) ?: ahead()?.let { return it } ?: trail.next(way))?.let { say("The same way as before"); return onward(it.first, s) }
        }
        val rows = facts(s)
        val lines = rows.map { it.markdown }
        if (!asked.add(lines)) return way(s)
        // The name of a page that could have the answer isn't the answer.
        val (answer, last) = find(lines, rows.filter { it.menu }.map { it.markdown }.toSet()) ?: return way(s)
        // A list can go on below the screen.
        if ((last >= lines.size - 3 || WHOLE.containsMatchIn(plan.goal)) && !atEnd) return read(s)
        return finish(answer)
    }

    /** The lines that can hold an answer. A search field only says what was typed into it, which is the question itself, and so do the searches before. */
    private fun facts(s: Screen) = s.rows().filterNot { it.typed.isNotEmpty() && (Guard.searches(it.text) || Wish.has(plan.goal, it.typed)) || EARLIER.matches(it.text) }

    /** How many lines of the page were searched, and the ones that count for a question about all of it. */
    private var searched = 0
    private val collected = linkedSetOf<String>()

    /** Reads the page down to its end, part by part, because a long one doesn't fit into one question. */
    private fun read(s: Screen): Move {
        val lines = facts(s).map { it.markdown }
        val end = atEnd || lines == pages.lastOrNull()
        if (lines != pages.lastOrNull()) pages += lines
        val all = joined(pages)
        val over = end || pages.size >= LONGEST
        // Only matters when all of the page counts.
        val note = if (over && !end && WHOLE.containsMatchIn(plan.goal)) " (I didn't read to the end of the page.)" else ""
        if (!over && all.drop(searched).sumOf { it.length + 6 } < PART) return Move.Scroll
        val part = listOfNotNull(all.take(searched).lastOrNull { it.startsWith("## ") }) + all.drop(searched)
        val whole = WHOLE.containsMatchIn(plan.goal)
        // A page that fits into one question needs no collecting.
        if (whole && (searched > 0 || !over)) evidence(part)?.let { (_, ids) -> ids.forEach { collected += part[it] } }
        else find(part)?.let { return finish(it.first + note) }
        // The last lines can have been cut off by the edge.
        searched = (all.size - 3).coerceAtLeast(searched)
        if (!over) return Move.Scroll
        if (collected.isNotEmpty()) find(collected.toList())?.let { return finish(it.first + note) }
        pages.clear()
        searched = 0
        collected.clear()
        return leave()
    }

    private fun finish(answer: String): Move { plan.at = plan.steps.size; return Move.End("Answer: ${left(plan.goal, answer)}") }

    /**
     * The answer and the last line that proves it, or null. A small model calls anything an answer, so it has to name the lines that
     * say it, and code checks those. [menu] are lines that prove nothing.
     */
    private fun find(lines: List<String>, menu: Set<String> = emptySet()): Pair<String, Int>? {
        val (said, all) = evidence(lines, menu) ?: return null
        // "How much" is answered by the lines with a number, and what else was named is the name of a page or a button.
        val ids = if (AMOUNT.containsMatchIn(plan.goal) && !WHOLE.containsMatchIn(plan.goal)) all.filter { lines[it].any(Char::isDigit) }.ifEmpty { all.filter { NONE.containsMatchIn(lines[it]) } } else all
        if (ids.isEmpty()) { say("Those lines have no number"); return null }
        val proof = ids.joinToString("; ") { lines[it] }
        // What belongs to a line often stands right beside it.
        val around = NUMBER.findAll(ids.flatMap { (it - 2..it + 2) }.mapNotNull(lines::getOrNull).joinToString("\n") + "\n$question\n" + Plan.now().replace(CLOCK, "")).map { it.value }.toSet()
        // The app's own words are better than words that they don't prove.
        val answer = if (said.isEmpty() || said == "null" || NOTHING.containsMatchIn(said) || NUMBER.findAll(said).any { it.value !in around }) proof.take(400) else said
        return answer to ids.last()
    }

    /** What the model says, and the lines that it names for it. */
    private fun evidence(lines: List<String>, menu: Set<String> = emptySet()): Pair<String, List<Int>>? {
        var room = 5_000
        val shown = lines.takeWhile { room -= it.length + 6; room > 0 }
        // What is switched off isn't what counts, when something else in the list is on, unless it is what the question names.
        val counts = shown.indices.filter { RESULTS.matches(shown[it].removePrefix("## ")) }.toSet()
        val off = counts + if (WHOLE.containsMatchIn(plan.goal) || OFF.containsMatchIn(plan.goal) || shown.none { it.endsWith("(on)") }) emptySet() else shown.indices.filter { shown[it].endsWith("(off)") && !Wish.has(shown[it], wish.thing) }.toSet()
        val proofs = shown.indices.filter { it !in off && shown[it] !in menu && !shown[it].startsWith("## ") && (shown[it].any(Char::isDigit) || shown[it].split(' ').size >= 3) }
            // A page can say it in one word, such as "Offline".
            .ifEmpty { shown.indices.filter { it !in off && shown[it] !in menu && !shown[it].startsWith("## ") } }
        if (proofs.isEmpty()) return null
        val text = shown.indices.filter { it !in off }.joinToString("\n") { (if (shown[it].startsWith("## ")) "\n" else "") + "L${it + 1}: ${shown[it]}" }
        val reply = states(text, proofs) ?: return null
        val ids = NUMBER_ANY.findAll(reply.optString("ids")).mapNotNull { it.value.toIntOrNull()?.minus(1) }.filter { it in proofs }.distinct().sorted().take(Shape.MOST).toList()
        say("Lines with the answer: ${ids.map { it + 1 }}")
        if (ids.isEmpty()) return null
        // A small model takes the day beside the right one. The lines and their heading say which day they are about.
        val about = ids.map { shown[it] } + listOfNotNull(shown.take(ids.first()).lastOrNull { it.startsWith("## ") })
        if (Plan.otherDay(plan.goal, about.joinToString("\n"))) { say("Those lines are about another day"); return null }
        return reply.optString("answer").replace(LINE_NUMBER, "").trim() to ids
    }

    // Questions

    private fun page(s: Screen, pages: String): String {
        val names = PAGE_NAME.findAll(pages).map { it.groupValues[1] }.toList()
        val answer = ask("""Name the kind of page that a phone app shows. You see the lines on its screen. ${Screen.LEGEND}
$pages
Shape: {"page": <one of these names>}""", "Lines:\n${s.text(dead, 2_500)}\n\nWhich page is it?", Shape.all("page" to Shape.names(names)))
        return Plan.json(answer)?.optString("page").orEmpty().trim().lowercase().let { if (it in names) it else "other" }.also { say("Page: $it") }
    }

    /** One question about a saved screen, for tests: the answer that it shows, and the line to tap. */
    fun answerOn(s: Screen): String? = find(facts(s).map { it.markdown })?.first
    /** What would be opened on a saved screen to get to the answer. */
    fun wayOn(s: Screen): String? = (way(s) as? Move.Tap)?.item?.label
    fun lineOn(s: Screen, question: String): String? = pick(s, question)?.label

    private fun tap(s: Screen, question: String): Move? = pick(s, question)?.let { Move.Tap(it) }
    private fun pick(s: Screen, question: String) = pick(s.items, question, s)

    private fun pick(items: List<Screen.Item>, question: String, s: Screen? = null): Screen.Item? {
        val lines = items.filter { fresh(it) && (s == null || !Guard.never(it, s) && !Guard.last(it, s) && (plan.kind != Plan.Kind.RIDE || Guard.taps(it, s, plan.kind))) }
        // Some apps don't say what can be tapped at all. Where one does, "none of these" is an answer, not a reason to offer the rest.
        val marked = lines.any { it.target }
        return choose(lines, question) { it.target || !marked }
    }

    private fun choose(lines: List<Screen.Item>, question: String, numbered: (Screen.Item) -> Boolean): Screen.Item? {
        val (text, seen) = fitting(lines, numbered)
        if (seen.none(numbered)) return null
        val answer = ask("""Find one line on the screen of a phone app. ${Screen.LEGEND}
- The right line is what the question asks for.
- 0 is for a screen that lacks it.
Shape: {"id": <the number of the line, or 0>}""", "Lines:\n$text\n\n$question",
            Shape.all("id" to Shape.numbers(listOf(0) + seen.filter(numbered).map { it.id })))
        say("Asked: ${question.take(80)} Answer: ${answer.take(120)}")
        // Half a JSON object can end in half a number.
        val id = Regex("\\d+").find(Plan.json(answer)?.optString("id") ?: answer.takeIf { '{' !in it }.orEmpty())?.value?.toIntOrNull()
        return seen.firstOrNull { it.id == id && numbered(it) }
    }

    /** As many [lines] as fit into one question, as text, and which ones those are. */
    private fun fitting(lines: List<Screen.Item>, numbered: (Screen.Item) -> Boolean): Pair<String, List<Screen.Item>> {
        var room = 4_000
        val texts = lines.map { it.line(numbered(it)) }.takeWhile { room -= it.length + 1; room >= 0 }
        return texts.joinToString("\n") to lines.take(texts.size)
    }

    private fun pickAll(items: List<Screen.Item>, question: String): List<Screen.Item> {
        val (text, seen) = fitting(items) { true }
        if (seen.isEmpty()) return seen
        val answer = ask("""Find all lines on the screen of a phone app that fit a question. ${Screen.LEGEND}
Shape: {"ids": [<the numbers of the lines that fit>]}""", "Lines:\n$text\n\n$question",
            Shape.all("ids" to Shape.list(seen.map { it.id })))
        say("Asked: ${question.take(80)} Answer: ${answer.take(120)}")
        val ids = Regex("\\d+").findAll(Plan.json(answer)?.optString("ids").orEmpty()).mapNotNull { it.value.toIntOrNull() }.toSet()
        return seen.filter { it.id in ids }
    }

    private fun fresh(i: Screen.Item) = i.label !in dead && taps.getOrDefault(i.label, 0) < 2

    // The end

    private fun hand(s: Screen, r: JSONObject): Move {
        plan.at = plan.steps.size
        r.put("status", "ready").put("button", button(s).id).put("note", note)
        return Move.End(plan.problem(r, s)?.let { "I need you: $it" } ?: plan.summary(r, s))
    }

    /** The button for the last tap. Others beside it can be other ways to book. */
    private fun button(s: Screen) = s.items.filter { Guard.last(it, s) }.let { all -> all.firstOrNull { Regex("(?i)^(?:book|đặt|add|thêm)(?![\\p{L}])").containsMatchIn(it.label) } ?: all.first() }

    private fun lost(s: Screen): Move = when {
        s.items.size < 3 -> Move.Scroll
        backs++ < 2 -> { trail.back(); Move.Back }
        else -> stuckAt("this page")
    }

    private fun stuckAt(where: String) = Move.End(stuck("I don't know how to go on from $where"))
    private fun stuck(why: String) = "I got stuck: $why.".also { lost = true }

    private fun list(name: String): List<String> = plan.filled.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.optString(it).trim() } }.orEmpty().filter { it.isNotEmpty() }
    private fun want(name: String) = plan.filled.optString(name).trim().let { if (it == "null") "" else it }
    /** The name in a row. A price or a rank can stand before it. */
    private fun first(i: Screen.Item) = i.label.split(", ").let { parts -> parts.firstOrNull { p -> p.any { it.isLetter() } } ?: parts.first() }.trim()
    private fun head(i: Screen.Item) = plain(first(i))
    private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase().trim()
    /** The later end of "25-35 mins". */
    private fun minutes(label: String) = Regex("(\\d+) ?(?:mins?|minutes?|phút)", RegexOption.IGNORE_CASE).find(label)?.groupValues?.get(1)?.toIntOrNull()

    companion object {
        /** [answer] with what is left first, when [goal] asks for that and the page only says how much of the whole is used. */
        fun left(goal: String, answer: String): String {
            if (!REST.containsMatchIn(goal) || !SPENT.containsMatchIn(answer) || REST.containsMatchIn(answer)) return answer
            val (used, unit, all, same) = OF_ALL.find(answer)?.destructured ?: return answer
            fun number(s: String) = s.replace(',', '.').toDoubleOrNull()
            val rest = (number(all) ?: return answer) - (number(used) ?: return answer)
            if (rest < 0 || !unit.equals(same, ignoreCase = true)) return answer
            return "About ${String.format(java.util.Locale.ENGLISH, "%.1f", rest).removeSuffix(".0")} $unit left. $answer"
        }
        /** How many things a search found, which says nothing about them. */
        private val RESULTS = Regex("(?iu)(?:\\d+ )?(?:search )?(?:results?|kết quả)(?: tìm kiếm)?(?: ?[(:]? ?\\d+\\)?)?")
        /** An earlier search in a list of them, each with its button to take it out: "battery | Delete battery". */
        private val EARLIER = Regex("(?iu)(?:(?:^|(?<=.) \\| )(.+?) \\| (?:delete|remove|clear|xo[áa]|x[óo]a|gỡ) \\1(?= \\| |$))+")
        /** An amount without a number. */
        private val NONE = Regex("(?iu)(?<!\\p{L})(?:no|not|none|never|nothing|unlimited|full|empty|forever|always|không|chưa|hết|đầy|luôn)(?!\\p{L})")
        private val AMOUNT = Regex("(?iu)(?<!\\p{L})(?:how (?:much|many|long|far)|bao nhiêu|bao lâu|bao xa|mấy)(?!\\p{L})")
        private val REST = Regex("(?iu)(?<!\\p{L})(?:left|free|remain(?:s|ing)?|available|còn|trống)(?!\\p{L})")
        private val SPENT = Regex("(?iu)(?<!\\p{L})(?:used|đã (?:dùng|sử dụng))(?!\\p{L})")
        private val OF_ALL = Regex("(?iu)(\\d+(?:[.,]\\d+)?) ?([KMGT]B)(?: (?:used|đã dùng|đã sử dụng))?,? ?(?:/|of|in|out of|trên|trong|trong tổng số) ?(\\d+(?:[.,]\\d+)?) ?([KMGT]B)")

        /**
         * Whether [label] is a thing called [name]: half of the words and every number of the name are in it. Written accents and the
         * order don't matter. A model says yes to anything when nothing fits, so what a task is about isn't left to it.
         */
        fun named(label: String, name: String): Boolean {
            val there = Wish.words(label).toSet()
            val asked = Wish.words(name).distinct()
            val found = found(label, name)
            return found > 0 && found * 2 >= asked.size && asked.filter { it[0].isDigit() }.all { it in there }
        }
        /** How many different words of [name] are in [label]. "Fung Ha" and "FungHa" are the same. */
        fun found(label: String, name: String): Int {
            fun pairs(words: List<String>) = words.zipWithNext { a, b -> a + b }
            val there = Wish.words(label).let { (it + pairs(it)).toSet() }
            val asked = Wish.words(name)
            val split = asked.zipWithNext().filter { (a, b) -> a + b in Wish.words(label) }.flatMap { listOf(it.first, it.second) }
            return asked.distinct().count { it in there || it in split }
        }
        /** The whole label of a button that opens the search, also as a resource name such as "action_search_layout". */
        internal val OPENS_SEARCH = Regex(
            "(?:(?:menu|action|home|homepage|toolbar|settings|btn|button|icon|open) ){0,2}(?:search|find|tìm kiếm|tìm)" +
                "(?:,? (?:settings|in settings|button|btn|icon|menu|action|bar|layout|view|cài đặt|trong cài đặt|nút)){0,3}",
            RegexOption.IGNORE_CASE,
        )
        fun opens(goal: String) = OPENS.matches(goal.trim())
        /** The page itself is what the user wants. */
        private val OPENS = Regex("(?:open|show|see|view|go to|mở|xem|vào)(?: .*)?", RegexOption.IGNORE_CASE)

        private const val MAX_STEPS = 18
        private const val MAX_TURNS = 150
        /** Screens of one page, and characters of it for one question. */
        private const val LONGEST = 30
        private const val PART = 4_000
        /** Questions that one line can't answer. */
        private val WHOLE = Regex("(?<![\\p{L}])(?:how many|all|total|sum|cheapest|most|least|lowest|highest|longest|shortest|latest|earliest|largest|biggest|smallest|mấy(?! giờ)|tất cả|tổng|nhất)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val OFF = Regex("(?<![\\p{L}])(?:off|disabled|tắt)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private const val SETTLE_MS = 1_500L
        private const val KEY_BACK = 4
        private const val FAR_KM = 30
        /** Nobody takes a ride this far without saying so. */
        private const val TOO_FAR_KM = 100
        /** Words for a kind of place, without accents. */
        private val KINDS = "san bay truong dai hoc benh vien cho quan nha hang toa trung tam thuong mai tttm cong ty ga ben xe khach san duong pho phuong tp thanh the at in on of airport station hospital university school college mall market restaurant cafe coffee shop hotel building tower street road district city center centre park".split(' ').toSet()
        /** Results this close to each other are entrances of one place. */
        private const val ONE_PLACE_KM = 1.0
        private val AWAY = Regex("(?<![\\p{L}\\p{N}])\\d+(?:[.,]\\d+)? ?k?m(?![\\p{L}])", RegexOption.IGNORE_CASE)
        /** Pages that a look-up opens at most. */
        private const val FAR = 5
        /** "4.6 (92)". */
        private val RATING = Regex("\\d[.,]\\d ?\\(\\d")
        /** What is taken off, or has to be spent for it. */
        private val OFFER = Regex("(?<![\\p{L}])(?:off|min\\.? spend|giảm|đơn tối thiểu|voucher)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        /** How many results the user picks from. */
        private const val CHOICES = 3
        private const val NOWHERE = "I need you: I didn't find that on the pages I opened. Where in the app is it?"
        /** One digit alone can be a count. */
        private val NUMBER = Regex("\\d{2,}")
        /** The time now proves nothing: "41 sessions" at 4:41. */
        private val CLOCK = Regex("\\d\\d:\\d\\d")
        private val LINE_NUMBER = Regex("(?<![\\p{L}\\p{N}])L\\d+: ")
        private val NUMBER_ANY = Regex("\\d+")
        internal val NOTHING = Regex("(?:do(?:es)?|did) not (?:say|specify|mention|show|provide|contain)|(?:doesn't|don't) (?:say|specify|mention|show|provide|contain)|not (?:mentioned|specified|provided)|không (?:có thông tin|đề cập|nêu|rõ)", RegexOption.IGNORE_CASE)

        /** Pages read while scrolling, as one list. What stays at the top and the bottom counts once, and so does what two pages share. */
        fun joined(pages: List<List<String>>): List<String> {
            val all = pages.firstOrNull().orEmpty().toMutableList()
            for ((before, next) in pages.zipWithNext()) {
                val top = before.zip(next).takeWhile { (a, b) -> a == b }.size
                val old = before.drop(top)
                val new = next.drop(top)
                val most = old.asReversed().zip(new.asReversed()).takeWhile { (a, b) -> a == b }.size
                // Two pages can also end alike by chance, so the bottom that lets them share the most counts.
                val (rest, shared) = (most downTo 0).map { bottom ->
                    val a = old.dropLast(bottom)
                    val b = new.dropLast(bottom)
                    // A line cut off by the edge reads differently on the next page.
                    b to ((0..2).firstNotNullOfOrNull { cut -> (minOf(a.size - cut, b.size) downTo 1).firstOrNull { a.dropLast(cut).takeLast(it) == b.take(it) } } ?: 0)
                }.maxBy { it.second }
                all += rest.drop(shared)
            }
            return all
        }
        private val AGAIN = Regex("order again|reorder|đặt lại|mua lại", RegexOption.IGNORE_CASE)
        private val SEARCH = Regex("^(?:search|tìm|what shall we|what would you like|bạn muốn|what are you craving)", RegexOption.IGNORE_CASE)
        private val WHERE = Regex("^(?:where to|where are you going|đi đâu|bạn muốn đi đâu|bạn đi đâu)", RegexOption.IGNORE_CASE)
        private val TO = Regex("where to|destination|drop-?off|going|điểm đến|đi đâu|đến đâu", RegexOption.IGNORE_CASE)
        private val SERVICES = mapOf("motorbike" to setOf("bike", "xe máy", "motorbike"), "car" to setOf("car", "ô tô", "xe hơi"))
        private val LATER = Regex("(?<![\\p{L}])(?:later|schedule|advance|đặt trước|hẹn giờ)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        /** The page that asks where the driver picks the user up. */
        val PICKUP = Regex("^(?:choose|confirm|chọn|xác nhận).*(?:pick-?up|điểm đón)", RegexOption.IGNORE_CASE)
        private val BIKE = Regex("bike|(?<![\\p{L}])(?:xe máy|xe ôm|moto)", RegexOption.IGNORE_CASE)
        private val CAR = Regex("(?<![\\p{L}])(?:car|taxi|ô tô|xe hơi|suv|ev|electric vehicle|xe điện)(?![\\p{L}])|grabcar|\\d[ -]?(?:seater|chỗ)", RegexOption.IGNORE_CASE)
        fun saysVehicle(goal: String) = Normalizer.normalize(goal, Normalizer.Form.NFC).let { BIKE.containsMatchIn(it) || CAR.containsMatchIn(it) }
        private val BETTER = Regex("(?<![\\p{L}])(?:plus|premium|cao cấp)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private val SAVER = Regex("saver|tiết kiệm|share|ghép", RegexOption.IGNORE_CASE)
        private val STANDARD = Regex("(?<![\\p{L}])(?:standard|tiêu chuẩn|thường)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        private const val CLOSE = "Which line only closes this, such as Not now, Skip or X?"
        /** Nearer than this is where the user is. */
        private const val NEAR_KM = 0.3
        private val HERE = Regex("current location|vị trí hiện tại", RegexOption.IGNORE_CASE)
        private val A_SCHOOL = Regex("universit|college|school|academy|(?<![\\p{L}])(?:trường|đại học|đh|học viện|cao đẳng)(?![\\p{L}])", RegexOption.IGNORE_CASE)
        val SCHOOL = setOf("trường", "trường học", "trường tôi", "trường mình", "school", "my school")
        private val PERSONAL = SCHOOL + setOf("nhà", "nhà tôi", "nhà mình", "công ty", "cơ quan", "chỗ làm", "văn phòng",
            "home", "my home", "work", "my work", "office", "my office")

        private val PAGE_NAME = Regex("^- (\\w+):", RegexOption.MULTILINE)
        private const val POPUP = "- popup: an advert, an offer or a notice on top that has to be closed first."
        private const val RIDE_PAGES = """$POPUP
- home: the start page of the whole app, with many different services.
- start: the page for rides, before a place to go to was entered.
- places: places to choose from, or a text field to search for a place.
- pickup: asks to confirm where the driver picks the user up.
- other: any other page."""
        private const val ORDER_PAGES = """$POPUP
- home: the start page of the whole app, with many different services.
- food: the part of the app for food and drinks.
- other: any other page."""
    }
}
