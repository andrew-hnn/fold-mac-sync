package io.github.andrewhnn.agent.task

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FunctionRouteTest {
    private val clock = "com.sec.android.app.clockpackage"
    private val ids = "$clock.crossappactions#AlarmCrossAppActions_"
    private val ran = mutableListOf<String>()
    private val functions = Functions("""[{"app":"$clock","id":"${ids}createAlarm","schema":"createAlarm","parameters":[]},{"app":"$clock","id":"${ids}deleteAlarms","parameters":[]},
        {"app":"$clock","id":"${ids}updateAlarm","parameters":[]},{"app":"$clock","id":"${ids}findAlarms","parameters":[]}]""") { _, id, _ -> ran += id.substringAfter('_'); output }
    private var output = """{"androidAppfunctionsReturnValue":[{"time":["07:00"]}]}"""
    private var yes = true

    private fun route(id: Int) = runBlocking {
        FunctionRoute(functions, { rules, _ -> if ("choose the one" in rules) "{\"id\":$id}" else if ("You answer" in rules) "{\"answer\":\"At 7\"}" else "{\"x\":1}" }, { yes }, {})
            .run("x", clock) { "Clock" }
    }

    @Test fun runsWhatIsAllowed() {
        assertEquals("Done with Clock: create alarm.", route(1))
        // Deleting isn't offered, so the second one is the update, and that needs a yes.
        yes = false
        assertEquals("Done. I didn't run it.", route(2))
        yes = true
        assertEquals("Done with Clock: update alarm.", route(2))
        assertEquals("Done: At 7", route(3))
        output = """{ "androidAppfunctionsReturnValue": [] }"""
        assertEquals("Done: I couldn't find any. Please check Clock, because it doesn't always tell.", route(3))
        assertEquals(null, route(0))
        assertEquals(listOf("createAlarm", "updateAlarm", "findAlarms", "findAlarms"), ran)
    }

    @Test fun leavesOtherAppsToTheirScreens() = runBlocking {
        assertEquals(null, FunctionRoute(functions, { _, _ -> error("no question needed") }, { true }, {}).run("x", "com.grab") { it })
    }
}
