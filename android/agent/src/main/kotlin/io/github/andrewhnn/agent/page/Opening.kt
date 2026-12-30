package io.github.andrewhnn.agent.page

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** A worker holds the opening it started with, even after the next card appears. */
class Opening(val talk: Long, val since: Long, val enabled: Boolean) {
    val page = MutableStateFlow<Page?>(null)
    private val windows = Windows()
    private var pending: Bitmap? = null
    val picture = MutableStateFlow<Bitmap?>(null)
    val selected = MutableStateFlow(false)
    var manual: Boolean? = null
    private var received = false
    private val settled = MutableStateFlow(!enabled)

    fun screenshot(value: Bitmap?) {
        if (closed || !enabled) return
        pending = value
        received = true
        publish()
    }

    fun judge(index: Int, count: Int, value: Page?) {
        windows.read(index, count, value)
        publish()
    }

    private fun publish() {
        if (!windows.done) return
        // An app that gives nothing at all never gets as far as [deliver].
        if (!windows.allowed) pending = null else if (!ready.value) return
        picture.value = pending
        settled.value = received || !windows.allowed
    }

    private val ready = MutableStateFlow(!enabled)
    var missing = NOTHING
    /** Why there is nothing to answer from. */
    fun why() = if (!settled.value) LATE else missing
    @Volatile var closed = false
        private set
    val chosen = MutableStateFlow(false)
    var attached: Boolean
        get() = chosen.value
        set(value) { chosen.value = value }
    var consent = false
    val history = mutableListOf<Long>()
    /** The last question about this screen went with its picture, so "and on the left?" is about it. */
    var pictured = false
        private set
    /** The user took the text off the card. A question about the picture doesn't bring it back. */
    var textOff = false

    /** What the next question takes along, for the card to show. */
    fun choose(picture: Boolean) {
        attached = page.value?.kind == Kind.OPEN && !(picture && textOff)
        if (attached) textOff = false
        selected.value = picture
    }

    /** Whether the text can answer. What goes on about the picture alone needs the picture again. */
    fun hasText(follow: Boolean) = page.value != null && !(follow && textOff)

    /** Whether [text] needs the picture. One that is asked [again] needs it once more, whatever its words. */
    fun sees(text: String, follow: Boolean, answered: Boolean, again: Boolean = false) =
        manual ?: (again && pictured || Pages.picture(text, hasText(follow), null, follow, answered))

    /** A question about something else goes to another conversation. */
    fun leave() { pictured = false }

    /** The question has gone. A tap on the picture's chip was for that one alone. */
    fun sent(picture: Boolean) {
        pictured = picture
        selected.value = false
        if (manual == true) manual = null
    }

    fun deliver(value: Page?, home: Boolean = false) {
        if (closed || ready.value) return
        if (home) missing = "There’s no page on the home screen."
        page.value = value?.takeIf { it.kind == Kind.PRIVATE || it.lines.isNotEmpty() }
        ready.value = true
        publish()
    }

    /** What Gemini gets of [picture], ready before it starts. It goes with the card too. */
    @Volatile var parts: List<ByteArray>? = null
        private set

    fun keep(value: List<ByteArray>) {
        parts = value
        if (closed) parts = null
    }

    /** [picture] says whether the question needs the picture, once the text is there. */
    suspend fun await(picture: () -> Boolean) {
        withTimeoutOrNull(1500) { ready.first { it } }
        // A picture can take longer than the text.
        if (picture()) withTimeoutOrNull(4000) { settled.first { it } }
    }

    fun close() {
        closed = true
        pending = null
        picture.value = null
        parts = null
        settled.value = true
        page.value = null
        ready.value = true
    }

    companion object {
        const val NOTHING = "This app didn’t give Agent any text or picture."
        const val LATE = "Android hasn’t finished reading this screen. Ask again, or open Agent again."
    }
}
