package io.github.andrewhnn.agent.task

import io.github.andrewhnn.agent.IPhoneService
import org.json.JSONObject

/** Reads and touches one display. What works on a task uses this and doesn't know whether the user can see it. */
interface Hands {
    /** See [IPhoneService.screen]. */
    fun screen(): String
    fun tap(x: Int, y: Int)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int)
    fun type(x: Int, y: Int, text: String, enter: Boolean): Boolean
    fun key(code: Int)
    /** The user doesn't see this display. */
    val hidden: Boolean get() = false
    /** Shizuku's process still runs. */
    fun alive(): Boolean
}

/** [web] is an installed web app and the browser its pages belong to: such a page is taken for the app's own. */
class DisplayHands(private val phone: IPhoneService, val display: Int = 0, private val web: Pair<String, String>? = null) : Hands {
    override fun screen(): String = phone.screen(display).let { if (web == null) it else named(it, web.first, web.second) }
    override fun tap(x: Int, y: Int) = phone.tap(display, x, y)
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = phone.swipe(display, x1, y1, x2, y2, ms)
    override fun type(x: Int, y: Int, text: String, enter: Boolean) = phone.type(display, x, y, text, enter)
    override fun key(code: Int) = phone.key(display, code)
    override val hidden get() = display != 0
    override fun alive() = phone.asBinder().isBinderAlive
}

/** The [screen] with [app] as its owner where that is the [browser]. */
fun named(screen: String, app: String, browser: String): String = JSONObject(screen).let { if (it.optString("a") == browser) it.put("a", app).toString() else screen }
