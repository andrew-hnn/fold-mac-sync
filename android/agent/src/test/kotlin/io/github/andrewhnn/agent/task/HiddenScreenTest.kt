package io.github.andrewhnn.agent.task

import io.github.andrewhnn.agent.IPhoneService
import io.github.andrewhnn.agent.task.HiddenScreen.Start
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenScreenTest {
    private fun task(id: Int, display: Int, visible: Boolean, app: String = "test.food", top: String = "$app/.Main", activities: Int = 1) =
        AppTask(id, id, display, app, top, activities, visible)

    @Test fun aNotificationOverTheButtonIsNotTouched() {
        fun place(type: Int, layer: Int, app: String, top: Int, bottom: Int, left: Int = 0, right: Int = 1080) = HiddenScreen.Place(type, layer, app, left, top, right, bottom)
        val app = place(HiddenScreen.APPLICATION, 1, "com.app", 0, 1920)
        val note = place(HiddenScreen.SYSTEM, 5, "com.android.systemui", 60, 300)
        assertTrue(HiddenScreen.covered(listOf(app, note), 900, 150))
        assertFalse(HiddenScreen.covered(listOf(app, note), 900, 600))
        // A small pill, and the bars at the edges.
        assertTrue(HiddenScreen.covered(listOf(app, place(HiddenScreen.SYSTEM, 5, "com.samsung.pill", 60, 150, 300, 780)), 500, 100))
        assertFalse(HiddenScreen.covered(listOf(app, place(HiddenScreen.SYSTEM, 5, "com.android.systemui", 0, 90)), 500, 50))
        // The app's own small window, and one that says it covers everything.
        assertFalse(HiddenScreen.covered(listOf(app, place(HiddenScreen.SYSTEM, 5, "com.app", 60, 300)), 900, 150))
        assertFalse(HiddenScreen.covered(listOf(app, place(HiddenScreen.SYSTEM, 5, "com.android.systemui", 0, 1920)), 900, 150))
    }

    @Test fun anAppInFrontOfTheUserStays() {
        assertEquals(Start.IN_USE, HiddenScreen.start(listOf(task(1, 0, true)), "test.food", 7, setOf(7)))
        val inside = task(1, 0, true, app = "test.mail", top = "test.food/.Share")
        assertEquals(Start.IN_USE, HiddenScreen.start(listOf(inside), "test.food", 7, setOf(7)))
    }

    @Test fun anAppInTheBackgroundOrOnTheSameDisplayMayBeOpened() {
        assertEquals(Start.OPEN, HiddenScreen.start(listOf(task(1, 0, false)), "test.food", 7, setOf(7)))
        assertEquals(Start.OPEN, HiddenScreen.start(listOf(task(1, 7, true)), "test.food", 7, setOf(7)))
    }

    @Test fun anotherHiddenDisplayKeepsItsApp() {
        assertEquals(Start.TAKEN, HiddenScreen.start(listOf(task(1, 8, true)), "test.food", 7, setOf(7, 8)))
    }

    @Test fun aWebAppIsWhereTheBrowserShowsIt() {
        val web = "org.chromium.webapk.a1_v2"
        assertEquals(listOf(false, true), listOf(task(1, 7, true, web), task(2, 7, true, web, "com.chrome/.WebApkActivity")).map { HiddenScreen.shows(it, web) })
        assertEquals(true, HiddenScreen.shows(task(1, 7, true), "test.food"))
    }

    @Test fun onlyTheSameTaskAndActivityCountAsMoved() {
        val before = task(1, 7, true, activities = 3)
        assertEquals(IPhoneService.MOVED, HiddenScreen.arrival(before, listOf(before.copy(display = 0))))
        assertEquals(IPhoneService.RESTARTED, HiddenScreen.arrival(before, listOf(before.copy(display = 0, activities = 1))))
        assertEquals(IPhoneService.RESTARTED, HiddenScreen.arrival(before, listOf(task(2, 0, true))))
        assertEquals(IPhoneService.NOT_MOVED, HiddenScreen.arrival(before, listOf(before)))
        assertEquals(IPhoneService.NOT_MOVED, HiddenScreen.arrival(before, listOf(before.copy(display = 0, visible = false))))
    }

    private fun window(type: Int, layer: Int, app: String, bottom: Int = 200) = Window(type, layer, Node(app = app, right = 100, bottom = bottom))

    @Test fun windowsAreOneTreeLowestFirstWithoutKeyboardAndBars() {
        val root = HiddenScreen.compose(listOf(
            window(HiddenScreen.APPLICATION, 3, "test.popup", bottom = 40),
            window(2, 9, "test.keyboard"),
            window(HiddenScreen.SYSTEM, 8, "com.android.systemui"),
            window(HiddenScreen.APPLICATION, 1, "test.food"),
        ), 100, 200)!!
        // Another app's page stays out.
        assertEquals(listOf("test.popup"), root.children.map { it.app })
        assertEquals("test.popup", root.app)
        assertEquals(100 to 200, root.right to root.bottom)
        // A sheet as large as the page hides it.
        val sheet = HiddenScreen.compose(listOf(window(HiddenScreen.APPLICATION, 1, "test.food"), window(HiddenScreen.APPLICATION, 2, "test.sheet")), 100, 200)!!
        assertEquals(listOf("test.sheet"), sheet.children.map { it.app })
        // A list and its page next to each other both show, whichever is on top.
        fun part(layer: Int, left: Int, right: Int) = Window(HiddenScreen.APPLICATION, layer, Node(app = "test.food", left = left, right = right, bottom = 200))
        for (list in listOf(1, 3)) assertEquals(setOf(0, 41), HiddenScreen.compose(listOf(part(list, 0, 40), part(2, 41, 100)), 100, 200)!!.children.map { it.left }.toSet())
        assertEquals(listOf(0 to 100), HiddenScreen.compose(listOf(part(1, 0, 40), part(2, 41, 100), part(3, 0, 100)), 100, 200)!!.children.map { it.left to it.right })
        // The search of an app can be a helper app next to the page that was open. Typing goes to it, so it is the app.
        val both = HiddenScreen.compose(listOf(Window(HiddenScreen.APPLICATION, 0, Node(app = "test.search", right = 40, bottom = 200), true), part(1, 41, 100)), 100, 200)!!
        assertEquals("test.search" to listOf("test.search", "test.food"), both.app to both.children.map { it.app })
        assertNull(HiddenScreen.compose(listOf(window(2, 1, "test.keyboard")), 100, 200))
    }

    @Test fun linesOutsideTheirWindowAreShifted() {
        fun window(vararg left: Int) = Node(left = 283, right = 1878, bottom = 1800, children = left.map { Node(left = it, right = it + 360, bottom = 90) })
        assertEquals(listOf(false, true), listOf(window(319, 1000), window(319, 27)).map { HiddenScreen.shifted(it, 283, 0) })
        assertEquals(false, HiddenScreen.shifted(window(-20), 0, 0))
    }

    private var now = 0L
    private var events = emptyList<Long>()
    private val changes: Changes = Changes({ now }) { ms ->
        now += ms
        if (now in events) touch()
    }
    private fun touch() = changes.touched(7)

    @Test fun nothingNewIsTheSame() {
        assertEquals(IPhoneService.SAME, changes.await(7, 1_000) { false })
        assertEquals(1_000L, now)
    }

    @Test fun aChangeIsReportedOnceTheDisplayIsStill() {
        events = listOf(200L, 300L)
        assertEquals(IPhoneService.CHANGED, changes.await(7, 5_000) { false })
        assertEquals(700L, now)
        assertEquals(IPhoneService.SAME, changes.await(7, 500) { false })
    }

    @Test fun aPageThatNeverStopsIsReportedAnyway() {
        events = (1L..100L).map { it * 100 }
        assertEquals(IPhoneService.CHANGED, changes.await(7, 10_000) { false })
        assertEquals(2_100L, now)
    }

    @Test fun whatWasReadIsNotNew() {
        touch()
        changes.read(7)
        assertEquals(IPhoneService.SAME, changes.await(7, 500) { false })
    }

    @Test fun isStillAMomentAfterTheLastChange() {
        now = 1_000
        touch()
        now += 100
        assertEquals(false, changes.still(7))
        now += 400
        assertEquals(true, changes.still(7))
    }

    @Test fun aGoneDisplayIsToldAtOnce() {
        assertEquals(IPhoneService.GONE, changes.await(7, 5_000) { true })
        assertEquals(0L, now)
    }
}
