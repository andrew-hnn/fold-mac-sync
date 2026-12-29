package io.github.andrewhnn.agent.suggest

import android.content.Context
import android.os.RemoteException
import android.os.SystemClock
import android.text.format.DateUtils
import android.util.Log
import android.view.Gravity
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.IPhoneService
import io.github.andrewhnn.agent.recall.Cue
import io.github.andrewhnn.agent.recall.Cues
import io.github.andrewhnn.agent.recall.Memory
import io.github.andrewhnn.agent.recall.Private
import io.github.andrewhnn.agent.recall.RecallService
import io.github.andrewhnn.agent.task.Work
import io.github.andrewhnn.agent.ui.Chip
import io.github.andrewhnn.agent.ui.Why
import io.github.andrewhnn.agent.ui.WhyActions
import io.github.andrewhnn.agent.ui.WhyCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shows what fits from before inside the empty text field that the user is about to type in. A tap types it and never sends it.
 * [pause] is why nothing is read now, or null. [shown] is called when a suggestion appears.
 */
class Chips(private val ctx: Context, private val pause: () -> String?, private val shown: () -> Unit) {
    /** What is on the screen now. Only the main thread changes it. */
    private inner class Up(var spot: Spot, val label: String, val cue: Cue) {
        /** The suggestion was typed, and the pill takes it back. */
        var typed by mutableStateOf(false)
        /** How long the text in the field was right after that. The app can write it in its own way. */
        var length = 0
        var card: Floating? = null
        /** When it began to say what it says now. */
        var since = 0L
        /** Whether the field took it. */
        var typing: Deferred<Boolean>? = null
        var undoing = false
        var wide = 0
        val chip: Floating = Floating(ctx) { Chip(if (typed) "Undo" else cue.clue.text, if (typed) "Undo" else "Type in ${cue.clue.text}", !typed, { if (typed) undo(this) else type(this) }, { if (!typed) why(this) }, room.dp) }
        private val room get() = chip.dp(spot.right - spot.left) - 12
    }
    @Volatile private var up: Up? = null
    private lateinit var scope: CoroutineScope
    private lateinit var phone: IPhoneService
    /** The field where the user has just taken a suggestion back. It gets no other one while the cursor stays there: a second tap would type it. */
    @Volatile private var resting: Spot? = null
    /** The page or the memory has changed since a field was last looked at. */
    @Volatile private var stale = false

    val showing get() = up != null
    fun done(text: String, now: Long) = Suggest.done(ctx, text, now)
    fun turned() { stale = true }

    /** Follows the cursor until the coroutine ends. */
    suspend fun follow(phone: IPhoneService) = coroutineScope {
        scope = this
        this@Chips.phone = phone
        try { watch() } finally { withContext(NonCancellable) { drop() } }
    }

