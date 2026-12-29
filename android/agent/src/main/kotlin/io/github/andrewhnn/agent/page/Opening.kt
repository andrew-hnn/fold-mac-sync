package io.github.andrewhnn.agent.page

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** A worker holds the opening it started with, even after the next card appears. */
class Opening(val talk: Long, val since: Long, val enabled: Boolean) {
    val page = MutableStateFlow<Page?>(null)
    private val ready = MutableStateFlow(!enabled)
    var missing = "This app didn’t give Agent any text."
    @Volatile var closed = false
        private set
    val chosen = MutableStateFlow(false)
    var attached: Boolean
        get() = chosen.value
        set(value) { chosen.value = value }
    var consent = false
    val history = mutableListOf<Long>()

    fun deliver(value: Page?, home: Boolean = false) {
        if (closed || ready.value) return
        if (home) missing = "There’s no page on the home screen."
        page.value = value
        ready.value = true
    }

    suspend fun await() { withTimeoutOrNull(1500) { ready.first { it } } }

    fun close() {
        closed = true
        page.value = null
        ready.value = true
    }
}
