package io.github.andrewhnn.foldsync.screen

import io.github.andrewhnn.foldsync.screen.HoverLogic.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HoverLogicTest {

    private class N(
        val name: String,
        val box: Box,
        val clickable: Boolean = false,
        val visible: Boolean = true,
        val kids: List<N> = emptyList(),
    )

    private fun pick(root: N, x: Int, y: Int, maxArea: Long = Long.MAX_VALUE): String? =
        HoverLogic.target(
            root, x, y, maxArea,
            bounds = { n -> n.box.takeIf { n.visible } },
            actionable = { it.clickable },
            childCount = { it.kids.size },
            child = { n, i -> n.kids[i] },
        )?.name

    private val screen = Box(0, 0, 1000, 2000)

    @Test
    fun deepestClickableWins() {
        val label = N("label", Box(110, 110, 190, 140))
        val button = N("button", Box(100, 100, 300, 160), clickable = true, kids = listOf(label))
        val row = N("row", Box(0, 80, 1000, 180), clickable = true, kids = listOf(button))
        val root = N("root", screen, kids = listOf(row))
        assertEquals("button", pick(root, 120, 120))
        assertEquals("row", pick(root, 600, 120))
        assertNull(pick(root, 600, 1000))
    }

    @Test
    fun laterSiblingIsOnTop_butFallsThroughWhenItHasNothing() {
        val under = N("under", Box(0, 0, 200, 200), clickable = true)
        val overClickable = N("over", Box(0, 0, 200, 200), clickable = true)
        assertEquals("over", pick(N("root", screen, kids = listOf(under, overClickable)), 50, 50))
        // A plain view drawn on top (a scrim, a decoration) does not hide the button under it.
        val decoration = N("decoration", Box(0, 0, 200, 200))
        assertEquals("under", pick(N("root", screen, kids = listOf(under, decoration)), 50, 50))
    }

    @Test
    fun invisibleSubtreesAreSkipped() {
        val hidden = N("hidden", Box(0, 0, 200, 200), clickable = true, visible = false,
            kids = listOf(N("inside", Box(0, 0, 100, 100), clickable = true)))
        assertNull(pick(N("root", screen, kids = listOf(hidden)), 50, 50))
    }

    @Test
    fun tooLargeOrEmptyTargetsAreIgnored() {
        val maxArea = HoverLogic.maxArea(1000, 2000)
        assertEquals(1_000_000L, maxArea)
        val full = N("full", screen, clickable = true)
        assertNull(pick(full, 10, 10, maxArea))
        val half = N("half", Box(0, 0, 1000, 1000), clickable = true)
        assertEquals("half", pick(N("root", screen, kids = listOf(half)), 10, 10, maxArea))
        // Zero-height nodes never contain a point.
        assertNull(pick(N("root", screen, kids = listOf(N("flat", Box(0, 10, 100, 10), clickable = true))), 5, 10))
    }

    @Test
    fun edgesAreRightBottomExclusive() {
        val b = N("b", Box(10, 10, 20, 20), clickable = true)
        val root = N("root", screen, kids = listOf(b))
        assertEquals("b", pick(root, 10, 10))
        assertEquals("b", pick(root, 19, 19))
        assertNull(pick(root, 20, 15))
    }

    @Test
    fun cycleStopsAtMaxDepth() {
        val kids = ArrayList<N>()
        val loop = N("loop", Box(0, 0, 10, 10), clickable = true, kids = kids)
        kids.add(loop)
        assertEquals("loop", pick(loop, 5, 5))
    }

    private val me = "io.github.andrewhnn.foldsync/io.github.andrewhnn.foldsync.screen.HoverHighlightService"

    @Test
    fun withComponent_addsAndRemovesKeepingOthers() {
        assertEquals(me, HoverLogic.withComponent(null, me, true))
        assertEquals(me, HoverLogic.withComponent("null", me, true))
        assertEquals(me, HoverLogic.withComponent("", me, true))
        assertEquals("a/.X:$me", HoverLogic.withComponent("a/.X", me, true))
        assertNull(HoverLogic.withComponent("a/.X:$me", me, true))
        assertEquals("a/.X:b/b.Y", HoverLogic.withComponent("a/.X:$me:b/b.Y", me, false))
        assertEquals("", HoverLogic.withComponent(me, me, false))
        assertNull(HoverLogic.withComponent("a/.X", me, false))
        assertNull(HoverLogic.withComponent(null, me, false))
    }

    @Test
    fun withComponent_matchesShortClassNames() {
        val short = "io.github.andrewhnn.foldsync/.screen.HoverHighlightService"
        assertNull(HoverLogic.withComponent(short, me, true))
        assertEquals("a/.X", HoverLogic.withComponent("$short:a/.X", me, false))
    }
}