    private suspend fun watch() {
        var before = ""
        var misses = 0
        /** How often the page in front couldn't be read since the cursor came here. */
        var blank = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            // Agent types too while it works, and then a suggestion would only be in its way.
            val work = Work.now.value
            if (!Suggest.wanted(ctx) || !Suggest.allowed(ctx) || pause() != null || work.goal.isNotEmpty() && work.outcome == null) { drop(); before = ""; delay(3_000); continue }
            try {
                val now = phone.field(before, if (before.isEmpty()) 5_000 else if (stale && resting == null && up == null) SOON_MS else 1_000)
                val fresh = now != before
                if (fresh) blank = 0
                before = now
                val spot = Spot.of(now)
                if (spot == null || resting?.like(spot) == false) resting = null
                if (keeps(spot)) {
                    misses = 0
                    if (stale) {
                        // Another chat can have opened around the same field.
                        stale = false
                        when (belongs()) {
                            true -> blank = 0
                            false -> { drop(); stale = true }
                            null -> if (++blank < 4) stale = true else drop()
                        }
                    }
                    continue
                }
                if (spot == null || spot.filled > 0) { misses = 0; continue }
                if (resting != null || !fresh && !stale) continue
                // The keyboard is still moving it.
                if (phone.field(now, 250) != now) { stale = true; continue }
                stale = false
                // Right after a move, the page can still be loading.
                if (!look(spot, now) && ++blank < 4) stale = true
                misses = 0
            } catch (e: IllegalStateException) {
                // Between two pages there can be nothing to read.
                if (e is CancellationException || ++misses >= 10) throw e
                delay(1_000)
            }
        }
    }

    /** Whether what is shown still belongs there. If not, it goes. */
    private suspend fun keeps(spot: Spot?): Boolean = withContext(Dispatchers.Main) {
        val u = up ?: return@withContext false
        val stays = spot != null && spot.same(u.spot) && if (!u.typed) spot.filled == 0 else {
            if (u.length == 0) u.length = spot.filled
            spot.filled == u.length
        }
        if (!stays) { drop(); return@withContext false }
        if (spot!!.top != u.spot.top || spot.bottom != u.spot.bottom || spot.left != u.spot.left || spot.right != u.spot.right || u.chip.screen.width() != u.wide) {
            // A card about it would hang in the air.
            u.card?.close()
            u.card = null
            u.spot = spot
            return@withContext window(u) { place(u) }
        }
        true
    }

    /** Whether the page in front still has what the suggestion was found by. Null when it couldn't be read. */
    private suspend fun belongs(): Boolean? {
        val u = up?.takeUnless { it.typed } ?: return true
        val page = RecallService.read(ctx, phone).page?.takeIf { it.app == u.spot.app } ?: return null
        return Cues.find(page, Memory.of(ctx)) { _, clue -> clue.text == u.cue.clue.text } != null
    }

    /** Looks for a suggestion and shows it. False when the page in front couldn't be read. */
    private suspend fun look(spot: Spot, now: String): Boolean {
        if (spot.app in Suggest.quiet(ctx) || spot.app in Memory.leftOut(ctx)) return true
        // The same reading as for the memory, so a private page or window gets no suggestion either.
        val read = RecallService.read(ctx, phone)
        val page = read.page?.takeIf { it.app == spot.app } ?: return false.also { Log.i(TAG, "No chip: ${read.why.ifEmpty { "another app is in front" }}") }
        // On a page about a password, a code or a card, a field that doesn't clearly say what it is for is probably for that.
        if (!Fit.clear(spot, page.label) && (read.secrets || page.lines.any(Private::field))) return true.also { Log.i(TAG, "No chip: an unclear field on a page with secrets") }
        if (Fit.kinds(spot, page.label).isEmpty()) return true.also { Log.i(TAG, "No chip: not a field for one") }
        val out = Memory.leftOut(ctx)
        val cue = Cues.find(page, Memory.of(ctx)) { from, clue -> from.app !in out && !done(clue.text, page.time) && Fit.takes(spot, page.label, clue) } ?: return true.also { Log.i(TAG, "No chip: nothing fits") }
        // That took a moment.
        if (phone.field(now, 0) != now) { stale = true; return true }
        withContext(Dispatchers.Main) {
            val u = Up(spot, page.label, cue)
            // Too small to hold it.
            if (spot.right - spot.left < u.chip.px(140) || spot.bottom - spot.top < u.chip.px(28)) { u.chip.close(); return@withContext }
            up = u
            u.since = SystemClock.uptimeMillis()
            u.chip.blank = { Log.w(TAG, "No chip: Android drew nothing"); scope.launch { if (up === u) drop() } }
            if (window(u) { place(u) }) shown()
        }
        return true
    }

    /** The permission to show windows can go at any time, and then all of it goes. */
    private suspend fun window(u: Up, show: () -> Unit): Boolean = try { show(); true } catch (e: RuntimeException) {
        if (e is CancellationException) throw e
        Log.w(TAG, "No window: ${e.javaClass.simpleName}")
        if (up === u) drop()
        false
    }

    private fun place(u: Up) {
        val s = u.spot
        u.wide = u.chip.screen.width()
        val height = minOf(u.chip.px(40), s.bottom - s.top - u.chip.px(4))
        // In a tall field the first line is where the cursor is.
        val top = if (s.bottom - s.top > u.chip.px(96)) s.top + u.chip.px(8) else (s.top + s.bottom - height) / 2
        // On the side where no text begins.
        if (s.rtl) u.chip.put(Gravity.TOP or Gravity.LEFT, s.left + u.chip.px(6), top, height = height)
        else u.chip.put(Gravity.TOP or Gravity.RIGHT, u.wide - s.right + u.chip.px(6), top, height = height)
    }

    private suspend fun drop() = withContext(Dispatchers.Main) {
        up?.let { it.card?.close(); it.chip.close() }
        up = null
    }

    /** Also while it can't be seen yet. */
    private fun early(u: Up) = u.chip.seen == 0L || SystemClock.uptimeMillis() - maxOf(u.since, u.chip.seen) < EARLY_MS

    private fun type(u: Up) {
        if (up !== u || u.typed || early(u)) return
        u.card?.close()
        u.card = null
        val text = u.cue.clue.text
        Suggest.done(ctx, text, true)
        // At once, so that a second tap can't type it again.
        u.typed = true
        u.since = SystemClock.uptimeMillis()
        u.chip.stir()
        val typing = scope.async { fill(u, "", text) }
        u.typing = typing
        scope.launch(Dispatchers.Main) {
            if (!typing.await()) {
                Suggest.done(ctx, text, false)
                // Not in this field again.
                resting = u.spot
                if (up === u) drop()
                Toast.makeText(ctx, "This field didn’t take it", Toast.LENGTH_SHORT).show()
                return@launch
            }
            delay(UNDO_MS)
            if (up === u && !u.undoing) drop()
        }
    }

    private fun undo(u: Up) {
        if (up !== u || u.undoing || early(u)) return
        u.undoing = true
        scope.launch(Dispatchers.Main) {
            resting = u.spot
            // It can still be on its way into the field. What the user has typed since stays.
            if (u.typing?.await() == true && !fill(u, u.cue.clue.text, "")) Toast.makeText(ctx, "The text has changed, so it stays", Toast.LENGTH_SHORT).show()
            if (up === u) drop()
        }
    }

    private suspend fun fill(u: Up, was: String, text: String) = withContext(Dispatchers.IO) {
        try { phone.fill(u.spot.json().toString(), was, text) } catch (e: CancellationException) { throw e } catch (_: IllegalStateException) { false } catch (_: RemoteException) {
            // Shizuku has stopped.
            false
        }
    }

    /** Where the suggestion comes from, above or below its field. */
    private fun why(u: Up) {
        if (up !== u || u.card != null) return
        if (early(u)) return
        val from = u.cue.from
        val time = DateUtils.formatDateTime(ctx, from.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)
        fun refuse() { Suggest.done(ctx, u.cue.clue.text, true); scope.launch { drop() } }
        val on = object : WhyActions {
            override fun type() = type(u)
            override fun notNow() = refuse()
            override fun forget() { refuse(); scope.launch(Dispatchers.IO) { Memory.of(ctx).forget(from.id) } }
            override fun quiet() { Suggest.quiet(ctx, u.spot.app, true); scope.launch { drop() } }
        }
        // Android draws the card below the keyboard, so it goes where more room is left.
        val end = u.spot.keys.takeIf { it > u.spot.bottom } ?: u.chip.screen.height()
        val above = u.spot.top > end - u.spot.bottom
        val most = u.chip.dp(if (above) u.spot.top else end - u.spot.bottom) - 16
        val card = Floating(ctx, { u.card?.close(); u.card = null }) { WhyCard(Why(u.cue.clue.text, u.cue.line, if (from.picture != null) "Your screenshot" else from.label, time, u.cue.key, u.label), on, most.coerceAtLeast(96).dp) }
        u.card = card
        card.blank = { if (u.card === card) u.card = null }
        val all = card.screen
        val width = minOf(all.width() - card.px(16), card.px(420))
        val x = (u.spot.right - width).coerceIn(card.px(8), all.width() - width - card.px(8))
        scope.launch(Dispatchers.Main.immediate) {
            window(u) {
                if (above) card.put(Gravity.BOTTOM or Gravity.LEFT, x, all.height() - u.spot.top + card.px(8), width)
                else card.put(Gravity.TOP or Gravity.LEFT, x, u.spot.bottom + card.px(8), width)
            }
        }
    }

    private companion object {
        const val TAG = "AgentSuggest"
        /** A tap that comes sooner was meant for what stood there before. */
        const val EARLY_MS = 400
        /** The wait before another look, when the last one came too early. */
        const val SOON_MS = 300
        const val UNDO_MS = 5_000L
    }
}
