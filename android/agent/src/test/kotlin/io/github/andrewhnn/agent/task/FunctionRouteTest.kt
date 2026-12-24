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
    private val learned = mutableListOf<Boolean>()

    private fun route(goal: String, id: Int = 0, answer: String = "At 7") = runBlocking {
        FunctionRoute(functions, { rules, _, _ -> if ("Decide how" in rules) "{\"id\":$id}" else if ("Answer a request" in rules) "{\"answer\":\"$answer\"}" else "{\"x\":1}" }, { yes }, {}, learn = { _, worked -> learned += worked })
            .run(goal, clock) { "Clock" }
    }

    @Test fun runsWhatIsAllowed() {
        assertEquals("Done with Clock: create alarm.", route("set an alarm", 1))
        // Deleting isn't offered, and a change needs a yes.
        yes = false
        assertEquals("Done. I didn't run it.", route("turn off my alarm", 1))
        yes = true
        assertEquals("Done with Clock: update alarm.", route("turn off my alarm", 1))
        // Sure enough to run without the first question.
        assertEquals("Done: At 7", route("what's my next alarm"))
        assertEquals(listOf(true, true, true), learned)
        assertEquals(listOf("createAlarm", "updateAlarm", "findAlarms"), ran)
        assertEquals(null, route("turn off my alarm", 0))
    }

    @Test fun looksAtTheScreenWhenAFunctionGivesNoAnswer() {
        assertEquals(null, route("what's my next alarm", answer = ""))
        output = """{ "androidAppfunctionsReturnValue": [] }"""
        assertEquals(null, route("what's my next alarm"))
        assertEquals(listOf(false, false), learned)
    }

    @Test fun writesWhatComesBackAsLines() {
        // The JSON library of the tests keeps no order.
        fun lines(output: String) = FunctionRoute.lines(output).lines().map { it.split(", ").toSet() }
        assertEquals(listOf(setOf("time: 07:05", "dayPattern: 2026-12-25", "alarmStatus: SCHEDULED"), setOf("time: 06:00", "alarmStatus: DISMISSED")),
            lines("""{"androidAppfunctionsReturnValue":[{"time":[{"hours":[7],"minutes":[5]}],"dayPattern":["2026-12-25"],"alarmStatus":["SCHEDULED"],"label":[""]},{"time":{"hours":6},"alarmStatus":"DISMISSED"}]}"""))
        assertEquals(listOf(setOf("name: Plan", "tags: a / b")), lines("""{"androidAppfunctionsReturnValue":[{"name":"Plan","tags":["a","b"],"size":null}]}"""))
        assertEquals("", FunctionRoute.lines("""{"androidAppfunctionsReturnValue":[]}"""))
        assertEquals("", FunctionRoute.lines("{}"))
    }

    @Test fun asksForAllAlarms() {
        var asked = ""
        val all = Functions("""[{"app":"$clock","id":"${ids}findAlarms","schema":"findAlarms","parameters":[]}]""") { _, _, arguments -> asked = arguments; output }
        runBlocking { FunctionRoute(all, { rules, _, _ -> if ("Answer a request" in rules) "{\"answer\":\"x\"}" else """{"findAlarmsParams":{"alarmStatus":"SCHEDULED"}}""" }, { true }, {}).run("my alarms", clock) { "Clock" } }
        assertEquals("""{"findAlarmsParams":{"alarmStatus":"SCHEDULED","maxCount":100}}""", asked)
    }

    @Test fun leavesOtherAppsToTheirScreens() = runBlocking {
        assertEquals(null, FunctionRoute(functions, { _, _, _ -> error("no question needed") }, { true }, {}).run("my alarms", "com.grab") { it })
    }
}
