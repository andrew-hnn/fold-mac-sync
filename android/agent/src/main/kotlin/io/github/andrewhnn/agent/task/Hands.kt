package io.github.andrewhnn.agent.task

import io.github.andrewhnn.agent.IPhoneService
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** A page on its way from Shizuku's process. Android passes about 1 MB at once between two processes, and the text of a long web page is more, but gets about ten times smaller. */
object Packed {
    fun pack(text: String): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()
    fun open(packed: ByteArray): String = GZIPInputStream(packed.inputStream()).use { String(it.readBytes()) }
}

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
    /** The app is a browser, or a web app that one shows. */
    val browser: Boolean get() = false
    /** The phone's screen is off or locked. Then apps on the hidden display stop too. */
    fun asleep(): Boolean = false
    /** Shizuku's process still runs. */
    fun alive(): Boolean
}

/** [web] is an app and the others that show some of its pages, such as the browser of an installed web app: such a page is taken for the app's own. */
class DisplayHands(private val phone: IPhoneService, val display: Int = 0, private val web: Pair<String, Set<String>>? = null, override val browser: Boolean = false, private val off: () -> Boolean = { false }) : Hands {
    override fun screen(): String = Packed.open(phone.screen(display)).let { if (web == null) it else named(it, web.first, web.second) }
    override fun tap(x: Int, y: Int) = phone.tap(display, x, y)
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = phone.swipe(display, x1, y1, x2, y2, ms)
    override fun type(x: Int, y: Int, text: String, enter: Boolean) = phone.type(display, x, y, text, enter)
    override fun key(code: Int) = phone.key(display, code)
    override val hidden get() = display != 0
    override fun asleep() = off()
    override fun alive() = phone.asBinder().isBinderAlive
}

/** The [screen] with [app] as its owner where that is one of [others]. */
fun named(screen: String, app: String, others: Set<String>): String = JSONObject(screen).let { if (it.optString("a") in others) it.put("a", app).toString() else screen }
