package io.github.andrewhnn.foldsync.screen

/**
 * Pure parts of Universal Control's hover highlight ([HoverHighlightService]): which element the pointer
 * is over, and the secure-settings list that turns the service on. No Android types, for unit tests.
 */
object HoverLogic {

    /** Screen rectangle, right/bottom exclusive (like android.graphics.Rect). */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val area: Long get() = width.toLong().coerceAtLeast(0) * height.toLong().coerceAtLeast(0)
        fun contains(x: Int, y: Int) = x >= left && x < right && y >= top && y < bottom
    }

    /** Deeper than any real layout; guards against a cyclic or broken tree. */
    const val MAX_DEPTH = 64

    /**
     * Largest share of the display a highlight may cover: a clickable root or full-screen container would
     * otherwise tint the whole screen.
     */
    const val MAX_SCREEN_SHARE = 0.5

    /**
     * The element under ([x], [y]) that a click would act on: the deepest [actionable] node whose box
     * holds the point, searching later (drawn on top) children first and falling back to earlier ones and
     * then to ancestors, as touch dispatch does. Nodes with a null [bounds] (not visible) are skipped with
     * their subtrees. Targets larger than [maxArea] or empty are ignored. Null when nothing fits.
     */
    fun <N> target(
        root: N,
        x: Int,
        y: Int,
        maxArea: Long,
        bounds: (N) -> Box?,
        actionable: (N) -> Boolean,
        childCount: (N) -> Int,
        child: (N, Int) -> N?,
    ): N? {
        fun walk(node: N, depth: Int): N? {
            val b = bounds(node) ?: return null
            if (!b.contains(x, y)) return null
            if (depth < MAX_DEPTH) {
                for (i in childCount(node) - 1 downTo 0) {
                    val c = child(node, i) ?: continue
                    walk(c, depth + 1)?.let { return it }
                }
            }
            return node.takeIf { b.area in 1..maxArea && actionable(node) }
        }
        return walk(root, 0)
    }

    fun maxArea(displayW: Int, displayH: Int): Long =
        (displayW.toLong() * displayH * MAX_SCREEN_SHARE).toLong()

    /**
     * `enabled_accessibility_services` with [component] ("pkg/cls", class full or ".Short") added ([on]) or
     * removed, keeping every other service as it was. Null when nothing changes. [current] may be null or
     * "null" (unset, as `settings get` prints it).
     */
    fun withComponent(current: String?, component: String, on: Boolean): String? {
        val entries = current?.takeUnless { it == "null" }.orEmpty().split(':').filter { it.isNotBlank() }
        val key = normalize(component)
        val present = entries.any { normalize(it) == key }
        return when {
            on && present -> null
            on -> (entries + component).joinToString(":")
            !present -> null
            else -> entries.filterNot { normalize(it) == key }.joinToString(":")
        }
    }

    /** "pkg/.Cls" -> "pkg/pkg.Cls"; anything else trimmed as is. */
    private fun normalize(c: String): String {
        val s = c.trim()
        val slash = s.indexOf('/')
        if (slash <= 0) return s
        val pkg = s.substring(0, slash)
        val cls = s.substring(slash + 1)
        return if (cls.startsWith('.')) "$pkg/$pkg$cls" else s
    }
}
