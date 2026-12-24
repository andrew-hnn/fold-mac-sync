package io.github.andrewhnn.agent.task

import io.github.andrewhnn.agent.IPhoneService

/** Reads and touches one display. What works on a task uses this and doesn't know whether the user can see it. */
interface Hands {
    /** See [IPhoneService.screen]. */
    fun screen(): String
    fun tap(x: Int, y: Int)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int)
    fun type(x: Int, y: Int, text: String): Boolean
    fun key(code: Int)
    /** Shizuku's process still runs. */
    fun alive(): Boolean
}

class DisplayHands(private val phone: IPhoneService, val display: Int = 0) : Hands {
    override fun screen(): String = phone.screen(display)
    override fun tap(x: Int, y: Int) = phone.tap(display, x, y)
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = phone.swipe(display, x1, y1, x2, y2, ms)
    override fun type(x: Int, y: Int, text: String) = phone.type(display, x, y, text)
    override fun key(code: Int) = phone.key(display, code)
    override fun alive() = phone.asBinder().isBinderAlive
}
