package io.github.andrewhnn.agent.task

import io.github.andrewhnn.agent.IPhoneService

/** One app task as the system lists it. [app] owns it, [top] is the component it shows, [root] is what gets moved between displays. */
data class AppTask(val id: Int, val root: Int, val display: Int, val app: String, val top: String, val activities: Int, val visible: Boolean)

/** What one window shows. [type] is one of AccessibilityWindowInfo's, a higher [layer] is on top. Typing goes to the [focused] one. */
data class Window(val type: Int, val layer: Int, val root: Node, val focused: Boolean = false)

/** The decisions about hidden displays, apart from Android so that they can be tested. [PhoneUserService] carries them out. */
object HiddenScreen {
    const val REAL = 0

    enum class Start {
        OPEN,
        /** The user has it in front of them. */
        IN_USE,
        /** It is on another hidden display, which would lose it. */
        TAKEN,
    }

    /** An installed web app: a browser shows its pages, in a task that the web app's own first activity began. */
    fun web(app: String) = app.startsWith("org.chromium.webapk.")

    /** Whether [task] is where [app] can be seen. The icon of a web app also leaves an empty task that only passes the start on. */
    fun shows(task: AppTask, app: String) = task.app == app && (!web(app) || task.top.substringBefore('/') != app)

    /** Whether [app] may be opened on [display]. [ours] are the hidden displays. */
    fun start(tasks: List<AppTask>, app: String, display: Int, ours: Set<Int>): Start = when {
        // A page of the app inside another app's task counts too.
        tasks.any { it.visible && it.display !in ours && (it.app == app || it.top.substringBefore('/') == app) } -> Start.IN_USE
        tasks.any { it.app == app && it.display in ours && it.display != display } -> Start.TAKEN
        else -> Start.OPEN
    }

    /** What [IPhoneService.show] answers, [before] being the task as it was on the hidden display. */
    fun arrival(before: AppTask, tasks: List<AppTask>): Int {
        val front = tasks.filter { it.display == REAL && it.visible && it.app == before.app }
        return when {
            front.any { it.id == before.id && it.top == before.top && it.activities == before.activities } -> IPhoneService.MOVED
            front.isNotEmpty() -> IPhoneService.RESTARTED
            else -> IPhoneService.NOT_MOVED
        }
    }

    // AccessibilityWindowInfo's types.
    const val APPLICATION = 1
    private const val KEYBOARD = 2
    const val SYSTEM = 3
    /** Another accessibility service's floating buttons, the split screen divider, magnification. */
    private val NOT_THE_APP = setOf(KEYBOARD, 4, 5, 6)

    /**
     * The window in use as a tree, with small ones above it, lowest first. A page under a sheet can't be touched, so it is left
     * out, and so is another app's window behind it. What stands next to it stays, because an app can show two pages side by side, and
     * one of them can come from a helper app. Null when no window is worth reading.
     */
    fun compose(windows: List<Window>, width: Int, height: Int): Node? {
        val kept = windows.filter { it.type !in NOT_THE_APP && !(it.type == SYSTEM && it.root.app == "com.android.systemui") }
            .sortedBy { it.layer }
        // A large window hides what it lies on. On an unfolded phone, a list and its page can be two windows next to each other.
        fun hidden(n: Int) = kept.drop(n + 1).any { it.type == APPLICATION && area(it.root) >= width.toLong() * height / 3 && over(kept[n].root, it.root) > area(kept[n].root) / 2 }
        val open = kept.filterIndexed { n, _ -> !hidden(n) }
        val top = open.lastOrNull { it.type == APPLICATION && it.focused } ?: open.lastOrNull { it.type == APPLICATION } ?: open.lastOrNull() ?: return null
        return Node(app = top.root.app, right = width, bottom = height, children = open.filter { it.root.app == top.root.app || it.type == APPLICATION && over(it.root, top.root) == 0L }.map { it.root })
    }

    /**
     * Whether lines of a window say where they are inside it, instead of on the screen. That happens when an app fills only the middle of a
     * wide screen, and then a tap would hit something else. [left] and [top] are where the window begins.
     */
    fun shifted(n: Node, left: Int, top: Int): Boolean =
        n.right > n.left && n.bottom > n.top && (left > EDGE && n.left < left - EDGE || top > EDGE && n.top < top - EDGE) || n.children.any { shifted(it, left, top) }
    private const val EDGE = 8

    /** Where a window can be touched, and the [app] it belongs to. */
    data class Place(val type: Int, val layer: Int, val app: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun has(x: Int, y: Int) = x in left until right && y in top until bottom
    }

    /**
     * Whether something that isn't part of the app lies over it at this place, such as a notification that just came in. The status bar and the
     * navigation bar don't count, and neither does a window over most of the screen, which would block every touch.
     */
    fun covered(windows: List<Place>, x: Int, y: Int): Boolean {
        val width = windows.maxOfOrNull { it.right } ?: return false
        val height = windows.maxOf { it.bottom }
        val under = windows.filter { it.type == APPLICATION && it.has(x, y) }.maxByOrNull { it.layer } ?: return false
        return windows.any { w ->
            val bar = w.right - w.left > width * 0.9 && w.bottom - w.top < height * 0.07
            w.type == SYSTEM && w.layer > under.layer && w.app != under.app && w.has(x, y) && !bar && w.bottom - w.top < height / 2
        }
    }

    private fun area(n: Node) = (n.right - n.left).toLong() * (n.bottom - n.top)
    private fun over(a: Node, b: Node) = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0).toLong() * (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0)
}

/**
 * Remembers which displays changed since they were last read. Events arrive on one thread, [await] waits on another.
 * [clock] is in milliseconds.
 */
class Changes(private val clock: () -> Long, private val sleep: (Long) -> Unit = Thread::sleep) {
    private class State { var count = 0L; var seen = 0L; var last = 0L; var first = 0L }

    private val displays = HashMap<Int, State>()
    private fun state(display: Int) = displays.getOrPut(display) { State() }

    @Synchronized fun touched(display: Int) = state(display).run {
        last = clock()
        if (count == seen) first = last
        count++
    }

    /** Call before reading the screen, so that what changes during the reading still counts. */
    @Synchronized fun read(display: Int) = state(display).run { seen = count }

    /** Nothing has moved for [SETTLE]. */
    @Synchronized fun still(display: Int) = clock() - state(display).last >= SETTLE

    @Synchronized fun forget(display: Int) { displays.remove(display) }

    /** A change counts when the display has been still for [SETTLE], or after [LONGEST] on a page that never is. */
    @Synchronized private fun take(display: Int, last: Boolean): Boolean = state(display).run {
        if (count == seen) return false
        val now = clock()
        if (!last && now - this.last < SETTLE && now - first < LONGEST) return false
        seen = count
        true
    }

    /** See [IPhoneService.changed]. */
    fun await(display: Int, ms: Int, gone: () -> Boolean): Int {
        val end = clock() + ms
        // [gone] asks the system, so not at every step.
        var ask = clock()
        while (true) {
            if (clock() >= ask) {
                if (gone()) return IPhoneService.GONE
                ask = clock() + ASK
            }
            val left = end - clock()
            if (take(display, left <= 0)) return IPhoneService.CHANGED
            if (left <= 0) return IPhoneService.SAME
            sleep(minOf(left, STEP))
        }
    }

    private companion object {
        const val STEP = 100L
        const val ASK = 500L
        const val SETTLE = 400L
        const val LONGEST = 2_000L
    }
}
